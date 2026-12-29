package com.vesper.assistant.core.privacy

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

data class ShieldedAppItem(
    val packageName: String,
    val label: String,
    val isProtected: Boolean,
    val isDefaultSensitive: Boolean
)

/**
 * Hard Privacy Shield blocklist preventing VESPER from reading screen text, capturing screenshots,
 * or executing automated taps inside protected banking, UPI, password manager, or user-selected apps.
 */
class PrivacyShieldRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _protectedPackages = MutableStateFlow(loadProtectedPackages())
    val protectedPackages: StateFlow<Set<String>> = _protectedPackages.asStateFlow()

    @Volatile
    private var explicitlyAllowedCache: Set<String> = loadExplicitlyAllowed()

    private fun loadProtectedPackages(): Set<String> {
        val raw = prefs.getString(KEY_PROTECTED_PACKAGES, null)
        if (raw != null) {
            return try {
                val arr = JSONArray(raw)
                buildSet {
                    for (i in 0 until arr.length()) {
                        val pkg = arr.optString(i).trim()
                        if (pkg.isNotEmpty()) add(pkg)
                    }
                }
            } catch (_: Exception) {
                DEFAULT_SENSITIVE_PACKAGES
            }
        }
        // First run: pre-populate installed sensitive packages matching defaults
        val defaults = DEFAULT_SENSITIVE_PACKAGES.toMutableSet()
        try {
            val installed = appContext.packageManager.getInstalledApplications(0)
            installed.forEach { info ->
                if (matchesSensitivePattern(info.packageName)) {
                    defaults.add(info.packageName)
                }
            }
        } catch (_: Exception) {
        }
        persist(defaults)
        return defaults
    }

    private fun persist(packages: Set<String>) {
        val arr = JSONArray()
        packages.sorted().forEach { arr.put(it) }
        prefs.edit().putString(KEY_PROTECTED_PACKAGES, arr.toString()).apply()
    }

    fun isProtected(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return false
        return pkg in _protectedPackages.value || (matchesSensitivePattern(pkg) && pkg !in explicitlyAllowedCache)
    }

    private fun loadExplicitlyAllowed(): Set<String> {
        val raw = prefs.getString(KEY_EXPLICIT_ALLOW, null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun setAppProtected(packageName: String, protected: Boolean) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        val updated = _protectedPackages.value.toMutableSet()
        val allowed = explicitlyAllowedCache.toMutableSet()
        if (protected) {
            updated.add(pkg)
            allowed.remove(pkg)
        } else {
            updated.remove(pkg)
            if (matchesSensitivePattern(pkg)) allowed.add(pkg)
        }
        persist(updated)
        val allowArr = JSONArray()
        allowed.forEach { allowArr.put(it) }
        prefs.edit().putString(KEY_EXPLICIT_ALLOW, allowArr.toString()).apply()
        explicitlyAllowedCache = allowed
        _protectedPackages.value = updated
    }

    fun replaceProtectedPackages(packages: Set<String>) {
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        persist(clean)
        val remainingAllowed = explicitlyAllowedCache.filterNot { it in clean }.toSet()
        if (remainingAllowed != explicitlyAllowedCache) {
            val allowArr = JSONArray()
            remainingAllowed.forEach { allowArr.put(it) }
            prefs.edit().putString(KEY_EXPLICIT_ALLOW, allowArr.toString()).apply()
            explicitlyAllowedCache = remainingAllowed
        }
        _protectedPackages.value = clean
    }

    fun loadInstalledAppsList(): List<ShieldedAppItem> {
        val pm = appContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val current = _protectedPackages.value
        val items = try {
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == appContext.packageName) return@mapNotNull null
                    val label = info.loadLabel(pm).toString().ifBlank { pkg }
                    ShieldedAppItem(
                        packageName = pkg,
                        label = label,
                        isProtected = pkg in current,
                        isDefaultSensitive = pkg in DEFAULT_SENSITIVE_PACKAGES || matchesSensitivePattern(pkg)
                    )
                }
                .distinctBy { it.packageName }
                .sortedWith(compareByDescending<ShieldedAppItem> { it.isProtected }.thenBy { it.label.lowercase() })
        } catch (_: Exception) {
            emptyList()
        }
        return items
    }

    companion object {
        const val BLOCKED_MESSAGE = "This app is protected by Privacy Shield. Please handle it manually."
        private const val PREFS_NAME = "vesper_privacy_shield"
        private const val KEY_PROTECTED_PACKAGES = "protected_packages_v1"
        private const val KEY_EXPLICIT_ALLOW = "explicitly_allowed_v1"

        val DEFAULT_SENSITIVE_PACKAGES: Set<String> = setOf(
            // UPI & Payment apps
            "com.google.android.apps.nbu.paisa.user", // GPay
            "com.phonepe.app",                        // PhonePe
            "net.one97.paytm",                        // Paytm
            "in.org.npci.upiapp",                     // BHIM
            "in.amazon.mShop.android.shopping",       // Amazon Pay / Shopping optional? Actually keep strict banking/pay
            "com.cred.club",                          // CRED
            "com.mobikwik_new",                       // MobiKwik
            "com.freecharge.android",                 // Freecharge
            // Indian & Global Banking
            "com.sbi.lotusintouch",                   // YONO SBI
            "com.sbi.SBIFreedomPlus",
            "com.snapwork.hdfc",                      // HDFC MobileBanking
            "com.hdfcbank.payzapp",                   // PayZapp
            "com.csam.icici.bank.imobile",            // ICICI iMobile
            "com.axis.mobile",                        // Axis Mobile
            "com.msf.kbank.mobile",                   // Kotak 811
            "com.bankofbaroda.mconnect",              // bob World
            "com.pnb.mbanking",                       // PNB ONE
            // Password Managers & Auth
            "com.x8bit.bitwarden",                    // Bitwarden
            "com.onepassword.android",                // 1Password
            "com.agilebits.onepassword",
            "keepass2android.keepass2android",        // KeePass2Android
            "com.lastpass.lpandroid",                 // LastPass
            "com.google.android.apps.authenticator2", // Google Authenticator
            "com.authy.authy",                        // Authy
            "com.proton.authenticator"
        ).minus("in.amazon.mShop.android.shopping") // Keep Amazon controllable unless user enables it

        private val SENSITIVE_KEYWORDS = listOf(
            "upi", "bank", "netbanking", "mobilebanking", "imobile", "yono",
            "bitwarden", "1password", "keepass", "lastpass", "authenticator", "password", "vault"
        )

        fun matchesSensitivePattern(packageName: String): Boolean {
            val lower = packageName.lowercase()
            return SENSITIVE_KEYWORDS.any { lower.contains(it) }
        }

        fun isPackageProtectedInSet(packageName: String, protectedSet: Set<String>): Boolean {
            val pkg = packageName.trim()
            return pkg.isNotEmpty() && pkg in protectedSet
        }

        @Volatile
        private var instance: PrivacyShieldRepository? = null

        fun getInstance(context: Context): PrivacyShieldRepository {
            return instance ?: synchronized(this) {
                instance ?: PrivacyShieldRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
