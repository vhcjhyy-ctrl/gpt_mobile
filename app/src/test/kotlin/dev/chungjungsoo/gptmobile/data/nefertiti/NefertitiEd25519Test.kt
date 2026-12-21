package dev.chungjungsoo.gptmobile.data.nefertiti

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NefertitiEd25519Test {
    @Test
    fun relayHelloSignatureMatchesContractV13KnownAnswer() {
        // Published test-only key from the Nefertiti v1.3 contract. It is not a production identity.
        val privateKey = Base64.getDecoder().decode(
            "MC4CAQAwBQYDK2VwBCIEIIk/G0qlxIiDXby4LqnyMvuQPG+Nmlm9EUzNoCl/4iTC"
        )
        val publicKey = Base64.getDecoder().decode(
            "hGAY4vpB1ROs9haYUFMc06WeL0Sa67+Cy5Pqsmm49rE="
        )
        val expectedSignature = Base64.getDecoder().decode(
            "989fTLtCZI2Os3D97Luc6zCVCIXF3jgkSh+c6DTsv5pEHECO3z211QSdrZX2DH83vPlUm7dVF3WirELxj6DVDA=="
        )
        val signedText = listOf(
            "WS",
            "/v1/live",
            "1797791040",
            "testvector0000000001",
            "test-vector-01",
            "chat-test-01"
        ).joinToString("\n")
        val message = signedText.toByteArray(Charsets.UTF_8)

        val actualSignature = NefertitiEd25519.signPkcs8(privateKey, message)

        assertArrayEquals(expectedSignature, actualSignature)
        assertEquals(32, publicKey.size)
        assertEquals(64, actualSignature.size)
        assertTrue(NefertitiEd25519.verifyRawPublicKey(publicKey, message, actualSignature))
        assertFalse(
            "A trailing newline must invalidate the known-answer signature.",
            NefertitiEd25519.verifyRawPublicKey(
                publicKey,
                (signedText + "\n").toByteArray(Charsets.UTF_8),
                actualSignature
            )
        )
    }
}
