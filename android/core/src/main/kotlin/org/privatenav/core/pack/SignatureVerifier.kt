package org.privatenav.core.pack

import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.util.Base64

/** A pack signing key the user chose to trust (Settings › Maps › Advanced, spec §7.8). */
@Serializable
data class TrustedKey(val keyId: String, val publicKeyB64: String, val label: String)

/**
 * Ed25519 check of a pack `*.sig` file over the exact bytes it signs (spec §7.2). BouncyCastle's lightweight API
 * only: no JCA provider is installed. Keys that aren't 32 bytes, or are all zero (the placeholder), never verify.
 */
class SignatureVerifier(private val keys: Map<String, ByteArray>) {

    /** True only when sigFile parses, alg == "ed25519", its key_id is known and the signature checks. Never throws. */
    fun verify(message: ByteArray, sigFile: ByteArray): Boolean = try {
        val s = PackFormat.parseSignature(sigFile)
        val key = keys[s.keyId]
        if (s.alg != "ed25519" || key == null || key.size != 32 || key.all { it == 0.toByte() }) {
            false
        } else {
            val sig = Base64.getDecoder().decode(s.sig)
            if (sig.size != 64) {
                false
            } else {
                Ed25519Signer().run {
                    init(false, Ed25519PublicKeyParameters(key, 0))
                    update(message, 0, message.size)
                    verifySignature(sig)
                }
            }
        }
    } catch (_: Exception) {
        false
    }

    companion object {
        /** The app's pinned keys plus the user's trusted ones; a pinned key id can't be replaced by a user key. */
        fun withTrusted(extra: List<TrustedKey>): SignatureVerifier {
            val user = extra.mapNotNull { k ->
                val bytes = try { Base64.getDecoder().decode(k.publicKeyB64.trim()) } catch (_: IllegalArgumentException) { null }
                if (bytes == null || bytes.size != 32) null else k.keyId to bytes
            }.toMap()
            return SignatureVerifier(user + PackKeys.pinned)
        }
    }
}
