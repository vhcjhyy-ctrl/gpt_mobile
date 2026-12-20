package dev.chungjungsoo.gptmobile.data.nefertiti

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Foreground, dialog-scoped voice loop for the v1.2 relay protocol.
 *
 * It captures 16 kHz mono PCM16, uses a short silence gate to delimit utterances,
 * sends each utterance with a fresh request_id and plays the ordered MP3 chunks
 * when that turn ends. It does not keep the microphone running in the background.
 */
class NefertitiLiveCallController(
    context: Context,
    private val client: NefertitiRelayClient
) {
    private val appContext = context.applicationContext
    private var mediaPlayer: MediaPlayer? = null
    private var playingFile: File? = null

    suspend fun run(
        chatId: String,
        onTranscript: (isUser: Boolean, text: String) -> Unit,
        onStatus: (String) -> Unit
    ) {
        val connection = client.connectLive(chatId)
        val minimumBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimumBuffer <= 0) {
            connection.close()
            throw NefertitiGatewayException("This device cannot initialize 16 kHz mono audio capture.")
        }

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minimumBuffer, FRAME_BYTES * 4)
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            connection.close()
            throw NefertitiGatewayException("Microphone initialization failed.")
        }

        val awaitingResponseId = AtomicReference<String?>(null)
        val receivedAudio = HashMap<String, TreeMap<Int, ByteArray>>()
        val receivedAudioSizes = HashMap<String, Int>()

        try {
            recorder.startRecording()
            publishStatus(onStatus, "اتصلت القناة الحية. تحدث الآن؛ تُرسل الجملة بعد توقف قصير.")
            coroutineScope {
                val receiverJob = launch {
                    while (isActive) {
                        val event = connection.receiveEvent()
                            ?: throw NefertitiGatewayException("The live WebSocket was closed.")
                        handleEvent(
                            event = event,
                            awaitingResponseId = awaitingResponseId,
                            receivedAudio = receivedAudio,
                            receivedAudioSizes = receivedAudioSizes,
                            onTranscript = onTranscript,
                            onStatus = onStatus
                        )
                    }
                }

                val microphoneJob = launch(Dispatchers.IO) {
                    captureUtterances(
                        recorder = recorder,
                        connection = connection,
                        awaitingResponseId = awaitingResponseId,
                        onStatus = onStatus
                    )
                }

                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        microphoneJob.cancelAndJoin()
                        receiverJob.cancelAndJoin()
                    }
                }
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            runCatching { connection.close() }
            stopPlayback()
        }
    }

    private suspend fun captureUtterances(
        recorder: AudioRecord,
        connection: NefertitiLiveConnection,
        awaitingResponseId: AtomicReference<String?>,
        onStatus: (String) -> Unit
    ) {
        val preRoll = ArrayDeque<ByteArray>()
        var activeRequestId: String? = null
        var sequence = 0
        var silentFrames = 0
        val frame = ByteArray(FRAME_BYTES)

        while (kotlin.coroutines.coroutineContext.isActive) {
            val read = recorder.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
            if (read < 0) {
                throw NefertitiGatewayException("Microphone read failed (code $read).")
            }
            if (read == 0) continue
            val pcm = frame.copyOf(read)
            val isSpeech = calculateRms(pcm) >= SPEECH_THRESHOLD

            if (activeRequestId == null && isSpeech) {
                awaitingResponseId.getAndSet(null)?.let { previousRequest ->
                    stopPlayback()
                    connection.interrupt(previousRequest, "user_spoke")
                } ?: stopPlayback()

                val requestId = "u-" + UUID.randomUUID().toString()
                activeRequestId = requestId
                sequence = 0
                silentFrames = 0
                while (preRoll.isNotEmpty()) {
                    connection.sendPcm16Frame(requestId, sequence++, preRoll.removeFirst())
                }
                connection.sendPcm16Frame(requestId, sequence++, pcm)
            } else if (activeRequestId == null) {
                preRoll.addLast(pcm)
                while (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
            } else {
                val requestId = activeRequestId
                connection.sendPcm16Frame(requestId, sequence++, pcm)
                if (isSpeech) {
                    silentFrames = 0
                } else {
                    silentFrames += 1
                    if (silentFrames >= END_SILENCE_FRAMES) {
                        connection.endAudio(requestId)
                        awaitingResponseId.set(requestId)
                        activeRequestId = null
                        sequence = 0
                        silentFrames = 0
                        preRoll.clear()
                        publishStatus(onStatus, "أُرسلت الجملة. أنتظر رد نفرتيتي…")
                    }
                }
            }
        }
    }

    private suspend fun handleEvent(
        event: JsonObject,
        awaitingResponseId: AtomicReference<String?>,
        receivedAudio: MutableMap<String, TreeMap<Int, ByteArray>>,
        receivedAudioSizes: MutableMap<String, Int>,
        onTranscript: (Boolean, String) -> Unit,
        onStatus: (String) -> Unit
    ) {
        val type = event.string("type") ?: return
        val requestId = event.string("request_id")
        when (type) {
            "asr.final" -> event.string("text")?.takeIf { it.isNotBlank() }?.let {
                publishTranscript(onTranscript, true, it)
            }
            "text.delta" -> {
                requestId?.let { awaitingResponseId.set(it) }
                event.string("delta")?.takeIf { it.isNotBlank() }?.let {
                    publishStatus(onStatus, "نفرتيتي تكتب: $it")
                }
            }
            "text.done" -> {
                requestId?.let { awaitingResponseId.set(it) }
                event.string("text")?.takeIf { it.isNotBlank() }?.let {
                    publishTranscript(onTranscript, false, it)
                }
            }
            "tts.start" -> requestId?.let { awaitingResponseId.set(it) }
            "audio.down" -> {
                val id = requestId ?: return
                awaitingResponseId.set(id)
                val sequence = event.int("aseq") ?: return
                val encoded = event.string("data") ?: return
                val audio = try {
                    Base64.decode(encoded, Base64.DEFAULT)
                } catch (_: IllegalArgumentException) {
                    publishStatus(onStatus, "وصل إطار صوت غير صالح من القناة الحية.")
                    return
                }
                val total = (receivedAudioSizes[id] ?: 0) + audio.size
                if (total > MAX_TURN_AUDIO_BYTES) {
                    receivedAudio.remove(id)
                    receivedAudioSizes.remove(id)
                    publishStatus(onStatus, "تجاوز رد الصوت الحد الآمن لحجم التخزين المؤقت.")
                    return
                }
                receivedAudio.getOrPut(id) { TreeMap() }[sequence] = audio
                receivedAudioSizes[id] = total
            }
            "turn.end" -> {
                val id = requestId ?: return
                awaitingResponseId.compareAndSet(id, null)
                val chunks = receivedAudio.remove(id)
                receivedAudioSizes.remove(id)
                if (!chunks.isNullOrEmpty()) {
                    val joined = ByteArrayOutputStream()
                    chunks.values.forEach(joined::write)
                    playMp3(id, joined.toByteArray())
                } else {
                    publishStatus(onStatus, "اكتمل رد نفرتيتي دون إطار صوت.")
                }
            }
            "turn.aborted" -> {
                requestId?.let { id ->
                    awaitingResponseId.compareAndSet(id, null)
                    receivedAudio.remove(id)
                    receivedAudioSizes.remove(id)
                }
                stopPlayback()
                publishStatus(onStatus, "تم إيقاف الرد بناءً على المقاطعة.")
            }
            "error" -> publishStatus(
                onStatus,
                event.string("code") ?: event.string("message") ?: "أرسل الخادم خطأ في القناة الحية."
            )
            "ready" -> Unit
            "peer.joined" -> publishStatus(onStatus, "انضم محرك نفرتيتي إلى القناة.")
            "peer.left" -> publishStatus(onStatus, "غادر محرك نفرتيتي القناة.")
        }
    }

    private suspend fun playMp3(requestId: String, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val safeId = requestId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val file = withContext(Dispatchers.IO) {
            File(appContext.cacheDir, "nefertiti-$safeId.mp3").also { output ->
                FileOutputStream(output).use { it.write(bytes) }
            }
        }
        withContext(Dispatchers.Main.immediate) {
            stopPlaybackOnMain()
            val player = MediaPlayer()
            mediaPlayer = player
            playingFile = file
            player.setOnPreparedListener { prepared ->
                runCatching { prepared.start() }
                    .onFailure { stopPlaybackOnMain() }
            }
            player.setOnCompletionListener {
                it.release()
                if (mediaPlayer === it) mediaPlayer = null
                playingFile?.delete()
                playingFile = null
            }
            player.setOnErrorListener { failed, _, _ ->
                failed.release()
                if (mediaPlayer === failed) mediaPlayer = null
                playingFile?.delete()
                playingFile = null
                true
            }
            try {
                player.setDataSource(file.absolutePath)
                player.prepareAsync()
            } catch (error: Exception) {
                stopPlaybackOnMain()
                throw NefertitiGatewayException("Could not play Nefertiti's MP3 response.", error)
            }
        }
    }

    private suspend fun stopPlayback() {
        withContext(NonCancellable + Dispatchers.Main.immediate) { stopPlaybackOnMain() }
    }

    private fun stopPlaybackOnMain() {
        mediaPlayer?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
            }
            runCatching { player.reset() }
            runCatching { player.release() }
        }
        mediaPlayer = null
        playingFile?.delete()
        playingFile = null
    }

    private suspend fun publishStatus(onStatus: (String) -> Unit, value: String) {
        withContext(Dispatchers.Main.immediate) { onStatus(value) }
    }

    private suspend fun publishTranscript(
        onTranscript: (Boolean, String) -> Unit,
        isUser: Boolean,
        value: String
    ) {
        withContext(Dispatchers.Main.immediate) { onTranscript(isUser, value) }
    }

    private fun calculateRms(pcm16: ByteArray): Double {
        var sumSquares = 0.0
        var sampleCount = 0
        var index = 0
        while (index + 1 < pcm16.size) {
            val unsigned = (pcm16[index].toInt() and 0xff) or
                ((pcm16[index + 1].toInt() and 0xff) shl 8)
            val sample = if (unsigned >= 0x8000) unsigned - 0x10000 else unsigned
            sumSquares += sample.toDouble() * sample.toDouble()
            sampleCount += 1
            index += 2
        }
        return if (sampleCount == 0) 0.0 else sqrt(sumSquares / sampleCount)
    }

    private fun JsonObject.string(name: String): String? =
        this[name]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.int(name: String): Int? =
        this[name]?.jsonPrimitive?.contentOrNull?.toIntOrNull()

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_BYTES = 3_200
        private const val SPEECH_THRESHOLD = 380.0
        private const val PRE_ROLL_FRAMES = 2
        private const val END_SILENCE_FRAMES = 8
        private const val MAX_TURN_AUDIO_BYTES = 12 * 1024 * 1024
    }
}
