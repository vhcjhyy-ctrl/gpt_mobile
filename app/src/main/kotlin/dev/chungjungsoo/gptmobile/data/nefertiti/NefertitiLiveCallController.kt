package dev.chungjungsoo.gptmobile.data.nefertiti

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import android.util.Base64
import java.io.IOException
import java.util.ArrayDeque
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Foreground, dialog-scoped voice loop for the Nefertiti v1.3 relay protocol.
 *
 * Incoming MP3 frames are reordered by aseq and appended to a growing MediaDataSource.
 * MediaPlayer starts as soon as the first contiguous audio.down frame is available; it
 * does not wait for turn.end. The microphone is never kept running in the background.
 */
class NefertitiLiveCallController(
    context: Context,
    private val client: NefertitiRelayClient
) {
    private val appContext = context.applicationContext
    private val audioStreams = HashMap<String, Mp3TurnBuffer>()
    private var mediaPlayer: MediaPlayer? = null
    private var activeSource: GrowingMp3DataSource? = null
    private var activePlaybackRequestId: String? = null


    /**
     * Records one bounded voice note, uploads it as ordered PCM16 frames, then receives one reply.
     * The microphone is released before the WebSocket is opened; this is not a full-duplex call.
     */
    suspend fun sendVoiceMessage(
        chatId: String,
        shouldStopRecording: () -> Boolean,
        onRecordingStopped: () -> Unit,
        onTranscript: (isUser: Boolean, text: String) -> Unit,
        onStatus: (String) -> Unit
    ) {
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw NefertitiGatewayException("Microphone permission is required to record a voice message.")
        }

        publishStatus(onStatus, "جارٍ تسجيل رسالتك الصوتية…")
        val pcm = recordVoiceNote(shouldStopRecording)
        if (pcm.isEmpty()) throw NefertitiGatewayException("لم يتم تسجيل صوت صالح للإرسال.")
        withContext(Dispatchers.Main.immediate) { onRecordingStopped() }
        publishStatus(onStatus, "انتهى التسجيل. جارٍ إرسال الرسالة إلى نفرتيتي…")

        val connection = client.connectLive(chatId)
        val requestId = "u-" + UUID.randomUUID().toString()
        val awaitingResponseId = AtomicReference<String?>(requestId)
        var responseEnded = false
        try {
            var offset = 0
            var sequence = 0
            while (offset < pcm.size) {
                val length = minOf(FRAME_BYTES, pcm.size - offset)
                val frameLength = length - (length % 2)
                if (frameLength <= 0) break
                connection.sendPcm16Frame(
                    requestId = requestId,
                    aseq = sequence++,
                    pcm16 = pcm.copyOfRange(offset, offset + frameLength)
                )
                offset += frameLength
            }
            connection.endAudio(requestId)
            publishStatus(onStatus, "وصلت الرسالة الصوتية إلى نفرتيتي. أنتظر الرد…")

            withTimeout(REPLY_TIMEOUT_MS) {
                while (kotlin.coroutines.coroutineContext.isActive) {
                    val event = connection.receiveEvent()
                        ?: throw NefertitiGatewayException("أُغلقت قناة نفرتيتي قبل اكتمال الرد.")
                    val type = event.string("type")
                    if (type == "error") {
                        handleEvent(event, awaitingResponseId, onTranscript, onStatus)
                        throw NefertitiGatewayException(
                            event.string("message") ?: event.string("code") ?: "تعذر على نفرتيتي معالجة الرسالة الصوتية."
                        )
                    }
                    handleEvent(
                        event = event,
                        awaitingResponseId = awaitingResponseId,
                        onTranscript = onTranscript,
                        onStatus = onStatus
                    )
                    if (type == "turn.end" || type == "turn.aborted") {
                        responseEnded = true
                        break
                    }
                }
            }
        } finally {
            runCatching { connection.close() }
            if (!responseEnded) {
                stopPlayback()
                audioStreams.values.forEach { it.finish() }
                audioStreams.clear()
            }
        }
    }

    private suspend fun recordVoiceNote(shouldStopRecording: () -> Boolean): ByteArray = withContext(Dispatchers.IO) {
        val minimumBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimumBuffer <= 0) {
            throw NefertitiGatewayException("This device cannot initialize 16 kHz mono audio capture.")
        }

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minimumBuffer, FRAME_BYTES * 4)
            )
        } catch (error: SecurityException) {
            throw NefertitiGatewayException("Microphone permission was revoked before recording started.", error)
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw NefertitiGatewayException("Microphone initialization failed.")
        }

        val output = ByteArrayOutputStream()
        val frame = ByteArray(FRAME_BYTES)
        val startedAt = System.currentTimeMillis()
        try {
            recorder.startRecording()
            while (kotlin.coroutines.coroutineContext.isActive &&
                !shouldStopRecording() &&
                System.currentTimeMillis() - startedAt < MAX_VOICE_NOTE_DURATION_MS
            ) {
                val read = recorder.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                if (read < 0) {
                    throw NefertitiGatewayException("Microphone read failed (code $read).")
                }
                val evenBytes = read - (read % 2)
                if (evenBytes > 0) output.write(frame, 0, evenBytes)
                if (output.size() > MAX_VOICE_NOTE_BYTES) {
                    throw NefertitiGatewayException("تجاوز التسجيل الحد الأقصى المسموح.")
                }
            }
        } catch (error: SecurityException) {
            throw NefertitiGatewayException("Microphone permission is no longer available.", error)
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }

        val pcm = output.toByteArray()
        if (pcm.size < MIN_VOICE_NOTE_BYTES) {
            throw NefertitiGatewayException("الرسالة الصوتية قصيرة جدًا. سجّل نصف ثانية على الأقل.")
        }
        pcm
    }

    /** Call from the UI's main thread when the voice-message screen is disposed. */
    fun release() {
        stopPlaybackOnMain()
        audioStreams.values.forEach { it.finish() }
        audioStreams.clear()
    }

    suspend fun run(
        chatId: String,
        onTranscript: (isUser: Boolean, text: String) -> Unit,
        onStatus: (String) -> Unit
    ) {
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw NefertitiGatewayException("Microphone permission is required for a live voice session.")
        }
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

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minimumBuffer, FRAME_BYTES * 4)
            )
        } catch (error: SecurityException) {
            connection.close()
            throw NefertitiGatewayException("Microphone permission was revoked before capture started.", error)
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            connection.close()
            throw NefertitiGatewayException("Microphone initialization failed.")
        }

        val awaitingResponseId = AtomicReference<String?>(null)
        try {
            try {
                recorder.startRecording()
            } catch (error: SecurityException) {
                throw NefertitiGatewayException("Microphone permission is no longer available.", error)
            }
            publishStatus(onStatus, "اتصلت القناة الحية. تحدث الآن؛ تُرسل الجملة بعد توقف قصير.")
            coroutineScope {
                val receiverJob = launch {
                    while (isActive) {
                        val event = connection.receiveEvent()
                            ?: throw NefertitiGatewayException("The live WebSocket was closed.")
                        handleEvent(
                            event = event,
                            awaitingResponseId = awaitingResponseId,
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
            audioStreams.values.forEach { it.finish() }
            audioStreams.clear()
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
                    stopPlayback(previousRequest)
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
                if (event.string("mime") != null && event.string("mime") != "audio/mpeg") {
                    publishStatus(onStatus, "وصل تنسيق صوت غير مدعوم من القناة الحية.")
                    return
                }
                val audio = try {
                    Base64.decode(encoded, Base64.DEFAULT)
                } catch (_: IllegalArgumentException) {
                    publishStatus(onStatus, "وصل إطار صوت غير صالح من القناة الحية.")
                    return
                }
                if (audio.isEmpty() || audio.size > MAX_AUDIO_FRAME_BYTES) {
                    publishStatus(onStatus, "حجم إطار MP3 خارج الحد المسموح.")
                    return
                }
                val turn = audioStreams.getOrPut(id) { Mp3TurnBuffer() }
                val appended = turn.accept(sequence, audio)
                if (turn.totalBytes > MAX_TURN_AUDIO_BYTES) {
                    turn.finish()
                    audioStreams.remove(id)
                    stopPlayback(id)
                    publishStatus(onStatus, "تجاوز رد الصوت الحد الآمن لحجم التخزين المؤقت.")
                    return
                }
                if (appended && !turn.started) {
                    turn.started = true
                    startStreamingPlayback(id, turn.source, onStatus)
                    publishStatus(onStatus, "بدأ تشغيل صوت نفرتيتي أثناء وصول الإطارات.")
                }
            }
            "turn.end" -> {
                val id = requestId ?: return
                awaitingResponseId.compareAndSet(id, null)
                val turn = audioStreams.remove(id)
                if (turn == null || turn.totalBytes == 0L) {
                    turn?.finish()
                    publishStatus(onStatus, "اكتمل رد نفرتيتي دون إطار صوت.")
                } else {
                    turn.finish()
                    val provider = event.string("tts_provider") ?: "unknown"
                    val frames = event.int("audio_frames") ?: turn.nextSequence
                    val span = event.int("audio_span_ms")
                    val detail = if (span != null) "، مدة الصوت ${span}ms" else ""
                    publishStatus(onStatus, "اكتمل إرسال الصوت ($provider)، $frames إطار$detail.")
                }
            }
            "turn.aborted" -> {
                requestId?.let { id ->
                    awaitingResponseId.compareAndSet(id, null)
                    audioStreams.remove(id)?.finish()
                    stopPlayback(id)
                }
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

    private suspend fun startStreamingPlayback(
        requestId: String,
        source: GrowingMp3DataSource,
        onStatus: (String) -> Unit
    ) {
        withContext(Dispatchers.Main.immediate) {
            if (activePlaybackRequestId != null && activePlaybackRequestId != requestId) {
                stopPlaybackOnMain()
            }
            val player = MediaPlayer()
            mediaPlayer = player
            activeSource = source
            activePlaybackRequestId = requestId

            player.setOnPreparedListener { prepared ->
                runCatching { prepared.start() }
                    .onFailure { stopPlaybackOnMain() }
            }
            player.setOnCompletionListener { completed ->
                completed.release()
                if (mediaPlayer === completed) {
                    mediaPlayer = null
                    activeSource?.finish()
                    activeSource = null
                    activePlaybackRequestId = null
                }
            }
            player.setOnErrorListener { failed, what, extra ->
                onStatus("تعذر تشغيل صوت نفرتيتي (MediaPlayer $what/$extra).")
                failed.release()
                if (mediaPlayer === failed) {
                    mediaPlayer = null
                    activeSource?.finish()
                    activeSource = null
                    activePlaybackRequestId = null
                }
                true
            }

            try {
                player.setDataSource(source)
                player.prepareAsync()
            } catch (error: Exception) {
                stopPlaybackOnMain()
                throw NefertitiGatewayException("Could not start streaming Nefertiti's MP3 response.", error)
            }
        }
    }

    private suspend fun stopPlayback(requestId: String? = null) {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            if (requestId == null || activePlaybackRequestId == requestId) {
                stopPlaybackOnMain()
            }
        }
        if (requestId != null) {
            audioStreams.remove(requestId)?.finish()
        }
    }

    private fun stopPlaybackOnMain() {
        activeSource?.finish()
        activeSource = null
        mediaPlayer?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
            }
            runCatching { player.reset() }
            runCatching { player.release() }
        }
        mediaPlayer = null
        activePlaybackRequestId = null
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

    private class Mp3TurnBuffer {
        val source = GrowingMp3DataSource()
        private val pending = TreeMap<Int, ByteArray>()
        var nextSequence = 0
            private set
        var totalBytes = 0L
            private set
        var started = false

        fun accept(sequence: Int, bytes: ByteArray): Boolean {
            if (sequence < nextSequence || pending.containsKey(sequence)) return false
            if (sequence - nextSequence > MAX_SEQUENCE_GAP || pending.size >= MAX_PENDING_FRAMES) return false
            pending[sequence] = bytes
            totalBytes += bytes.size
            var appendedAny = false
            while (true) {
                val next = pending.remove(nextSequence) ?: break
                source.append(next)
                nextSequence += 1
                appendedAny = true
            }
            return appendedAny
        }

        fun finish() {
            // Never concatenate frames around a missing aseq; that corrupts the MP3 stream.
            pending.clear()
            source.finish()
        }
    }

    /**
     * A seekable, append-only MP3 source. MediaPlayer reads available bytes while the
     * WebSocket appends later aseq frames. Reads block only at the live edge; finish()
     * wakes blocked native reads.
     */
    private class GrowingMp3DataSource : MediaDataSource() {
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        private val chunks = ArrayList<Pair<Long, ByteArray>>()
        private var byteLength = 0L
        private var finished = false

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position < 0 || offset < 0 || size < 0 || offset + size > buffer.size) {
                throw IOException("Invalid MP3 stream read range.")
            }
            if (size == 0) return 0

            return lock.withLock {
                while (position >= byteLength && !finished) {
                    try {
                        changed.await()
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("MP3 stream read interrupted.", interrupted)
                    }
                }
                if (position >= byteLength && finished) return@withLock -1

                var cursor = position
                var copied = 0
                for ((chunkStart, chunk) in chunks) {
                    val chunkEnd = chunkStart + chunk.size
                    if (cursor >= chunkEnd) continue
                    if (cursor < chunkStart) break
                    val inside = (cursor - chunkStart).toInt()
                    val count = minOf(size - copied, chunk.size - inside)
                    System.arraycopy(chunk, inside, buffer, offset + copied, count)
                    cursor += count
                    copied += count
                    if (copied == size) break
                }
                if (copied == 0 && finished) -1 else copied
            }
        }

        override fun getSize(): Long = lock.withLock {
            if (finished) byteLength else -1L
        }

        fun append(bytes: ByteArray) {
            lock.withLock {
                if (finished) return
                if (bytes.isNotEmpty()) {
                    chunks.add(byteLength to bytes.copyOf())
                    byteLength += bytes.size
                }
                changed.signalAll()
            }
        }

        fun finish() {
            lock.withLock {
                finished = true
                changed.signalAll()
            }
        }

        override fun close() {
            finish()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_BYTES = 3_200
        private const val SPEECH_THRESHOLD = 380.0
        private const val PRE_ROLL_FRAMES = 2
        private const val END_SILENCE_FRAMES = 8
        private const val MAX_AUDIO_FRAME_BYTES = 32 * 1024
        private const val MAX_TURN_AUDIO_BYTES = 12 * 1024 * 1024
        private const val MAX_PENDING_FRAMES = 64
        private const val MAX_SEQUENCE_GAP = 64
        private const val MAX_VOICE_NOTE_DURATION_MS = 90_000L
        private const val MAX_VOICE_NOTE_BYTES = SAMPLE_RATE * 2 * 90
        private const val MIN_VOICE_NOTE_BYTES = SAMPLE_RATE * 2 / 2
        private const val REPLY_TIMEOUT_MS = 5 * 60 * 1000L
    }
}
