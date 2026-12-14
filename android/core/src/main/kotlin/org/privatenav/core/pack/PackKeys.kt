package org.privatenav.core.pack

/**
 * Public keys pinned in the app, by key id. The owner makes the real key offline with `tools/pack-key.sh new`
 * (spec §9) and pastes its line here. Until then only a placeholder is listed: an all-zero key, which
 * [SignatureVerifier] never accepts, so release builds install packs only from keys the user trusted.
 */
object PackKeys {
    const val PLACEHOLDER_ID = "pn-placeholder"

    val pinned: Map<String, ByteArray>
        get() = mapOf(PLACEHOLDER_ID to ByteArray(32))
}
