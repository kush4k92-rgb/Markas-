package com.vesper.assistant.core.phone_control

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

data class SimSlotInfo(
    val subscriptionId: Int,
    val slotIndex: Int, // 0-based (0 = SIM 1, 1 = SIM 2)
    val displayName: String,
    val carrierName: String
) {
    val slotNumber: Int get() = slotIndex + 1
}

/**
 * Dual-SIM helper resolving active SIM subscriptions, binding SmsManager to a chosen SIM slot,
 * and attaching TelecomManager PhoneAccountHandle extras for outgoing calls.
 * Always degrades gracefully to the device default SIM when READ_PHONE_STATE is absent.
 */
object DualSimHelper {

    @SuppressLint("MissingPermission")
    fun listActiveSims(context: Context): List<SimSlotInfo> {
        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhoneState) return emptyList()

        return try {
            val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                ?: return emptyList()
            val list = subManager.activeSubscriptionInfoList.orEmpty()
            list.map { info ->
                SimSlotInfo(
                    subscriptionId = info.subscriptionId,
                    slotIndex = info.simSlotIndex.coerceAtLeast(0),
                    displayName = info.displayName?.toString()?.trim().orEmpty().ifBlank { "SIM ${info.simSlotIndex + 1}" },
                    carrierName = info.carrierName?.toString()?.trim().orEmpty()
                )
            }.sortedBy { it.slotIndex }
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Pure deterministic matcher selecting a SIM subscription by 1-based slot number
     * ("sim 1" / "sim 2") or carrier/display name substring.
     */
    fun resolveSim(
        availableSims: List<SimSlotInfo>,
        preferredSlot: Int? = null,
        carrierHint: String? = null
    ): SimSlotInfo? {
        if (availableSims.isEmpty()) return null
        if (preferredSlot != null && preferredSlot >= 1) {
            availableSims.firstOrNull { it.slotNumber == preferredSlot }?.let { return it }
        }
        val hint = carrierHint?.trim()?.lowercase().orEmpty()
        if (hint.isNotEmpty()) {
            availableSims.firstOrNull {
                it.carrierName.lowercase().contains(hint) || it.displayName.lowercase().contains(hint)
            }?.let { return it }
        }
        return null
    }

    /**
     * Parses SIM preference phrases like "using sim 2", "from sim 1", "sim2", or carrier names.
     */
    fun parsePreferredSimSlot(text: String): Int? {
        val lower = text.lowercase()
        return when {
            Regex("""\bsim\s*1\b""").containsMatchIn(lower) -> 1
            Regex("""\bsim\s*2\b""").containsMatchIn(lower) -> 2
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    fun resolveSmsManager(
        context: Context,
        preferredSlot: Int? = null,
        carrierHint: String? = null
    ): Pair<SmsManager, SimSlotInfo?> {
        val targetSim = resolveSim(listActiveSims(context), preferredSlot, carrierHint)
        val manager = if (targetSim != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                        .createForSubscriptionId(targetSim.subscriptionId)
                } else {
                    SmsManager.getSmsManagerForSubscriptionId(targetSim.subscriptionId)
                }
            } catch (_: Exception) {
                defaultSmsManager(context)
            }
        } else {
            defaultSmsManager(context)
        }
        return manager to targetSim
    }

    @Suppress("DEPRECATION")
    private fun defaultSmsManager(context: Context): SmsManager =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            SmsManager.getDefault()
        }

    /**
     * Attaches TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE to an ACTION_CALL intent when a
     * matching SIM slot is active and READ_PHONE_STATE is granted.
     */
    @SuppressLint("MissingPermission")
    fun attachCallSimAccountIfRequested(
        context: Context,
        intent: Intent,
        preferredSlot: Int? = null,
        carrierHint: String? = null
    ): SimSlotInfo? {
        if (preferredSlot == null && carrierHint.isNullOrBlank()) return null
        val targetSim = resolveSim(listActiveSims(context), preferredSlot, carrierHint) ?: return null
        try {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return targetSim
            val accounts = telecom.callCapablePhoneAccounts
            val indexMatch = accounts.getOrNull(targetSim.slotIndex)
            val idMatch = accounts.firstOrNull { account ->
                account.id.contains(targetSim.subscriptionId.toString())
            }
            val chosen = idMatch ?: indexMatch
            if (chosen != null) {
                intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, chosen)
            }
        } catch (_: SecurityException) {
            // Fall back safely to OS default SIM chooser
        } catch (_: Exception) {
        }
        return targetSim
    }
}
