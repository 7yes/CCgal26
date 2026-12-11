package com.syes.mgalery.core.privacy

/** Which app a shared screen runs in. */
enum class PrivacyMode {
    /** Veil: the strict rule, private tags only while unlocked (spec §3.4). */
    VEIL,

    /** Veil Keys: behind its own gate, every tag and every private photo (spec §3.5). */
    KEYS,
}
