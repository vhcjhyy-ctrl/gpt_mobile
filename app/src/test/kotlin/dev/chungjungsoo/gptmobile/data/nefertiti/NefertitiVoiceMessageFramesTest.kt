package dev.chungjungsoo.gptmobile.data.nefertiti

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NefertitiVoiceMessageFramesTest {
    @Test
    fun splitsPcmIntoOrderedFramesWithoutDroppingBytes() {
        val pcm = ByteArray(7_000) { (it % 127).toByte() }

        val frames = splitPcm16Frames(pcm, frameBytes = 3_200)

        assertEquals(listOf(3_200, 3_200, 600), frames.map(ByteArray::size))
        assertArrayEquals(pcm, frames.fold(ByteArray(0)) { combined, frame -> combined + frame })
    }

    @Test
    fun rejectsOddBytePcmBecauseItEndsInsideASample() {
        assertThrows(IllegalArgumentException::class.java) {
            splitPcm16Frames(ByteArray(3), frameBytes = 3_200)
        }
    }

    @Test
    fun rejectsOddOrOversizedFrameLimits() {
        assertThrows(IllegalArgumentException::class.java) {
            splitPcm16Frames(ByteArray(4), frameBytes = 3_201)
        }
        assertThrows(IllegalArgumentException::class.java) {
            splitPcm16Frames(ByteArray(4), frameBytes = 32 * 1024 + 2)
        }
    }
}
