package com.vesper.assistant.core.config

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupPayload(
    val version: Int = CURRENT_BACKUP_VERSION,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val includeApiKeys: Boolean = false,
    val configJson: JSONObject = JSONObject(),
    val providersJson: JSONArray = JSONArray(),
    val customPersonasJson: JSONArray = JSONArray(),
    val memoriesJson: JSONArray = JSONArray(),
    val privacyShieldPackages: Set<String> = emptySet(),
    val apiKeysMap: Map<String, String> = emptyMap()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("format", "vesper_backup")
        put("version", version)
        put("exportedAtMs", exportedAtMs)
        put("includeApiKeys", includeApiKeys)
        put("config", configJson)
        put("providers", providersJson)
        put("customPersonas", customPersonasJson)
        put("memories", memoriesJson)
        put("privacyShield", JSONArray().apply { privacyShieldPackages.sorted().forEach { put(it) } })
        if (includeApiKeys && apiKeysMap.isNotEmpty()) {
            put("apiKeys", JSONObject().apply {
                apiKeysMap.forEach { (id, key) -> if (key.isNotBlank()) put(id, key) }
            })
        }
    }

    companion object {
        const val CURRENT_BACKUP_VERSION = 2

        fun fromJson(obj: JSONObject): BackupPayload {
            if (obj.optString("format") != "vesper_backup") {
                throw IllegalArgumentException("File is not a valid VESPER backup.")
            }
            val shieldArr = obj.optJSONArray("privacyShield") ?: JSONArray()
            val shieldSet = buildSet {
                for (i in 0 until shieldArr.length()) {
                    val pkg = shieldArr.optString(i).trim()
                    if (pkg.isNotEmpty()) add(pkg)
                }
            }
            val keysObj = obj.optJSONObject("apiKeys")
            val keysMap = buildMap {
                if (keysObj != null) {
                    val it = keysObj.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        val v = keysObj.optString(k)
                        if (v.isNotBlank()) put(k, v)
                    }
                }
            }
            return BackupPayload(
                version = obj.optInt("version", 1),
                exportedAtMs = obj.optLong("exportedAtMs", 0L),
                includeApiKeys = obj.optBoolean("includeApiKeys", false),
                configJson = obj.optJSONObject("config") ?: JSONObject(),
                providersJson = obj.optJSONArray("providers") ?: JSONArray(),
                customPersonasJson = obj.optJSONArray("customPersonas") ?: JSONArray(),
                memoriesJson = obj.optJSONArray("memories") ?: JSONArray(),
                privacyShieldPackages = shieldSet,
                apiKeysMap = keysMap
            )
        }
    }
}

/**
 * Password-protected AES-256-GCM (PBKDF2WithHmacSHA256) `.vesper` backup export/import utility.
 * API keys are excluded by default unless the user explicitly checks "Include API Keys".
 */
object BackupManager {
    private const val MAGIC = "VESPER_BACKUP_V2"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val ITERATIONS = 65_536
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    fun encryptPayload(payload: BackupPayload, password: String): String {
        val cleanPassword = password
        if (cleanPassword.length < 4) {
            throw IllegalArgumentException("Backup password must be at least 4 characters.")
        }
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val key = deriveKey(cleanPassword, salt)

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plaintext = payload.toJson().toString().toByteArray(Charsets.UTF_8)
        val ciphertext = cipher.doFinal(plaintext)

        val envelope = JSONObject()
            .put("magic", MAGIC)
            .put("kdf", KDF_ALGORITHM)
            .put("iter", ITERATIONS)
            .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        return envelope.toString()
    }

