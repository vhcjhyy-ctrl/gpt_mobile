package dev.chungjungsoo.gptmobile.data.nefertiti

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Device-side identity and signed transport for the Nefertiti Gateway v1.3 contract.
 *
 * The Ed25519 private key is encrypted with an AES-GCM key held by Android Keystore.
 * Only the public key is intended to be shared with the operator for manual device registration.
 */
class NefertitiRelayClient(context: Context) {
    private val identityStore = NefertitiDeviceIdentityStore(context.applicationContext)
    private val http = HttpClient(CIO) {
        expectSuccess = false
        install(WebSockets)
    }

    fun provisioningInfo(): NefertitiProvisioningInfo = identityStore.provisioningInfo()

    suspend fun sendText(
        chatId: String,
        text: String,
        onQueued: (String) -> Unit = {}
    ): NefertitiTextResult {
        require(chatId.isNotBlank() && chatId.length <= 128) { "chat_id must be 1–128 characters." }
        require(text.isNotBlank() && text.length <= 8000) { "Message must contain 1–8000 characters." }

        val requestId = "req-" + UUID.randomUUID().toString()
        val body = buildJsonObject {
            put("chat_id", chatId)
            put("text", text)
            put("request_id", requestId)
        }.toString().toByteArray(StandardCharsets.UTF_8)

        val inboxPath = "/v1/inbox"
        val inboxResponse = http.post(GATEWAY_BASE + inboxPath) {
            contentType(ContentType.Application.Json)
            setBody(body)
            applySignedHeaders("POST", inboxPath, body)
        }
        val inboxBody = inboxResponse.bodyAsText()
        if (inboxResponse.status.value !in 200..201) {
            throw NefertitiGatewayException(
                readError(inboxBody) ?: "Gateway rejected the message (${inboxResponse.status.value})."
            )
        }

        val inboxJson = parseObject(inboxBody)
        val acceptedRequestId = inboxJson.string("request_id") ?: requestId
        onQueued(acceptedRequestId)

        return withTimeout(REPLY_TIMEOUT_MS) {
            while (true) {
                val statusPath = "/v1/status?request_id=$acceptedRequestId"
                val statusResponse = http.get(GATEWAY_BASE + statusPath) {
                    applySignedHeaders("GET", statusPath, ByteArray(0))
                }
                val statusBody = statusResponse.bodyAsText()
                if (statusResponse.status.value !in 200..299) {
                    throw NefertitiGatewayException(
                        readError(statusBody) ?: "Status check failed (${statusResponse.status.value})."
                    )
                }

                val status = parseObject(statusBody)
                when (status.string("state")) {
                    "answered" -> {
                        val answer = status.string("reply")
                            ?: throw NefertitiGatewayException("The gateway marked the request answered but returned no reply.")
                        return@withTimeout NefertitiTextResult(acceptedRequestId, answer)
                    }
                    "failed" -> throw NefertitiGatewayException(
                        status.string("error") ?: "The Nefertiti engine could not answer this request."
                    )
                    "expired" -> throw NefertitiGatewayException("The request expired before an answer was returned.")
                    else -> delay(POLL_INTERVAL_MS)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            NefertitiTextResult(acceptedRequestId, "")
        }
    }

    suspend fun connectLive(chatId: String): NefertitiLiveConnection {
        require(chatId.isNotBlank() && chatId.length <= 128) { "chat_id must be 1–128 characters." }
        val identity = identityStore.provisioningInfo()
        val timestamp = System.currentTimeMillis() / 1000L
        val nonce = UUID.randomUUID().toString()
        val signedText = listOf(
            "WS",
            "/v1/live",
            timestamp.toString(),
            nonce,
            identity.deviceId,
            chatId
        ).joinToString("\n")
        val helloSignature = identityStore.sign(signedText)

        val encodedChatId = URLEncoder.encode(chatId, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val session = http.webSocketSession(
            urlString = "$LIVE_BASE/v1/live?chat_id=$encodedChatId"
        )
        try {
            val hello = buildJsonObject {
                put("type", "hello")
                put("device_id", identity.deviceId)
                put("chat_id", chatId)
                put("ts", timestamp)
                put("nonce", nonce)
                put("sig", helloSignature)
            }
            session.send(Frame.Text(hello.toString()))

            val ready = withTimeout(HELLO_TIMEOUT_MS) {
                while (true) {
                    val frame = session.incoming.receive()
                    if (frame !is Frame.Text) continue
                    val event = parseObject(frame.readText())
                    when (event.string("type")) {
                        "ready" -> {
                            if (event.string("chat_id") != chatId) {
                                throw NefertitiGatewayException("Live channel returned a different chat_id.")
                            }
                            if (event.string("device_id") != identity.deviceId) {
                                throw NefertitiGatewayException("Live channel acknowledged a different device_id.")
                            }
                            return@withTimeout event
                        }
                        "error" -> throw NefertitiGatewayException(
                            event.string("code") ?: event.string("error") ?: "Live channel rejected the hello frame."
                        )
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                JsonObject(emptyMap())
            }
            return NefertitiLiveConnection(session, ready)
        } catch (error: Throwable) {
            session.close()
            throw error
        }
    }

    fun close() {
        http.close()
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applySignedHeaders(
        method: String,
        exactPathAndQuery: String,
        rawBody: ByteArray
    ) {
        val identity = identityStore.provisioningInfo()
        val timestamp = System.currentTimeMillis() / 1000L
        val nonce = UUID.randomUUID().toString()
        val bodyHash = MessageDigest.getInstance("SHA-256")
            .digest(rawBody)
            .toHex()
        val signingText = listOf(
            method,
            exactPathAndQuery,
            timestamp.toString(),
            nonce,
            bodyHash
        ).joinToString("\n")
        headers.append("X-Nefertiti-Device", identity.deviceId)
        headers.append("X-Nefertiti-Timestamp", timestamp.toString())
        headers.append("X-Nefertiti-Nonce", nonce)
        headers.append("X-Nefertiti-Signature", identityStore.sign(signingText))
    }

    private fun ByteArray.toHex(): String = joinToString("") { byte ->
        (byte.toInt() and 0xff).toString(16).padStart(2, '0')
    }

    private fun parseObject(raw: String): JsonObject = try {
        Json.parseToJsonElement(raw).jsonObject
    } catch (error: Exception) {
        throw NefertitiGatewayException("Gateway returned invalid JSON.", error)
    }

    private fun JsonObject.string(name: String): String? =
        this[name]?.jsonPrimitive?.contentOrNull

    private fun readError(raw: String): String? = try {
        Json.parseToJsonElement(raw).jsonObject.let { json ->
            json["error"]?.jsonPrimitive?.contentOrNull
                ?: json["message"]?.jsonPrimitive?.contentOrNull
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        const val GATEWAY_BASE = "https://nefertiti.fehtc2.workers.dev"
        const val LIVE_BASE = "wss://nefertiti-live.fehtc2.workers.dev"
        private const val POLL_INTERVAL_MS = 3_000L
        private const val REPLY_TIMEOUT_MS = 10 * 60 * 1000L
        private const val HELLO_TIMEOUT_MS = 10_000L
    }
}

data class NefertitiProvisioningInfo(
    val deviceId: String,
    val publicKeyBase64: String,
    val fingerprintSha256: String
)

data class NefertitiTextResult(
    val requestId: String,
    val reply: String
)

class NefertitiGatewayException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/** Shared Ed25519 implementation used by device identity and its known-answer test. */
internal object NefertitiEd25519 {
    private fun provider() = org.bouncycastle.jce.provider.BouncyCastleProvider()

    fun generateKeyPair(): java.security.KeyPair =
        java.security.KeyPairGenerator.getInstance("Ed25519", provider()).generateKeyPair()

    fun rawPublicKey(encodedPublicKey: ByteArray): ByteArray {
        val raw = org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
            .getInstance(encodedPublicKey)
            .publicKeyData.bytes
        require(raw.size == 32) { "Ed25519 public key must be exactly 32 bytes." }
        return raw
    }

    fun signPkcs8(privateKeyPkcs8: ByteArray, message: ByteArray): ByteArray {
        val privateKey = java.security.KeyFactory.getInstance("Ed25519", provider())
            .generatePrivate(java.security.spec.PKCS8EncodedKeySpec(privateKeyPkcs8))
        val signer = java.security.Signature.getInstance("Ed25519", provider())
        signer.initSign(privateKey)
        signer.update(message)
        return signer.sign()
    }

    fun verifyRawPublicKey(rawPublicKey: ByteArray, message: ByteArray, signatureBytes: ByteArray): Boolean {
        require(rawPublicKey.size == 32) { "Ed25519 public key must be exactly 32 bytes." }
        // RFC 8410 Ed25519 SubjectPublicKeyInfo algorithm identifier.
        val algorithm = org.bouncycastle.asn1.x509.AlgorithmIdentifier(
            org.bouncycastle.asn1.ASN1ObjectIdentifier("1.3.101.112")
        )
        val encoded = org.bouncycastle.asn1.x509.SubjectPublicKeyInfo(algorithm, rawPublicKey).encoded
        val publicKey = java.security.KeyFactory.getInstance("Ed25519", provider())
            .generatePublic(java.security.spec.X509EncodedKeySpec(encoded))
        val verifier = java.security.Signature.getInstance("Ed25519", provider())
        verifier.initVerify(publicKey)
        verifier.update(message)
        return verifier.verify(signatureBytes)
    }
}

/**
 * A verified relay WebSocket. The caller supplies PCM16 mono 16 kHz frames and
 * handles returned JSON events. Each audio utterance has its own request_id.
 */
class NefertitiLiveConnection internal constructor(
    private val session: DefaultClientWebSocketSession,
    val readyEvent: JsonObject
) {
    suspend fun sendPcm16Frame(requestId: String, aseq: Int, pcm16: ByteArray) {
        require(requestId.isNotBlank())
        require(aseq >= 0)
        require(pcm16.isNotEmpty())
        require(pcm16.size <= 32 * 1024) { "Raw PCM frame exceeds the contract's 32 KB frame limit." }
        val encoded = Base64.encodeToString(pcm16, Base64.NO_WRAP)
        require(encoded.length <= 48 * 1024) { "Encoded audio frame exceeds the contract's 48 KB data limit." }
        val event = buildJsonObject {
            put("type", "audio.up")
            put("request_id", requestId)
            put("aseq", aseq)
            put("mime", "audio/pcm16;rate=16000;ch=1")
            put("data", encoded)
        }
        session.send(Frame.Text(event.toString()))
    }

    suspend fun endAudio(requestId: String) {
        session.send(
            Frame.Text(
                buildJsonObject {
                    put("type", "audio.end")
                    put("request_id", requestId)
                }.toString()
            )
        )
    }

    suspend fun interrupt(requestId: String, reason: String = "user_spoke") {
        session.send(
            Frame.Text(
                buildJsonObject {
                    put("type", "interrupt")
                    put("request_id", requestId)
                    put("reason", reason)
                }.toString()
            )
        )
    }

    suspend fun receiveEvent(): JsonObject? {
        val result = session.incoming.receiveCatching()
        val frame = result.getOrNull() ?: return null
        if (frame !is Frame.Text) {
            throw NefertitiGatewayException("The live relay returned a non-text WebSocket frame.")
        }
        return try {
            Json.parseToJsonElement(frame.readText()).jsonObject
        } catch (error: Exception) {
            throw NefertitiGatewayException("The live relay returned malformed JSON.", error)
        }
    }

    suspend fun close() {
        session.close()
    }
}

/**
 * Private key material is never written to plaintext preferences or the repository.
 * AES-GCM encryption is performed with a non-exportable Android Keystore key.
 */
private class NefertitiDeviceIdentityStore(context: Context) {
    private val preferences: SharedPreferences =
        context.getSharedPreferences("nefertiti_device_identity", Context.MODE_PRIVATE)

    @Synchronized
    fun provisioningInfo(): NefertitiProvisioningInfo {
        ensureIdentity()
        val deviceId = checkNotNull(preferences.getString(KEY_DEVICE_ID, null))
        val publicKey = checkNotNull(preferences.getString(KEY_PUBLIC_KEY, null))
        val rawPublic = Base64.decode(publicKey, Base64.NO_WRAP)
        return NefertitiProvisioningInfo(
            deviceId = deviceId,
            publicKeyBase64 = publicKey,
            fingerprintSha256 = MessageDigest.getInstance("SHA-256").digest(rawPublic).toHex()
        )
    }

    @Synchronized
    fun sign(text: String): String {
        ensureIdentity()
        val encrypted = Base64.decode(
            checkNotNull(preferences.getString(KEY_PRIVATE_ENCRYPTED, null)),
            Base64.NO_WRAP
        )
        require(encrypted.size > GCM_IV_SIZE) { "Stored Nefertiti identity is corrupt." }
        val iv = encrypted.copyOfRange(0, GCM_IV_SIZE)
        val ciphertext = encrypted.copyOfRange(GCM_IV_SIZE, encrypted.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateEncryptionKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        val privateKeyBytes = cipher.doFinal(ciphertext)
        val signature = NefertitiEd25519.signPkcs8(
            privateKeyBytes,
            text.toByteArray(StandardCharsets.UTF_8)
        )
        return Base64.encodeToString(signature, Base64.NO_WRAP)
    }

    private fun ensureIdentity() {
        val complete = preferences.contains(KEY_DEVICE_ID) &&
            preferences.contains(KEY_PUBLIC_KEY) &&
            preferences.contains(KEY_PRIVATE_ENCRYPTED)
        if (complete) return

        val pair = NefertitiEd25519.generateKeyPair()
        val rawPublic = NefertitiEd25519.rawPublicKey(pair.public.encoded)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateEncryptionKey())
        val ciphertext = cipher.doFinal(pair.private.encoded)
        val encryptedPrivate = cipher.iv + ciphertext
        val newDeviceId = "nef-" + UUID.randomUUID().toString().replace("-", "")

        val saved = preferences.edit()
            .putString(KEY_DEVICE_ID, newDeviceId)
            .putString(KEY_PUBLIC_KEY, Base64.encodeToString(rawPublic, Base64.NO_WRAP))
            .putString(KEY_PRIVATE_ENCRYPTED, Base64.encodeToString(encryptedPrivate, Base64.NO_WRAP))
            .commit()
        check(saved) { "Could not securely save the Nefertiti device identity." }
    }

    private fun getOrCreateEncryptionKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(ANDROID_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ANDROID_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun ByteArray.toHex(): String = joinToString("") { byte ->
        (byte.toInt() and 0xff).toString(16).padStart(2, '0')
    }

    companion object {
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_PUBLIC_KEY = "public_key_base64"
        private const val KEY_PRIVATE_ENCRYPTED = "private_key_encrypted"
        private const val ANDROID_KEY_ALIAS = "nefertiti_device_identity_aes"
        private const val GCM_IV_SIZE = 12
        private const val GCM_TAG_BITS = 128
    }
}
