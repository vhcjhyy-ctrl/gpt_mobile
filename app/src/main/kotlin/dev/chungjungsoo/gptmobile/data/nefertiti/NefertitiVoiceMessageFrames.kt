package dev.chungjungsoo.gptmobile.data.nefertiti

/**
 * Splits a recorded PCM16 mono byte stream into protocol-sized frames without losing bytes.
 * Every boundary stays on a 16-bit sample boundary.
 */
internal fun splitPcm16Frames(pcm16: ByteArray, frameBytes: Int): List<ByteArray> {
    require(pcm16.isNotEmpty()) { "PCM16 voice message must not be empty." }
    require(pcm16.size % 2 == 0) { "PCM16 voice message must contain complete 16-bit samples." }
    require(frameBytes in 2..(32 * 1024) && frameBytes % 2 == 0) {
        "PCM16 frame size must be even and within the relay's 32 KB limit."
    }

    val frames = ArrayList<ByteArray>((pcm16.size + frameBytes - 1) / frameBytes)
    var offset = 0
    while (offset < pcm16.size) {
        val frameLength = minOf(frameBytes, pcm16.size - offset)
        frames += pcm16.copyOfRange(offset, offset + frameLength)
        offset += frameLength
    }
    return frames
}