    fun decryptPayload(encryptedText: String, password: String): BackupPayload {
        if (password.isEmpty()) {
            throw IllegalArgumentException("Enter the backup password to restore.")
        }
        val envelope = try {
            JSONObject(encryptedText.trim())
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid .vesper backup file.")
        }
        if (envelope.optString("magic") != MAGIC) {
            throw IllegalArgumentException("Unsupported backup format or version.")
        }
        val iterations = envelope.optInt("iter", ITERATIONS).coerceIn(10_000, 300_000)
        val salt = Base64.decode(envelope.optString("salt"), Base64.NO_WRAP)
        val iv = Base64.decode(envelope.optString("iv"), Base64.NO_WRAP)
        val ciphertext = Base64.decode(envelope.optString("data"), Base64.NO_WRAP)

        val key = deriveKey(password, salt, iterations)
        val plaintext = try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            throw IllegalArgumentException("Incorrect password or corrupted backup file.")
        }
        return BackupPayload.fromJson(JSONObject(String(plaintext, Charsets.UTF_8)))
    }

    /**
     * Builds the raw unencrypted config snapshot JSON for export.
     */
    fun buildConfigJson(config: AppConfig): JSONObject = JSONObject()
        .put("selectedVoiceId", config.selectedVoiceId)
        .put("selectedPersonaId", config.selectedPersonaId)
        .put("outputVolume", config.outputVolume.toDouble())
        .put("speechSpeed", config.speechSpeed.toDouble())
        .put("executionMode", config.executionMode.id)
        .put("floatingTriggerEnabled", config.floatingTriggerEnabled)
        .put("visionDailyCap", config.visionDailyCap)
        .put("memoryEnabled", config.memoryEnabled)

    fun buildProvidersJson(providers: List<SavedProviderProfile>): JSONArray = JSONArray().apply {
        providers.forEach { p ->
            put(JSONObject().apply {
                put("id", p.id)
                put("apiMode", p.apiMode.id)
                put("displayName", p.displayName)
                put("directProvider", p.directProvider.id)
                put("baseUrl", p.baseUrl)
                put("modelId", p.modelId)
                put("protocol", p.protocol.id)
                put("timeoutSeconds", p.timeoutSeconds)
                put("voiceEndpointOverride", p.voiceEndpointOverride)
                put("personaId", p.personaId)
                put("isEnabled", p.isEnabled)
                if (p.priorityRank != null) put("priorityRank", p.priorityRank)
                put("customHeaders", JSONArray().apply {
                    p.customHeaders.forEach { h ->
                        put(JSONObject().put("key", h.key).put("value", h.value))
                    }
                })
            })
        }
    }

    fun parseProvidersJson(array: JSONArray): List<SavedProviderProfile> = buildList {
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
            val headersArr = obj.optJSONArray("customHeaders")
            val headers = buildList {
                if (headersArr != null) {
                    for (j in 0 until headersArr.length()) {
                        val h = headersArr.optJSONObject(j) ?: continue
                        val k = h.optString("key").trim()
                        if (k.isNotEmpty()) add(CustomHeader(k, h.optString("value").trim()))
                    }
                }
            }
            val rank = if (obj.has("priorityRank") && !obj.isNull("priorityRank")) {
                obj.optInt("priorityRank").takeIf { it > 0 }
            } else null
            add(
                SavedProviderProfile(
                    id = id,
                    apiMode = ApiMode.fromId(obj.optString("apiMode")),
                    displayName = obj.optString("displayName").ifBlank { "Provider" },
                    directProvider = VoiceProvider.fromId(obj.optString("directProvider")),
                    baseUrl = obj.optString("baseUrl"),
                    modelId = obj.optString("modelId"),
                    protocol = CustomApiProtocol.fromId(obj.optString("protocol")),
                    customHeaders = headers,
                    timeoutSeconds = obj.optInt("timeoutSeconds", AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC),
                    voiceEndpointOverride = obj.optString("voiceEndpointOverride"),
                    personaId = obj.optString("personaId"),
                    isEnabled = obj.optBoolean("isEnabled", true),
                    priorityRank = rank
                )
            )
        }
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int = ITERATIONS): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_LENGTH_BITS)
        val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
        val bytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }
}
