package com.openautolink.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class LocalAdbClientTest {
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    @Test fun packetRoundTripsThroughHeader() {
        val payload = "host::\u0000".toByteArray()
        val bytes = LocalAdbClient.encode(LocalAdbClient.Packet(LocalAdbClient.A_CNXN, 0x01000000, 4096, payload))
        assertEquals(24 + payload.size, bytes.size)
        val h = LocalAdbClient.decodeHeader(bytes.copyOf(24))
        assertEquals(LocalAdbClient.A_CNXN, h[0])
        assertEquals(0x01000000, h[1])
        assertEquals(4096, h[2])
        assertEquals(payload.size, h[3])
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(payload.sumOf { it.toInt() and 0xff }, buf.getInt(16))
        assertEquals(LocalAdbClient.A_CNXN.inv(), buf.getInt(20))
    }

    @Test fun badMagicIsRejected() {
        val bytes = LocalAdbClient.encode(LocalAdbClient.Packet(LocalAdbClient.A_OKAY, 1, 2, null))
        bytes[20] = (bytes[20] + 1).toByte()
        assertThrows(IOException::class.java) { LocalAdbClient.decodeHeader(bytes.copyOf(24)) }
    }

    @Test fun publicKeyUsesAdbLayout() {
        val pub = keys.public as RSAPublicKey
        val encoded = LocalAdbClient.encodePublicKey(pub, "name@host")
        assertEquals(0, encoded.last().toInt())
        val text = String(encoded, 0, encoded.size - 1, Charsets.US_ASCII)
        assertTrue(text.endsWith(" name@host"))
        val raw = Base64.getDecoder().decode(text.substringBefore(' '))
        assertEquals(524, raw.size)
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buf.getInt(0))
        val n = BigInteger(1, raw.copyOfRange(8, 264).reversedArray())
        val rr = BigInteger(1, raw.copyOfRange(264, 520).reversedArray())
        assertEquals(pub.modulus, n)
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), rr)
        val n0inv = BigInteger.valueOf(buf.getInt(4).toLong() and 0xffffffffL)
        val r32 = BigInteger.ONE.shiftLeft(32)
        assertEquals(BigInteger.ZERO, n0inv.multiply(n.mod(r32)).add(BigInteger.ONE).mod(r32))
        assertEquals(pub.publicExponent.toInt(), buf.getInt(520))
    }

    @Test fun tokenSignatureVerifiesAsSha1Digest() {
        val token = ByteArray(20) { it.toByte() }
        val sig = LocalAdbClient.signToken(keys.private, token)
        assertEquals(256, sig.size)
        val prefix = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
        val v = Signature.getInstance("NONEwithRSA").apply { initVerify(keys.public); update(prefix); update(token) }
        assertTrue(v.verify(sig))
    }

    @Test fun commandsTargetTheCallingUser() {
        assertEquals("pm install-existing --user 31 com.gm.offroad", LocalAdbExperiment.installExistingCommand("com.gm.offroad", 31))
        assertEquals("pm uninstall --user 31 com.gm.offroad", LocalAdbExperiment.uninstallForUserCommand("com.gm.offroad", 31))
    }

    @Test fun printableEscapesControlBytes() {
        assertEquals("0005MEC0\\n", LocalAdbExperiment.printable("0005MEC0\n".toByteArray()))
        assertEquals("\\x00\\xff", LocalAdbExperiment.printable(byteArrayOf(0, -1)))
    }
}
