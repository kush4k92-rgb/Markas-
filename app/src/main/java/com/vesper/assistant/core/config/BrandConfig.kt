package com.vesper.assistant.core.config

import com.vesper.assistant.BuildConfig

/**
 * Single source of truth for commercial & white-label brand configuration.
 * Keep secrets out of this file; remote endpoints come strictly from BuildConfig.
 */
object BrandConfig {
    const val APP_NAME: String = "Vesper"
    const val BRAND_WORDMARK: String = "VESPER"
    const val PACKAGE_NAME: String = "com.vesper.assistant"
    const val DEFAULT_TAGLINE: String = "Voice-First AI & Android Control"
    const val CRASH_LOG_FILE_NAME: String = "vesper_crash_log.json"
    const val CRASH_LOG_MAX_ENTRIES: Int = 20

    val versionName: String get() = BuildConfig.VERSION_NAME
    val versionCode: Int get() = BuildConfig.VERSION_CODE
    val licenseVerifyUrl: String get() = BuildConfig.LICENSE_VERIFY_URL.trim()
    val updateManifestUrl: String get() = BuildConfig.UPDATE_MANIFEST_URL.trim()

    fun isHttpsEndpointConfigured(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("https://") && trimmed.length > "https://a.b".length
    }

    fun isLicenseServerConfigured(): Boolean = isHttpsEndpointConfigured(licenseVerifyUrl)

    fun isUpdateServerConfigured(): Boolean = isHttpsEndpointConfigured(updateManifestUrl)
}
