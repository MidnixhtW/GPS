package org.privatenav.core.pack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

class SignatureVerifierTest {
    private val vector = Json.parseToJsonElement(
        SignatureVerifierTest::class.java.getResourceAsStream("/pack/signature-vector.json")!!.readBytes().decodeToString(),
    ).jsonObject
    private val pub = Base64.getDecoder().decode(vector["public_key"]!!.jsonPrimitive.content)
    private val message = Base64.getDecoder().decode(vector["message_b64"]!!.jsonPrimitive.content)
    private val sigFile = vector["sig_file"]!!.toString().encodeToByteArray()
    private val verifier = SignatureVerifier(mapOf("test-vector" to pub))

    @Test fun vectorVerifies() = assertTrue(verifier.verify(message, sigFile))

    @Test fun flippedMessageByteFails() {
        val m = message.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() }
        assertFalse(verifier.verify(m, sigFile))
    }

    @Test fun unknownKeyIdFails() =
        assertFalse(SignatureVerifier(mapOf("other" to pub)).verify(message, sigFile))

    @Test fun wrongAlgFails() {
        val bad = sigFile.decodeToString().replace("\"ed25519\"", "\"rsa\"").encodeToByteArray()
        assertFalse(verifier.verify(message, bad))
    }

    @Test fun garbageSigFileFails() {
        for (g in listOf("", "{", "[]", "{\"alg\":\"ed25519\",\"key_id\":\"test-vector\",\"sig\":\"%%%\"}",
            "{\"alg\":\"ed25519\",\"key_id\":\"test-vector\",\"sig\":\"AAAA\"}")) {
            assertFalse(g, verifier.verify(message, g.encodeToByteArray()))
        }
        assertFalse(SignatureVerifier(mapOf("test-vector" to ByteArray(5))).verify(message, sigFile))
    }

    @Test fun runtimeKeyRoundTrip() {
        val gen = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }
        val pair = gen.generateKeyPair()
        val priv = pair.private as Ed25519PrivateKeyParameters
        val pubKey = (pair.public as Ed25519PublicKeyParameters).encoded
        val msg = "a manifest".encodeToByteArray()
        val sig = Ed25519Signer().apply { init(true, priv); update(msg, 0, msg.size) }.generateSignature()
        val file = """{"alg":"ed25519","key_id":"mine","sig":"${Base64.getEncoder().encodeToString(sig)}"}""".encodeToByteArray()
        val v = SignatureVerifier.withTrusted(listOf(TrustedKey("mine", Base64.getEncoder().encodeToString(pubKey), "My maps")))
        assertTrue(v.verify(msg, file))
        assertFalse(SignatureVerifier.withTrusted(emptyList()).verify(msg, file))
    }

    @Test fun placeholderPinnedKeyVerifiesNothing() {
        val v = SignatureVerifier(PackKeys.pinned)
        PackKeys.pinned.keys.forEach { id ->
            val forged = """{"alg":"ed25519","key_id":"$id","sig":"${Base64.getEncoder().encodeToString(ByteArray(64))}"}"""
            assertFalse(v.verify(message, forged.encodeToByteArray()))
            assertFalse(v.verify(ByteArray(0), forged.encodeToByteArray()))
        }
        assertFalse(v.verify(message, sigFile))
    }

    @Test fun badTrustedKeyIsIgnored() {
        val v = SignatureVerifier.withTrusted(listOf(TrustedKey("test-vector", "not base64!", "x")))
        assertFalse(v.verify(message, sigFile))
    }
}
