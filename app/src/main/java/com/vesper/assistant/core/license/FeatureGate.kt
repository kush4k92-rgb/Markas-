package com.vesper.assistant.core.license

/**
 * Clean central feature gate for white-label / commercial resale monetization.
 * Keeps core Chat, Voice, and single-provider flows usable in Free/Trial mode while
 * clearly tagging premium capabilities when enforcing paid tiers.
 */
object FeatureGate {
    enum class Feature(val title: String) {
        UNLIMITED_CUSTOM_PERSONAS("Unlimited Custom Personas"),
        ENCRYPTED_BACKUP("Encrypted Backup & Restore"),
        MULTI_PIN_FAILOVER("Multi-Pin Provider Failover"),
        MEMORY_VAULT("Long-Term Memory Vault"),
        AUTONOMOUS_BG_MODE("Background Agent Mode")
    }

    /**
     * Set to `true` for strict commercial paywall builds; `false` allows evaluation access
     * while displaying active license tier badges.
     */
    const val ENFORCE_STRICT_PAYWALL: Boolean = false

    fun isUnlocked(feature: Feature, isPro: Boolean): Boolean {
        if (isPro) return true
        if (!ENFORCE_STRICT_PAYWALL) return true
        return false
    }

    fun maxCustomPersonas(isPro: Boolean): Int =
        if (isPro || !ENFORCE_STRICT_PAYWALL) Int.MAX_VALUE else 1
}
