package com.vesper.assistant.core.config

import android.content.Context
import com.vesper.assistant.core.personas.PersonaManager
import com.vesper.assistant.core.voices.VoiceRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

class ConfigRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore = SecureKeyStore(appContext)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    private fun storeKeyFor(provider: VoiceProvider): String = when (provider) {
        VoiceProvider.GOOGLE_GEMINI -> SecureKeyStore.KEY_GEMINI_API
        VoiceProvider.OPENAI -> SecureKeyStore.KEY_OPENAI_API
        VoiceProvider.ANTHROPIC -> SecureKeyStore.KEY_ANTHROPIC_API
        VoiceProvider.OPENROUTER -> SecureKeyStore.KEY_OPENROUTER_API
    }

    private fun savedKeyProviders(): Set<String> = VoiceProvider.entries
        .filter { keyStore.hasSecret(storeKeyFor(it)) }
        .map { it.id }
        .toSet()

    private fun loadModelsMap(): Map<String, String> = VoiceProvider.entries.associate { p ->
        p.id to prefs.getString("$KEY_MODEL_PREFIX${p.id}", p.defaultModel).orEmpty().ifBlank { p.defaultModel }
    }

    private fun loadStringList(key: String): List<String> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadDetectedModels(provider: VoiceProvider): List<String> =
        loadStringList("$KEY_DETECTED_PREFIX${provider.id}")

    private fun loadCustomHeaders(): List<CustomHeader> {
        val raw = prefs.getString(KEY_CUSTOM_HEADERS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val k = obj.optString("key").trim()
                    val v = obj.optString("value").trim()
                    if (k.isNotEmpty()) add(CustomHeader(k, v))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadConfig(): AppConfig {
        val apiMode = ApiMode.fromId(prefs.getString(KEY_API_MODE, null))
        val provider = VoiceProvider.fromId(prefs.getString(KEY_PROVIDER, null))
        val voiceId = prefs.getString(KEY_VOICE_ID, null)
            ?.takeIf { id -> VoiceRegistry.voices.any { it.id == id } }
            ?: VoiceRegistry.defaultVoice.id
        val personaId = prefs.getString(KEY_PERSONA_ID, null)
            ?.takeIf { id -> PersonaManager.personas.any { it.id == id } }
            ?: PersonaManager.defaultPersona.id

        val baseConfig = AppConfig(
            apiMode = apiMode,
            provider = provider,
            customBaseUrl = prefs.getString(KEY_CUSTOM_BASE_URL, "").orEmpty(),
            customModelId = prefs.getString(KEY_CUSTOM_MODEL_ID, "").orEmpty(),
            customProtocol = CustomApiProtocol.fromId(prefs.getString(KEY_CUSTOM_PROTOCOL, null)),
            customHeaders = loadCustomHeaders(),
            customTimeoutSeconds = prefs.getInt(
                KEY_CUSTOM_TIMEOUT_SEC,
                AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC
            ).coerceIn(AppConfig.MIN_CUSTOM_TIMEOUT_SEC, AppConfig.MAX_CUSTOM_TIMEOUT_SEC),
            customVoiceEndpointOverride = prefs.getString(KEY_CUSTOM_VOICE_ENDPOINT, "").orEmpty(),
            customDetectedModels = loadStringList(KEY_CUSTOM_DETECTED_MODELS),
            selectedModelsByProvider = loadModelsMap(),
            detectedModels = loadDetectedModels(provider),
            selectedVoiceId = voiceId,
            selectedPersonaId = personaId,
            outputVolume = prefs.getFloat(KEY_OUTPUT_VOLUME, 1.0f).coerceIn(0f, 1f),
            speechSpeed = prefs.getFloat(KEY_SPEECH_SPEED, 1.0f).coerceIn(0.75f, 1.50f),
            savedKeyProviders = savedKeyProviders(),
            hasCustomKey = keyStore.hasSecret(SecureKeyStore.KEY_CUSTOM_API),
            executionMode = ExecutionMode.fromId(prefs.getString(KEY_EXECUTION_MODE, ExecutionMode.FAST.id)),
            hasCompletedOnboarding = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false),
            floatingTriggerEnabled = prefs.getBoolean(KEY_FLOATING_TRIGGER, false),
            visionDailyCap = prefs.getInt(KEY_VISION_DAILY_CAP, AppConfig.DEFAULT_VISION_DAILY_CAP),
            memoryEnabled = prefs.getBoolean(KEY_MEMORY_ENABLED, true),
            soundCuesEnabled = prefs.getBoolean(KEY_SOUND_CUES_ENABLED, true)
        )

        val migratedProviders = loadOrMigrateSavedProviders(baseConfig)
        return baseConfig.copy(savedProviders = SavedProviderProfile.sortForDisplay(migratedProviders))
    }

    private fun loadOrMigrateSavedProviders(base: AppConfig): List<SavedProviderProfile> {
        val raw = prefs.getString(KEY_SAVED_PROVIDERS, null)
        if (raw != null) {
            return parseSavedProviders(raw)
        }

        // One-time migration from legacy single-provider settings so existing users keep their setup
        val migrated = mutableListOf<SavedProviderProfile>()
        val directKey = keyStore.readSecret(storeKeyFor(base.provider))
        if (directKey.isNotBlank()) {
            val model = base.selectedModelsByProvider[base.provider.id]
                ?.takeIf { it.isNotBlank() }
                ?: base.provider.defaultModel
            val profile = SavedProviderProfile(
                apiMode = ApiMode.DIRECT,
                displayName = SavedProviderProfile.shortDirectName(base.provider),
                directProvider = base.provider,
                modelId = model,
                personaId = base.selectedPersonaId,
                isEnabled = true,
                priorityRank = 1,
                hasApiKey = true
            )
            keyStore.saveSecret(profile.secretKeyAlias, directKey)
            migrated.add(profile)
        }

        if (base.customBaseUrl.isNotBlank() && base.customModelId.isNotBlank()) {
            val customKey = keyStore.readSecret(SecureKeyStore.KEY_CUSTOM_API)
            val profile = SavedProviderProfile(
                apiMode = ApiMode.CUSTOM,
                displayName = SavedProviderProfile.inferCustomDisplayName(base.customBaseUrl),
                baseUrl = base.customBaseUrl,
                modelId = base.customModelId,
                protocol = base.customProtocol,
                customHeaders = base.customHeaders,
                timeoutSeconds = base.customTimeoutSeconds,
                voiceEndpointOverride = base.customVoiceEndpointOverride,
                personaId = base.selectedPersonaId,
                isEnabled = true,
                priorityRank = migrated.size + 1,
                hasApiKey = customKey.isNotBlank()
            )
            if (customKey.isNotBlank()) {
                keyStore.saveSecret(profile.secretKeyAlias, customKey)
            }
            migrated.add(profile)
        }

        val normalized = SavedProviderProfile.reindexPriorities(migrated)
        persistSavedProviders(normalized)
        return normalized
    }

    private fun parseSavedProviders(raw: String): List<SavedProviderProfile> = try {
        val arr = JSONArray(raw)
        val list = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val headersArr = obj.optJSONArray("customHeaders")
                val headers = buildList {
                    if (headersArr != null) {
                        for (h in 0 until headersArr.length()) {
                            val hObj = headersArr.optJSONObject(h) ?: continue
                            val k = hObj.optString("key").trim()
                            val v = hObj.optString("value").trim()
                            if (k.isNotEmpty()) add(CustomHeader(k, v))
                        }
                    }
                }
                val rank = if (obj.has("priorityRank") && !obj.isNull("priorityRank")) {
                    obj.optInt("priorityRank").takeIf { it > 0 }
                } else null

                val directProvider = VoiceProvider.fromId(obj.optString("directProvider"))
                val apiMode = ApiMode.fromId(obj.optString("apiMode"))
                val baseUrl = obj.optString("baseUrl").orEmpty()
                val rawName = obj.optString("displayName").trim()
                val displayName = rawName.ifBlank {
                    if (apiMode == ApiMode.DIRECT) SavedProviderProfile.shortDirectName(directProvider)
                    else SavedProviderProfile.inferCustomDisplayName(baseUrl)
                }

                add(
                    SavedProviderProfile(
                        id = id,
                        apiMode = apiMode,
                        displayName = displayName,
                        directProvider = directProvider,
                        baseUrl = baseUrl,
                        modelId = obj.optString("modelId").orEmpty(),
                        protocol = CustomApiProtocol.fromId(obj.optString("protocol")),
                        customHeaders = headers,
                        timeoutSeconds = obj.optInt("timeoutSeconds", AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC)
                            .coerceIn(AppConfig.MIN_CUSTOM_TIMEOUT_SEC, AppConfig.MAX_CUSTOM_TIMEOUT_SEC),
                        voiceEndpointOverride = obj.optString("voiceEndpointOverride").orEmpty(),
                        personaId = obj.optString("personaId")
                            .takeIf { p -> PersonaManager.personas.any { it.id == p } }
                            ?: PersonaManager.defaultPersona.id,
                        isEnabled = obj.optBoolean("isEnabled", true),
                        priorityRank = rank,
                        hasApiKey = keyStore.hasSecret("${SavedProviderProfile.KEY_PREFIX}$id"),
                        createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis())
                    )
                )
            }
        }
        SavedProviderProfile.reindexPriorities(list)
    } catch (_: Exception) {
        emptyList()
    }

    private fun persistSavedProviders(list: List<SavedProviderProfile>) {
        val arr = JSONArray()
        list.forEach { p ->
            val headersArr = JSONArray()
            p.customHeaders.forEach { h ->
                headersArr.put(JSONObject().put("key", h.key).put("value", h.value))
            }
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("apiMode", p.apiMode.id)
                    put("displayName", p.displayName)
                    put("directProvider", p.directProvider.id)
                    put("baseUrl", p.baseUrl)
                    put("modelId", p.modelId)
                    put("protocol", p.protocol.id)
                    put("customHeaders", headersArr)
                    put("timeoutSeconds", p.timeoutSeconds)
                    put("voiceEndpointOverride", p.voiceEndpointOverride)
                    put("personaId", p.personaId)
                    put("isEnabled", p.isEnabled)
                    if (p.priorityRank != null && p.priorityRank > 0) {
                        put("priorityRank", p.priorityRank)
                    } else {
                        put("priorityRank", JSONObject.NULL)
                    }
                    put("createdAtMs", p.createdAtMs)
                }
            )
        }
        prefs.edit().putString(KEY_SAVED_PROVIDERS, arr.toString()).apply()
    }

    fun getApiKey(provider: VoiceProvider, apiMode: ApiMode = _config.value.apiMode): String {
        val matched = _config.value.savedProviders.firstOrNull {
            it.isEnabled && it.apiMode == apiMode && (apiMode == ApiMode.CUSTOM || it.directProvider == provider)
        }
        if (matched != null) {
            val savedKey = keyStore.readSecret(matched.secretKeyAlias)
            if (savedKey.isNotBlank()) return savedKey
        }
        if (apiMode == ApiMode.CUSTOM) {
            return keyStore.readSecret(SecureKeyStore.KEY_CUSTOM_API)
        }
        return keyStore.readSecret(storeKeyFor(provider))
    }

    fun getSavedProviderApiKey(providerId: String): String =
        keyStore.readSecret("${SavedProviderProfile.KEY_PREFIX}$providerId")

    fun getCustomApiKey(): String = keyStore.readSecret(SecureKeyStore.KEY_CUSTOM_API)

    fun getDirectApiKey(provider: VoiceProvider): String = keyStore.readSecret(storeKeyFor(provider))

    fun upsertSavedProvider(
        profile: SavedProviderProfile,
        apiKey: String,
        clearKeyIfBlank: Boolean
    ): SavedProviderProfile {
        val trimmedKey = apiKey.trim()
        when {
            trimmedKey.isNotEmpty() -> keyStore.saveSecret(profile.secretKeyAlias, trimmedKey)
            clearKeyIfBlank -> keyStore.removeSecret(profile.secretKeyAlias)
        }

        // Also keep legacy single-provider vault updated for backward compatibility (e.g., VoicePreviewPlayer)
        if (profile.apiMode == ApiMode.DIRECT && trimmedKey.isNotEmpty()) {
            keyStore.saveSecret(storeKeyFor(profile.directProvider), trimmedKey)
        } else if (profile.apiMode == ApiMode.CUSTOM && trimmedKey.isNotEmpty()) {
            keyStore.saveSecret(SecureKeyStore.KEY_CUSTOM_API, trimmedKey)
        }

        val currentList = _config.value.savedProviders.toMutableList()
        val existingIdx = currentList.indexOfFirst { it.id == profile.id }
        val updatedProfile = profile.copy(
            displayName = profile.displayName.trim().ifBlank {
                if (profile.apiMode == ApiMode.DIRECT) SavedProviderProfile.shortDirectName(profile.directProvider)
                else SavedProviderProfile.inferCustomDisplayName(profile.baseUrl)
            },
            baseUrl = if (profile.apiMode == ApiMode.CUSTOM) CustomApiProtocol.normalizeBaseUrl(profile.baseUrl) else "",
            modelId = profile.modelId.trim(),
            voiceEndpointOverride = CustomApiProtocol.normalizeBaseUrl(profile.voiceEndpointOverride),
            customHeaders = profile.customHeaders
                .map { CustomHeader(it.key.trim(), it.value.trim()) }
                .filter { it.key.isNotEmpty() },
            timeoutSeconds = profile.timeoutSeconds.coerceIn(
                AppConfig.MIN_CUSTOM_TIMEOUT_SEC,
                AppConfig.MAX_CUSTOM_TIMEOUT_SEC
            ),
            personaId = PersonaManager.findById(profile.personaId).id,
            hasApiKey = keyStore.hasSecret(profile.secretKeyAlias)
        )

        val finalProfile = if (existingIdx >= 0) {
            val existing = currentList[existingIdx]
            val preserved = updatedProfile.copy(
                isEnabled = existing.isEnabled,
                priorityRank = existing.priorityRank,
                createdAtMs = existing.createdAtMs
            )
            currentList[existingIdx] = preserved
            preserved
        } else {
            // Auto-pin the very first saved provider as Priority 1 for instant readiness
            val withInitialPin = if (currentList.none { it.isPinned }) {
                updatedProfile.copy(priorityRank = 1)
            } else {
                updatedProfile
            }
            currentList.add(withInitialPin)
            withInitialPin
        }

        val normalized = SavedProviderProfile.sortForDisplay(
            SavedProviderProfile.reindexPriorities(currentList)
        )
        persistSavedProviders(normalized)
        syncPrimaryFromList(normalized)
        return finalProfile
    }

    fun toggleSavedProviderEnabled(providerId: String) {
        val updated = _config.value.savedProviders.map {
            if (it.id == providerId) it.copy(isEnabled = !it.isEnabled) else it
        }
        val sorted = SavedProviderProfile.sortForDisplay(updated)
        persistSavedProviders(sorted)
        syncPrimaryFromList(sorted)
    }

    fun toggleSavedProviderPin(providerId: String) {
        val updated = SavedProviderProfile.sortForDisplay(
            SavedProviderProfile.togglePin(_config.value.savedProviders, providerId)
        )
        persistSavedProviders(updated)
        syncPrimaryFromList(updated)
    }

    /**
     * Deletes a saved provider and returns the deleted (profile, decryptedApiKey) pair for Undo.
     */
    fun deleteSavedProvider(providerId: String): Pair<SavedProviderProfile, String>? {
        val target = _config.value.savedProviders.firstOrNull { it.id == providerId } ?: return null
        val savedKey = keyStore.readSecret(target.secretKeyAlias)
        keyStore.removeSecret(target.secretKeyAlias)
        val remaining = SavedProviderProfile.sortForDisplay(
            SavedProviderProfile.reindexPriorities(
                _config.value.savedProviders.filterNot { it.id == providerId }
            )
        )
        persistSavedProviders(remaining)
        syncPrimaryFromList(remaining)
        return target to savedKey
    }

    fun restoreSavedProvider(profile: SavedProviderProfile, apiKey: String) {
        if (apiKey.isNotBlank()) {
            keyStore.saveSecret(profile.secretKeyAlias, apiKey)
        }
        val updated = (_config.value.savedProviders.filterNot { it.id == profile.id } + profile.copy(
            hasApiKey = keyStore.hasSecret(profile.secretKeyAlias)
        ))
        val sorted = SavedProviderProfile.sortForDisplay(SavedProviderProfile.reindexPriorities(updated))
        persistSavedProviders(sorted)
        syncPrimaryFromList(sorted)
    }

    private fun syncPrimaryFromList(providers: List<SavedProviderProfile>) {
        val primary = providers.firstOrNull { it.isEnabled && it.isPinned }
            ?: providers.firstOrNull { it.isEnabled }
        _config.update { current ->
            if (primary == null) {
                current.copy(
                    savedProviders = providers,
                    savedKeyProviders = savedKeyProviders(),
                    hasCustomKey = keyStore.hasSecret(SecureKeyStore.KEY_CUSTOM_API)
                )
            } else if (primary.apiMode == ApiMode.DIRECT) {
                current.copy(
                    apiMode = ApiMode.DIRECT,
                    provider = primary.directProvider,
                    selectedPersonaId = primary.personaId,
                    savedProviders = providers,
                    savedKeyProviders = savedKeyProviders(),
                    hasCustomKey = keyStore.hasSecret(SecureKeyStore.KEY_CUSTOM_API)
                )
            } else {
                current.copy(
                    apiMode = ApiMode.CUSTOM,
                    customBaseUrl = primary.baseUrl,
                    customModelId = primary.modelId,
                    customProtocol = primary.protocol,
                    customHeaders = primary.customHeaders,
                    customTimeoutSeconds = primary.timeoutSeconds,
                    customVoiceEndpointOverride = primary.voiceEndpointOverride,
                    selectedPersonaId = primary.personaId,
                    savedProviders = providers,
                    savedKeyProviders = savedKeyProviders(),
                    hasCustomKey = keyStore.hasSecret(SecureKeyStore.KEY_CUSTOM_API)
                )
            }
        }
    }

    fun saveDirectConfig(
        provider: VoiceProvider,
        apiKey: String,
        model: String,
        personaId: String
    ) {
        val cleanedModel = model.trim().ifBlank { provider.defaultModel }
        val validPersonaId = PersonaManager.findById(personaId).id

        prefs.edit()
            .putString(KEY_API_MODE, ApiMode.DIRECT.id)
            .putString(KEY_PROVIDER, provider.id)
            .putString("$KEY_MODEL_PREFIX${provider.id}", cleanedModel)
            .putString(KEY_PERSONA_ID, validPersonaId)
            .apply()

        if (apiKey.isNotBlank()) {
            keyStore.saveSecret(storeKeyFor(provider), apiKey.trim())
        }

        _config.update {
            it.copy(
                apiMode = ApiMode.DIRECT,
                provider = provider,
                selectedModelsByProvider = loadModelsMap(),
                detectedModels = loadDetectedModels(provider),
                selectedPersonaId = validPersonaId,
                savedKeyProviders = savedKeyProviders(),
                hasCustomKey = keyStore.hasSecret(SecureKeyStore.KEY_CUSTOM_API)
            )
        }
    }

    fun saveCustomConfig(
        baseUrl: String,
        apiKey: String,
        clearKeyIfBlank: Boolean,
        modelId: String,
        protocol: CustomApiProtocol,
        customHeaders: List<CustomHeader>,
        timeoutSeconds: Int,
        voiceEndpointOverride: String
    ) {
        val cleanedUrl = CustomApiProtocol.normalizeBaseUrl(baseUrl)
        val cleanedModel = modelId.trim()
        val cleanedVoiceUrl = CustomApiProtocol.normalizeBaseUrl(voiceEndpointOverride)
        val clampedTimeout = timeoutSeconds.coerceIn(
            AppConfig.MIN_CUSTOM_TIMEOUT_SEC,
            AppConfig.MAX_CUSTOM_TIMEOUT_SEC
        )
        val cleanHeaders = customHeaders
            .map { CustomHeader(it.key.trim(), it.value.trim()) }
            .filter { it.key.isNotEmpty() }

        val headersJson = JSONArray()
        cleanHeaders.forEach {
            headersJson.put(JSONObject().put("key", it.key).put("value", it.value))
        }

        prefs.edit()
            .putString(KEY_API_MODE, ApiMode.CUSTOM.id)
            .putString(KEY_CUSTOM_BASE_URL, cleanedUrl)
            .putString(KEY_CUSTOM_MODEL_ID, cleanedModel)
            .putString(KEY_CUSTOM_PROTOCOL, protocol.id)
            .putString(KEY_CUSTOM_HEADERS, headersJson.toString())
            .putInt(KEY_CUSTOM_TIMEOUT_SEC, clampedTimeout)
            .putString(KEY_CUSTOM_VOICE_ENDPOINT, cleanedVoiceUrl)
            .apply()

        when {
            apiKey.isNotBlank() -> keyStore.saveSecret(SecureKeyStore.KEY_CUSTOM_API, apiKey.trim())
            clearKeyIfBlank -> keyStore.removeSecret(SecureKeyStore.KEY_CUSTOM_API)
        }

        _config.update {
            it.copy(
                apiMode = ApiMode.CUSTOM,
                customBaseUrl = cleanedUrl,
                customModelId = cleanedModel,
                customProtocol = protocol,
                customHeaders = cleanHeaders,
                customTimeoutSeconds = clampedTimeout,
                customVoiceEndpointOverride = cleanedVoiceUrl,
                hasCustomKey = keyStore.hasSecret(SecureKeyStore.KEY_CUSTOM_API)
            )
        }
    }

    fun saveDetectedModels(provider: VoiceProvider, models: List<String>) {
        val arr = JSONArray()
        models.forEach { arr.put(it) }
        prefs.edit().putString("$KEY_DETECTED_PREFIX${provider.id}", arr.toString()).apply()
        if (_config.value.provider == provider) {
            _config.update { it.copy(detectedModels = models) }
        }
    }

    fun saveCustomDetectedModels(models: List<String>) {
        val arr = JSONArray()
        models.forEach { arr.put(it) }
        prefs.edit().putString(KEY_CUSTOM_DETECTED_MODELS, arr.toString()).apply()
        _config.update { it.copy(customDetectedModels = models) }
    }

    fun setSelectedVoice(voiceId: String) {
        val validId = VoiceRegistry.findById(voiceId).id
        prefs.edit().putString(KEY_VOICE_ID, validId).apply()
        _config.update { it.copy(selectedVoiceId = validId) }
    }

    fun setOutputVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        prefs.edit().putFloat(KEY_OUTPUT_VOLUME, clamped).apply()
        _config.update { it.copy(outputVolume = clamped) }
    }

    fun setSpeechSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 1.50f)
        prefs.edit().putFloat(KEY_SPEECH_SPEED, clamped).apply()
        _config.update { it.copy(speechSpeed = clamped) }
    }

    fun setExecutionMode(mode: ExecutionMode) {
        prefs.edit().putString(KEY_EXECUTION_MODE, mode.id).apply()
        _config.update { it.copy(executionMode = mode) }
    }

    fun setOnboardingCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply()
        _config.update { it.copy(hasCompletedOnboarding = completed) }
    }

    fun setFloatingTriggerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FLOATING_TRIGGER, enabled).apply()
        _config.update { it.copy(floatingTriggerEnabled = enabled) }
    }

    fun setVisionDailyCap(cap: Int) {
        val normalized = if (cap <= 0) 0 else cap.coerceIn(10, 200)
        prefs.edit().putInt(KEY_VISION_DAILY_CAP, normalized).apply()
        _config.update { it.copy(visionDailyCap = normalized) }
    }

    fun setMemoryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MEMORY_ENABLED, enabled).apply()
        _config.update { it.copy(memoryEnabled = enabled) }
    }

    fun setSoundCuesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SOUND_CUES_ENABLED, enabled).apply()
        _config.update { it.copy(soundCuesEnabled = enabled) }
    }

    companion object {
        private const val PREFS_NAME = "vesper_config_v2"
        private const val KEY_SAVED_PROVIDERS = "saved_providers_v1"
        private const val KEY_API_MODE = "api_mode"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_CUSTOM_BASE_URL = "custom_base_url"
        private const val KEY_CUSTOM_MODEL_ID = "custom_model_id"
        private const val KEY_CUSTOM_PROTOCOL = "custom_protocol"
        private const val KEY_CUSTOM_HEADERS = "custom_headers"
        private const val KEY_CUSTOM_TIMEOUT_SEC = "custom_timeout_sec"
        private const val KEY_CUSTOM_VOICE_ENDPOINT = "custom_voice_endpoint"
        private const val KEY_CUSTOM_DETECTED_MODELS = "custom_detected_models"
        private const val KEY_MODEL_PREFIX = "model_"
        private const val KEY_DETECTED_PREFIX = "detected_models_"
        private const val KEY_VOICE_ID = "selected_voice_id"
        private const val KEY_PERSONA_ID = "selected_persona_id"
        private const val KEY_OUTPUT_VOLUME = "output_volume"
        private const val KEY_SPEECH_SPEED = "speech_speed"
        private const val KEY_EXECUTION_MODE = "execution_mode"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        private const val KEY_FLOATING_TRIGGER = "floating_trigger_enabled"
        private const val KEY_VISION_DAILY_CAP = "vision_daily_cap"
        private const val KEY_MEMORY_ENABLED = "memory_enabled"
        private const val KEY_SOUND_CUES_ENABLED = "sound_cues_enabled"
    }
}
