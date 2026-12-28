package com.vesper.assistant

import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.ProviderHttpException
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.personas.PersonaManager
import com.vesper.assistant.core.phone_control.AutomationState
import com.vesper.assistant.core.phone_control.ConnectivityCommand
import com.vesper.assistant.core.phone_control.ConnectivityTarget
import com.vesper.assistant.core.phone_control.ContactCandidate
import com.vesper.assistant.core.phone_control.IntentClassification
import com.vesper.assistant.core.phone_control.IntentGuard
import com.vesper.assistant.core.phone_control.PendingTaskState
import com.vesper.assistant.core.phone_control.PendingTaskType
import com.vesper.assistant.core.phone_control.PermissionCategory
import com.vesper.assistant.core.phone_control.PermissionId
import com.vesper.assistant.core.phone_control.PermissionItemState
import com.vesper.assistant.core.phone_control.PermissionManager
import com.vesper.assistant.core.phone_control.PhoneControlEngine
import com.vesper.assistant.core.phone_control.PhoneControlOrchestrator
import com.vesper.assistant.core.phone_control.PhoneControlTools
import com.vesper.assistant.core.phone_control.VesperAccessibilityService
import com.vesper.assistant.core.sessions.SessionRecord
import com.vesper.assistant.core.voice_engine.AudioPipeline
import com.vesper.assistant.core.voices.VoiceGender
import com.vesper.assistant.core.voices.VoiceRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.util.TimeZone

class VesperCoreTest {

    @Test
    fun voiceRegistryMatchesExactTenVoicesSplitFiveMaleFiveFemale() {
        val voices = VoiceRegistry.voices
        assertEquals(10, voices.size)
        assertEquals(
            listOf("Marcus", "Julian", "Arthur", "David", "Lucas"),
            VoiceRegistry.maleVoices.map { it.name }
        )
        assertEquals(
            listOf("Elena", "Sophia", "Clara", "Maya", "Evelyn"),
            VoiceRegistry.femaleVoices.map { it.name }
        )
        assertEquals(5, voices.count { it.gender == VoiceGender.MALE })
        assertEquals(5, voices.count { it.gender == VoiceGender.FEMALE })
        assertEquals(10, voices.map { it.geminiVoiceId }.toSet().size)
        assertEquals(10, voices.map { it.openAiVoiceId }.toSet().size)
        voices.forEach { v ->
            assertTrue(v.providerVoiceId(VoiceProvider.GOOGLE_GEMINI).isNotBlank())
            assertTrue(v.providerVoiceId(VoiceProvider.OPENAI).isNotBlank())
            assertTrue(v.previewText.isNotBlank())
        }
    }

    @Test
    fun appConfigAutoRoutesVoiceAndChatModelsSafely() {
        val liveConfig = AppConfig(
            provider = VoiceProvider.GOOGLE_GEMINI,
            selectedModelsByProvider = mapOf(VoiceProvider.GOOGLE_GEMINI.id to "gemini-live-1")
        )
        assertFalse(AppConfig.isVoiceOnlyModel(VoiceProvider.GOOGLE_GEMINI, liveConfig.activeChatModel))
        assertTrue(AppConfig.isVoiceOnlyModel(VoiceProvider.GOOGLE_GEMINI, liveConfig.activeVoiceModel))
        assertTrue(liveConfig.fallbackChatModels.isNotEmpty())

        val textConfig = AppConfig(
            provider = VoiceProvider.GOOGLE_GEMINI,
            selectedModelsByProvider = mapOf(VoiceProvider.GOOGLE_GEMINI.id to "gemini-2.5-flash")
        )
        assertEquals("gemini-2.5-flash", textConfig.activeChatModel)
        assertTrue(AppConfig.isVoiceOnlyModel(VoiceProvider.GOOGLE_GEMINI, textConfig.activeVoiceModel))
    }

    @Test
    fun personaManagerInjectsDynamicLocalTimeAndBuildsModePrompts() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val voicePrompt = PersonaManager.buildSystemInstruction(
            persona = PersonaManager.findById("business_coach"),
            voice = VoiceRegistry.findById("marcus"),
            isVoiceMode = true,
            nowMs = 1_766_796_823_000L,
            timeZone = tz
        )
        assertTrue(voicePrompt.contains("Marcus"))
        assertTrue(voicePrompt.contains("CURRENT LOCAL TIME:"))
        assertTrue(voicePrompt.contains("Asia/Kolkata"))
        assertTrue(voicePrompt.contains("VOICE DELIVERY"))

        val chatPrompt = PersonaManager.buildSystemInstruction(
            persona = PersonaManager.findById("strategy_mentor"),
            voice = VoiceRegistry.findById("elena"),
            isVoiceMode = false,
            nowMs = 1_766_796_823_000L,
            timeZone = tz
        )
        assertTrue(chatPrompt.contains("Elena"))
        assertTrue(chatPrompt.contains("CHAT DELIVERY"))
        assertTrue(chatPrompt.contains("markdown"))
    }

    @Test
    fun sessionRecordDerivesConciseTwoToFourWordTitles() {
        assertEquals("4 min", SessionRecord.formatDuration(240L))
        assertEquals("35 sec", SessionRecord.formatDuration(35L))
        assertEquals("Today", SessionRecord.formatRelativeDate(1_000_000L, 1_000_000L))
        assertEquals(
            "Pricing strategy for SaaS",
            SessionRecord.deriveTitle("Can you please pricing strategy for SaaS startups?", "Senior Advisor")
        )
        assertEquals(
            "Raise prices next quarter",
            SessionRecord.deriveTitle("Hey Vesper raise prices next quarter please?", "Senior Advisor")
        )
    }

    @Test
    fun sessionRecordSortsSavedFirstAndFormatsDateTime() {
        val unsavedOlder = SessionRecord(
            id = "u_old",
            title = "Older Unsaved",
            timestampMs = 1_000_000L,
            durationSeconds = 30L,
            voiceName = "Marcus",
            personaTitle = "Senior Advisor",
            messages = emptyList(),
            isSaved = false
        )
        val unsavedNewest = SessionRecord(
            id = "u_new",
            title = "Newest Unsaved",
            timestampMs = 5_000_000L,
            durationSeconds = 45L,
            voiceName = "Marcus",
            personaTitle = "Senior Advisor",
            messages = emptyList(),
            isSaved = false
        )
        val savedEarlier = SessionRecord(
            id = "s_early",
            title = "Saved Earlier",
            timestampMs = 2_000_000L,
            durationSeconds = 60L,
            voiceName = "Elena",
            personaTitle = "Senior Advisor",
            messages = emptyList(),
            isSaved = true,
            savedAtMs = 3_000_000L,
            isCustomTitle = true
        )
        val savedMostRecent = SessionRecord(
            id = "s_recent",
            title = "Saved Most Recent",
            timestampMs = 1_500_000L,
            durationSeconds = 90L,
            voiceName = "Elena",
            personaTitle = "Senior Advisor",
            messages = emptyList(),
            isSaved = true,
            savedAtMs = 9_000_000L,
            isCustomTitle = true
        )

        val sorted = SessionRecord.sortSavedFirst(
            listOf(unsavedOlder, savedEarlier, unsavedNewest, savedMostRecent)
        )
        assertEquals(
            listOf("s_recent", "s_early", "u_new", "u_old"),
            sorted.map { it.id }
        )

        val formatted = SessionRecord.formatDateTime(1_000_000L, 1_000_000L)
        assertTrue(formatted.startsWith("Today • "))
        assertTrue(formatted.contains(":"))
    }

    @Test
    fun audioPipelineRmsMeteringDetectsSilenceAndSpeech() {
        val silence = ByteArray(640)
        assertEquals(0f, AudioPipeline.computeNormalizedRms(silence, silence.size), 0.0001f)

        val tone = ByteArray(640)
        for (i in tone.indices step 2) {
            val sample: Short = 12000
            tone[i] = (sample.toInt() and 0xFF).toByte()
            tone[i + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }
        assertTrue(AudioPipeline.computeNormalizedRms(tone, tone.size) > 0.5f)
    }

    @Test
    fun customApiProtocolNormalizesUrlsAndAutoDetectsProviders() {
        // OpenRouter
        assertEquals(
            CustomApiProtocol.OPENAI_COMPATIBLE,
            CustomApiProtocol.resolve(CustomApiProtocol.AUTO_DETECT, "https://openrouter.ai/api/v1")
        )
        assertEquals(
            "https://openrouter.ai/api/v1",
            CustomApiProtocol.openAiV1Root("https://openrouter.ai/api/v1/")
        )
        assertEquals(
            "https://openrouter.ai/api/v1",
            CustomApiProtocol.openAiV1Root("https://openrouter.ai")
        )

        // Groq & DeepSeek
        assertEquals(
            CustomApiProtocol.OPENAI_COMPATIBLE,
            CustomApiProtocol.resolve(CustomApiProtocol.AUTO_DETECT, "https://api.groq.com/openai/v1")
        )
        assertEquals(
            "https://api.groq.com/openai/v1",
            CustomApiProtocol.openAiV1Root("https://api.groq.com/openai/v1/chat/completions")
        )
        assertEquals(
            "https://api.deepseek.com/v1",
            CustomApiProtocol.openAiV1Root("https://api.deepseek.com/")
        )

        // Ollama Local (keyless)
        assertEquals(
            CustomApiProtocol.OLLAMA_LOCAL,
            CustomApiProtocol.resolve(CustomApiProtocol.AUTO_DETECT, "http://localhost:11434")
        )
        assertEquals(
            "http://localhost:11434",
            CustomApiProtocol.ollamaRoot("http://localhost:11434/v1/")
        )
        assertTrue(CustomApiProtocol.isLocalEndpoint("http://localhost:11434"))
        assertTrue(CustomApiProtocol.isLocalEndpoint("http://127.0.0.1:1234/v1"))
        assertFalse(CustomApiProtocol.isLocalEndpoint("https://api.deepseek.com/v1"))

        // Gemini & Anthropic proxies
        assertEquals(
            CustomApiProtocol.GOOGLE_GEMINI,
            CustomApiProtocol.resolve(CustomApiProtocol.AUTO_DETECT, "https://generativelanguage.googleapis.com/v1beta")
        )
        assertEquals(
            CustomApiProtocol.ANTHROPIC_CLAUDE,
            CustomApiProtocol.resolve(CustomApiProtocol.AUTO_DETECT, "https://api.anthropic.com")
        )

        // Realtime WebSocket detection
        assertTrue(CustomApiProtocol.isRealtimeWebSocketUrl("wss://api.openai.com/v1/realtime", "gpt-4o-realtime"))
        assertTrue(CustomApiProtocol.isRealtimeWebSocketUrl("https://api.openai.com/v1", "gpt-4o-realtime-preview"))
        assertFalse(CustomApiProtocol.isRealtimeWebSocketUrl("https://openrouter.ai/api/v1", "openai/gpt-4o"))
    }

    @Test
    fun savedProvidersMultiPinAssignsAndReindexesPrioritiesCleanly() {
        val p1 = SavedProviderProfile(
            id = "p1",
            apiMode = ApiMode.DIRECT,
            displayName = "Gemini",
            directProvider = VoiceProvider.GOOGLE_GEMINI,
            modelId = "gemini-live-1",
            hasApiKey = true,
            createdAtMs = 1L
        )
        val p2 = SavedProviderProfile(
            id = "p2",
            apiMode = ApiMode.CUSTOM,
            displayName = SavedProviderProfile.inferCustomDisplayName("https://api.deepseek.com/v1"),
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-chat",
            hasApiKey = true,
            createdAtMs = 2L
        )
        val p3 = SavedProviderProfile(
            id = "p3",
            apiMode = ApiMode.CUSTOM,
            displayName = SavedProviderProfile.inferCustomDisplayName("https://api.groq.com/openai/v1"),
            baseUrl = "https://api.groq.com/openai/v1",
            modelId = "llama-3.3-70b-versatile",
            hasApiKey = true,
            createdAtMs = 3L
        )
        assertEquals("DeepSeek", p2.displayName)
        assertEquals("Groq", p3.displayName)

        var list = listOf(p1, p2, p3)
        list = SavedProviderProfile.togglePin(list, "p1")
        list = SavedProviderProfile.togglePin(list, "p2")
        list = SavedProviderProfile.togglePin(list, "p3")
        assertEquals(1, list.first { it.id == "p1" }.priorityRank)
        assertEquals(2, list.first { it.id == "p2" }.priorityRank)
        assertEquals(3, list.first { it.id == "p3" }.priorityRank)

        list = SavedProviderProfile.togglePin(list, "p1")
        assertNull(list.first { it.id == "p1" }.priorityRank)
        assertEquals(1, list.first { it.id == "p2" }.priorityRank)
        assertEquals(2, list.first { it.id == "p3" }.priorityRank)
    }

    @Test
    fun providerRouterOrdersChatVoiceAndAppliesTwoMinuteCooldown() {
        var nowMs = 1_000_000L
        val router = ProviderRouter(cooldownDurationMs = 120_000L, clockMs = { nowMs })

        val pinnedCustom1 = SavedProviderProfile(
            id = "custom1",
            apiMode = ApiMode.CUSTOM,
            displayName = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-chat",
            isEnabled = true,
            priorityRank = 1,
            hasApiKey = true,
            createdAtMs = 1L
        )
        val pinnedLive2 = SavedProviderProfile(
            id = "gemini2",
            apiMode = ApiMode.DIRECT,
            displayName = "Gemini",
            directProvider = VoiceProvider.GOOGLE_GEMINI,
            modelId = "gemini-live-1",
            isEnabled = true,
            priorityRank = 2,
            hasApiKey = true,
            createdAtMs = 2L
        )
        val unpinnedGroq = SavedProviderProfile(
            id = "groq3",
            apiMode = ApiMode.CUSTOM,
            displayName = "Groq",
            baseUrl = "https://api.groq.com/openai/v1",
            modelId = "llama-3.3-70b-versatile",
            isEnabled = true,
            priorityRank = null,
            hasApiKey = true,
            createdAtMs = 3L
        )
        val disabled = SavedProviderProfile(
            id = "off",
            apiMode = ApiMode.DIRECT,
            displayName = "OpenAI",
            directProvider = VoiceProvider.OPENAI,
            modelId = "gpt-realtime",
            isEnabled = false,
            priorityRank = 1,
            hasApiKey = true,
            createdAtMs = 4L
        )

        val all = listOf(unpinnedGroq, disabled, pinnedLive2, pinnedCustom1)
        assertEquals(listOf("custom1", "gemini2", "groq3"), router.buildChatCandidates(all).map { it.id })
        assertEquals(listOf("gemini2", "custom1", "groq3"), router.buildVoiceCandidates(all).map { it.id })

        router.markExhausted("custom1", "HTTP 429")
        assertTrue(router.isInCooldown("custom1"))
        assertEquals(listOf("gemini2", "groq3", "custom1"), router.buildChatCandidates(all).map { it.id })
        assertEquals("Switched to Priority 2 • Gemini", ProviderRouter.failoverLabel(pinnedLive2))

        nowMs += 120_001L
        assertFalse(router.isInCooldown("custom1"))
        assertEquals(listOf("custom1", "gemini2", "groq3"), router.buildChatCandidates(all).map { it.id })

        assertTrue(ProviderRouter.isFailoverError(ProviderHttpException(429, "rate limit")))
        assertTrue(ProviderRouter.isFailoverError(ProviderHttpException(402, "insufficient balance")))
        assertTrue(ProviderRouter.isFailoverError(ProviderHttpException(503, "busy")))
        assertTrue(ProviderRouter.isFailoverError(ProviderHttpException(401, "invalid key")))
        assertTrue(ProviderRouter.isFailoverError(SocketTimeoutException("timeout")))
    }

    @Test
    fun phoneControlSafetyGateConnectivityParserAndFuzzyAppMatchingWork() {
        assertTrue(PhoneControlEngine.requiresConfirmation("Tap Send message to Rahul"))
        assertTrue(PhoneControlEngine.requiresConfirmation("Tap Pay Now"))
        assertTrue(PhoneControlEngine.requiresConfirmation("Delete all chats"))
        assertTrue(PhoneControlEngine.requiresConfirmation("Confirm", """{"nodes":[{"text":"Enter UPI PIN"}]}"""))
        assertFalse(PhoneControlEngine.requiresConfirmation("Tap Search box", """{"nodes":[{"text":"YouTube"}]}"""))

        val parsed = PhoneControlEngine.parseOpenAndAct("Open YouTube and search lo-fi music")
        assertEquals("YouTube" to "In YouTube: search lo-fi music", parsed)

        // Connectivity parser checks
        assertEquals(
            ConnectivityCommand(ConnectivityTarget.WIFI, true),
            PhoneControlEngine.parseConnectivityCommand("turn on wi-fi")
        )
        assertEquals(
            ConnectivityCommand(ConnectivityTarget.WIFI, false),
            PhoneControlEngine.parseConnectivityCommand("wifi off")
        )
        assertEquals(
            ConnectivityCommand(ConnectivityTarget.MOBILE_DATA, false),
            PhoneControlEngine.parseConnectivityCommand("disable mobile data")
        )
        assertEquals(
            ConnectivityCommand(ConnectivityTarget.HOTSPOT, true),
            PhoneControlEngine.parseConnectivityCommand("enable portable hotspot")
        )
        assertEquals(
            ConnectivityCommand(ConnectivityTarget.WIFI, null),
            PhoneControlEngine.parseConnectivityCommand("toggle wifi")
        )
        assertNull(PhoneControlEngine.parseConnectivityCommand("what is my wifi password"))

        val apps = listOf(
            PhoneControlTools.AppCandidate("WhatsApp", "com.whatsapp"),
            PhoneControlTools.AppCandidate("YouTube", "com.google.android.youtube"),
            PhoneControlTools.AppCandidate("Spotify", "com.spotify.music")
        )
        assertEquals("com.whatsapp", PhoneControlTools.matchAppCandidate("whats", apps)?.packageName)
        assertEquals("com.google.android.youtube", PhoneControlTools.matchAppCandidate("youtube", apps)?.packageName)
        assertEquals("com.spotify.music", PhoneControlTools.matchAppCandidate("spotify", apps)?.packageName)

        val summary = PermissionManager.summarize(
            listOf(
                PermissionItemState(PermissionId.ACCESSIBILITY, "Accessibility", "desc", PermissionCategory.CORE_SPECIAL, false),
                PermissionItemState(PermissionId.OVERLAY, "Overlay", "desc", PermissionCategory.CORE_SPECIAL, true),
                PermissionItemState(PermissionId.MICROPHONE, "Mic", "desc", PermissionCategory.RUNTIME, true)
            )
        )
        assertEquals(2, summary.grantedCount)
        assertEquals(3, summary.totalCount)
        assertTrue(summary.needsRestrictedSettingsTip)
    }

    @Test
    fun intentGuardBlocksNegationsQuestionsPastTenseAndFragments() {
        assertEquals(IntentClassification.NEGATED, IntentGuard.classify("WhatsApp mat kholna"))
        assertEquals(IntentClassification.NEGATED, IntentGuard.classify("Don't open YouTube"))
        assertEquals(IntentClassification.QUESTION, IntentGuard.classify("kya tum YouTube chala sakte ho?"))
        assertEquals(IntentClassification.QUESTION, IntentGuard.classify("Can you call Mom?"))
        assertEquals(IntentClassification.PAST_TENSE, IntentGuard.classify("maine kal WhatsApp khola tha"))
        assertEquals(IntentClassification.PAST_TENSE, IntentGuard.classify("I already opened Settings"))
        assertEquals(IntentClassification.FRAGMENT, IntentGuard.classify("hello"))

        assertEquals(IntentClassification.EMERGENCY_STOP, IntentGuard.classify("Ruk jao"))
        assertEquals(IntentClassification.EMERGENCY_STOP, IntentGuard.classify("stop"))
        assertTrue(IntentGuard.isEmergencyStop("band karo"))
        assertTrue(IntentGuard.isEmergencyStop("cancel task"))

        assertEquals(IntentClassification.ACTIONABLE, IntentGuard.classify("Play Store open karo"))
        assertEquals(IntentClassification.ACTIONABLE, IntentGuard.classify("WhatsApp par Vinay ko hello bhejo"))
        assertEquals(IntentClassification.ACTIONABLE, IntentGuard.classify("mute"))
        assertTrue(IntentGuard.isSafeToExecuteShortcut("Open YouTube and search music"))
        assertFalse(IntentGuard.isSafeToExecuteShortcut("WhatsApp mat kholna"))
    }

    @Test
    fun orchestratorSingleFlightGateAndDisambiguationTtlAndOrdinalsWork() {
        val gate = PhoneControlOrchestrator.Companion.SingleFlightGate()
        assertEquals(AutomationState.IDLE, gate.state)
        assertTrue(gate.tryEnter(AutomationState.RUNNING))
        assertEquals(AutomationState.RUNNING, gate.state)
        assertFalse("Concurrent task entry must be rejected", gate.tryEnter(AutomationState.RUNNING))
        gate.release()
        assertEquals(AutomationState.IDLE, gate.state)
        assertTrue(gate.tryEnter(AutomationState.AWAITING_CONFIRMATION))
        gate.release()

        val candidates = listOf(
            ContactCandidate("Rahul Sharma", "+919876541111"),
            ContactCandidate("Rahul Verma", "+919876542222"),
            ContactCandidate("Rahul Patel", "+919876543333")
        )
        val createdAt = 1_000_000L
        val pending = PendingTaskState(
            taskType = PendingTaskType.CALL,
            query = "call rahul",
            candidates = candidates,
            createdAtMs = createdAt,
            ttlMs = PendingTaskState.DEFAULT_TTL_MS
        )

        assertEquals(candidates[0], PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "1", createdAt + 5_000L))
        assertEquals(candidates[0], PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "pehla", createdAt + 5_000L))
        assertEquals(candidates[1], PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "second", createdAt + 5_000L))
        assertEquals(candidates[1], PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "dusra", createdAt + 5_000L))
        assertEquals(candidates[2], PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "teesra", createdAt + 5_000L))
        assertEquals(candidates[1], PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "Verma", createdAt + 5_000L))
        assertEquals(candidates[2], PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "3333", createdAt + 5_000L))

        // Expired after 60s TTL
        assertNull(PhoneControlOrchestrator.resolveDisambiguationChoice(pending, "1", createdAt + 60_001L))
    }

    @Test
    fun accessibilityHelpersFilterWindowsThrottleScreenshotsAndNormalizeCoords() {
        assertFalse(VesperAccessibilityService.shouldAcceptWindowPackage("com.vesper.assistant", "com.vesper.assistant"))
        assertFalse(VesperAccessibilityService.shouldAcceptWindowPackage("", "com.vesper.assistant"))
        assertFalse(VesperAccessibilityService.shouldAcceptWindowPackage("   ", "com.vesper.assistant"))
        assertTrue(VesperAccessibilityService.shouldAcceptWindowPackage("com.whatsapp", "com.vesper.assistant"))

        assertTrue(VesperAccessibilityService.shouldThrottleScreenshot(nowMs = 2_000L, lastCaptureMs = 1_000L))
        assertFalse(VesperAccessibilityService.shouldThrottleScreenshot(nowMs = 2_150L, lastCaptureMs = 1_000L))

        val (px, py) = VesperAccessibilityService.normToPx(500, 250, 1080, 2400)
        assertEquals(540, px)
        assertEquals(600, py)
        val (nx, ny) = VesperAccessibilityService.pxToNorm(540, 600, 1080, 2400)
        assertEquals(500, nx)
        assertEquals(250, ny)
    }

    @Test
    fun phoneControlToolsSupportsHinglishAliasesAndPhoneticContactRanking() {
        val apps = listOf(
            PhoneControlTools.AppCandidate("WhatsApp", "com.whatsapp"),
            PhoneControlTools.AppCandidate("YouTube", "com.google.android.youtube"),
            PhoneControlTools.AppCandidate("Google Play Store", "com.android.vending"),
            PhoneControlTools.AppCandidate("Settings", "com.android.settings")
        )
        assertEquals("com.whatsapp", PhoneControlTools.matchAppCandidate("watsap", apps)?.packageName)
        assertEquals("com.android.vending", PhoneControlTools.matchAppCandidate("play store", apps)?.packageName)
        assertEquals("com.android.settings", PhoneControlTools.matchAppCandidate("setting", apps)?.packageName)

        assertEquals(
            PhoneControlTools.normalizePhonetic("Vikas"),
            PhoneControlTools.normalizePhonetic("Wikas")
        )
        assertEquals(
            PhoneControlTools.normalizePhonetic("Phool"),
            PhoneControlTools.normalizePhonetic("Ful")
        )
        val contacts = listOf(
            ContactCandidate("Amit Kumar", "9000000001"),
            ContactCandidate("Priya Sharma", "9000000002"),
            ContactCandidate("Priyanka Verma", "9000000003")
        )
        val ranked = PhoneControlTools.rankContacts("priya", contacts)
        assertNotNull(ranked.firstOrNull())
        assertEquals("Priya Sharma", ranked.first().displayName)
    }

    @Test
    fun personaManagerEnforcesLiveDeviceControlAuthority() {
        val prompt = PersonaManager.buildSystemInstruction(
            persona = PersonaManager.findById("business_coach"),
            voice = VoiceRegistry.findById("marcus"),
            isVoiceMode = true,
            nowMs = 1_766_796_823_000L,
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        )
        assertTrue(prompt.contains("DEVICE & APP CONTROL AUTHORITY"))
        assertTrue(prompt.contains("open_app"))
        assertTrue(prompt.contains("automate_app_task"))
        assertTrue(prompt.lowercase().contains("never say you are just an ai"))
    }

    @Test
    fun proguardRulesKeepReleaseCriticalClasses() {
        val candidates = listOf(
            File("proguard-rules.pro"),
            File("app/proguard-rules.pro")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("Expected proguard-rules.pro to exist", file)
        val content = file!!.readText()
        listOf(
            "VesperAccessibilityService",
            "VesperControlOverlayService",
            "VesperVoiceForegroundService",
            "SavedProviderProfile",
            "SessionRecord",
            "PlannedStepAction",
            "ToolCallRequest",
            "PendingTaskState",
            "MemoryRepository",
            "PersonaRepository",
            "PrivacyShieldRepository",
            "BackupManager",
            "LicenseManager",
            "AppUpdateChecker",
            "VesperAssistActivity",
            "VesperQuickSettingsTile"
        ).forEach { token ->
            assertTrue("Missing keep rule referencing $token", content.contains(token))
        }
    }

    @Test
    fun executionModeDefaultsToFastAndParsesCorrectly() {
        assertEquals(
            com.vesper.assistant.core.config.ExecutionMode.FAST,
            AppConfig().executionMode
        )
        assertEquals(
            com.vesper.assistant.core.config.ExecutionMode.BG,
            com.vesper.assistant.core.config.ExecutionMode.fromId("bg")
        )
        assertEquals(
            com.vesper.assistant.core.config.ExecutionMode.FAST,
            com.vesper.assistant.core.config.ExecutionMode.fromId("unknown")
        )
    }

    @Test
    fun phoneControlToolsNormalizesE164AndBuildsWhatsAppDeepLink() {
        assertEquals("919876543210", PhoneControlTools.normalizeToE164Digits("+91 98765-43210", "IN"))
        assertEquals("919876543210", PhoneControlTools.normalizeToE164Digits("9876543210", "IN"))
        assertEquals("14155552671", PhoneControlTools.normalizeToE164Digits("(415) 555-2671", "US"))
        val link = PhoneControlTools.buildWhatsAppDeepLink("9876543210", "Hello there", "IN")
        assertNotNull(link)
        assertTrue(link!!.startsWith("https://api.whatsapp.com/send?phone=919876543210"))
        assertTrue(link.contains("Hello"))
    }

    @Test
    fun voicePreviewPlayerResolvesCustomSpeechEndpointCorrectly() {
        val overrideProfile = SavedProviderProfile(
            id = "c1",
            apiMode = ApiMode.CUSTOM,
            displayName = "CustomTTS",
            baseUrl = "https://api.example.com/v1",
            voiceEndpointOverride = "https://tts.example.com/speak",
            modelId = "gpt-4o-mini",
            hasApiKey = true
        )
        assertEquals(
            "https://tts.example.com/speak/audio/speech",
            com.vesper.assistant.core.voices.VoicePreviewPlayer.resolveCustomSpeechEndpoint(overrideProfile)
        )
        val exactOverride = overrideProfile.copy(voiceEndpointOverride = "https://tts.example.com/v1/audio/speech")
        assertEquals(
            "https://tts.example.com/v1/audio/speech",
            com.vesper.assistant.core.voices.VoicePreviewPlayer.resolveCustomSpeechEndpoint(exactOverride)
        )
        val openAiCompat = overrideProfile.copy(voiceEndpointOverride = "")
        assertEquals(
            "https://api.example.com/v1/audio/speech",
            com.vesper.assistant.core.voices.VoicePreviewPlayer.resolveCustomSpeechEndpoint(openAiCompat)
        )
    }

    @Test
    fun privacyShieldUsageTrackerAndNetworkMonitorPureHelpersWork() {
        val defaults = com.vesper.assistant.core.privacy.PrivacyShieldRepository.DEFAULT_SENSITIVE_PACKAGES
        assertTrue(defaults.contains("com.phonepe.app"))
        assertTrue(defaults.contains("net.one97.paytm"))
        assertTrue(com.vesper.assistant.core.privacy.PrivacyShieldRepository.matchesSensitivePattern("com.mybank.netbanking"))
        assertFalse(com.vesper.assistant.core.privacy.PrivacyShieldRepository.matchesSensitivePattern("com.google.android.youtube"))

        assertTrue(com.vesper.assistant.core.config.UsageTracker.isWithinVisionCap(10, 40))
        assertFalse(com.vesper.assistant.core.config.UsageTracker.isWithinVisionCap(40, 40))
        assertTrue(com.vesper.assistant.core.config.UsageTracker.isWithinVisionCap(999, 0))

        assertTrue(com.vesper.assistant.core.voice_engine.NetworkMonitor.shouldTriggerReconnect("Wi-Fi", "Mobile Data", false))
        assertTrue(com.vesper.assistant.core.voice_engine.NetworkMonitor.shouldTriggerReconnect("Wi-Fi", "Wi-Fi", true))
        assertFalse(com.vesper.assistant.core.voice_engine.NetworkMonitor.shouldTriggerReconnect("Wi-Fi", "Wi-Fi", false))
        assertFalse(com.vesper.assistant.core.voice_engine.NetworkMonitor.shouldTriggerReconnect(null, "Wi-Fi", false))
    }

    @Test
    fun memoryRepositoryDeduplicatesCapsAndExtractsPersonalFacts() {
        val capped = com.vesper.assistant.core.memory.MemoryRepository.capForPrompt(
            (1..20).map { "Fact number $it" } + listOf("Fact number 1", "fact number 1")
        )
        assertEquals(12, capped.size)
        assertEquals("User's name is Aarav", com.vesper.assistant.core.memory.MemoryRepository.extractCandidateFact("My name is Aarav"))
        assertEquals("Lives in Mumbai", com.vesper.assistant.core.memory.MemoryRepository.extractCandidateFact("I live in Mumbai"))
        assertNull(com.vesper.assistant.core.memory.MemoryRepository.extractCandidateFact("Where do I live?"))
    }

    @Test
    fun licenseManagerValidatesSignedKeysAndRejectsTampering() {
        val validKey = com.vesper.assistant.core.license.LicenseManager.DEV_TEST_KEY
        assertTrue(com.vesper.assistant.core.license.LicenseManager.verifySignedKey(validKey))
        val tampered = validKey.dropLast(1) + if (validKey.last() == 'A') 'B' else 'A'
        assertFalse(com.vesper.assistant.core.license.LicenseManager.verifySignedKey(tampered))
        assertFalse(com.vesper.assistant.core.license.LicenseManager.verifySignedKey("NOT-A-VALID-KEY"))
        assertTrue(com.vesper.assistant.core.license.LicenseManager.maskKey(validKey).contains("****"))
    }

    @Test
    fun speechNormalizerHandlesDevanagariAliasesVerbsAndContacts() {
        val norm = com.vesper.assistant.core.phone_control.SpeechNormalizer
        assertEquals("youtube", norm.normalizeAppAlias("you tube"))
        assertEquals("youtube", norm.normalizeAppAlias("यूट्यूब"))
        assertEquals("youtube", norm.normalizeAppAlias("yt"))
        assertEquals("whatsapp", norm.normalizeAppAlias("व्हाट्सएप"))
        assertEquals("play store", norm.normalizeAppAlias("प्ले स्टोर"))
        assertEquals("instagram", norm.normalizeAppAlias("इंस्टा"))
        assertEquals("settings", norm.normalizeAppAlias("सेटिंग्स"))
        assertEquals("swiggy", norm.normalizeAppAlias("स्विगी"))
        assertEquals("gallery", norm.normalizeAppAlias("गैलरी"))

        assertEquals("vinay", norm.transliterateDevanagari("विनय"))
        assertEquals("papa", norm.transliterateDevanagari("पापा"))
        assertEquals("rahul", norm.transliterateDevanagari("राहुल"))

        val intent = norm.normalizeForIntent("यूट्यूब खोलो")
        assertTrue(intent.contains("youtube"))
        assertTrue(intent.contains("open"))

        val multi = norm.normalizeForIntent("व्हाट्सएप खोलकर विनय को hello भेजो")
        assertTrue(multi.contains("whatsapp"))
        assertTrue(multi.contains("open karke"))
        assertTrue(multi.contains("vinay"))
        assertTrue(multi.contains("message"))
    }

    @Test
    fun intentGuardRouteSplitsSingleMultiScreenAndNonAction() {
        val route = com.vesper.assistant.core.phone_control.IntentRoute::class
        assertNotNull(route)
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.NON_ACTION,
            IntentGuard.route("WhatsApp mat kholna")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.NON_ACTION,
            IntentGuard.route("kya tum YouTube chala sakte ho?")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.NON_ACTION,
            IntentGuard.route("maine kal Play Store khola tha")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.NON_ACTION,
            IntentGuard.route("band mat karo")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.EMERGENCY_STOP,
            IntentGuard.route("Ruk jao")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.SINGLE_STEP_LOCAL,
            IntentGuard.route("YouTube open karo")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.SINGLE_STEP_LOCAL,
            IntentGuard.route("Torch on karo")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.SINGLE_STEP_LOCAL,
            IntentGuard.route("Volume 50% karo")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.SINGLE_STEP_LOCAL,
            IntentGuard.route("Wapas aao")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.MULTI_STEP_APP_TASK,
            IntentGuard.route("YouTube open karo aur lo-fi song bajao")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.MULTI_STEP_APP_TASK,
            IntentGuard.route("WhatsApp open karke Vinay ko hello bhejo")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.SCREEN_QUERY,
            IntentGuard.route("What is on my screen?")
        )
        assertFalse(IntentGuard.mightRequireTools("Explain quantum computing in simple terms."))
        assertTrue(IntentGuard.mightRequireTools("YouTube open karo aur lo-fi song bajao"))
    }

    @Test
    fun commandDeduplicatorBlocksExactDuplicatesAndUpgradesOpenAppToMultiStep() {
        var nowMs = 1_000L
        val dedupe = com.vesper.assistant.core.phone_control.CommandDeduplicator(
            windowMs = 6_000L,
            clockMs = { nowMs }
        )

        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.ALLOW,
            dedupe.evaluateAndAcquire("open_app", "YouTube")
        )
        nowMs = 2_000L
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.SKIP_DUPLICATE,
            dedupe.evaluateAndAcquire("open_app", "yt")
        )
        // CRITICAL upgrade rule: open_app("youtube") followed by automate_app_task("youtube", "play lo-fi song") MUST upgrade, never block
        nowMs = 3_000L
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.UPGRADE_TO_MULTI_STEP,
            dedupe.evaluateAndAcquire("automate_app_task", "youtube", "play lo-fi song")
        )
        // Duplicate of upgraded task within 6s skips
        nowMs = 4_000L
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.SKIP_DUPLICATE,
            dedupe.evaluateAndAcquire("automate_app_task", "youtube", "play lo-fi song")
        )
        // After 6s window expires, fresh execution is allowed again
        nowMs = 10_000L
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.ALLOW,
            dedupe.evaluateAndAcquire("open_app", "youtube")
        )
        assertTrue(
            com.vesper.assistant.core.phone_control.CommandDeduplicator.isTargetAlreadyForeground(
                "com.google.android.youtube",
                "com.google.android.youtube"
            )
        )
    }

    @Test
    fun providerRouterSelectsFastPlannerAndHybridVoiceAudioProvider() {
        val router = ProviderRouter()
        val reasoning = SavedProviderProfile(
            id = "slow_r1",
            apiMode = ApiMode.CUSTOM,
            displayName = "DeepSeek R1",
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-r1",
            hasApiKey = true,
            priorityRank = 1
        )
        val fastLite = SavedProviderProfile(
            id = "fast_gemini",
            apiMode = ApiMode.DIRECT,
            displayName = "Gemini",
            directProvider = VoiceProvider.GOOGLE_GEMINI,
            modelId = "gemini-2.5-flash-lite",
            hasApiKey = true
        )
        val voiceOnly = SavedProviderProfile(
            id = "live_audio",
            apiMode = ApiMode.DIRECT,
            displayName = "Gemini Live",
            directProvider = VoiceProvider.GOOGLE_GEMINI,
            modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
            hasApiKey = true
        )
        val textOnlyCustom = SavedProviderProfile(
            id = "openrouter_text",
            apiMode = ApiMode.CUSTOM,
            displayName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            modelId = "meta-llama/llama-3.3-70b-instruct",
            hasApiKey = true,
            priorityRank = 1
        )

        val pickedPlanner = router.selectFastPlannerProvider(listOf(reasoning, fastLite, voiceOnly))
        assertEquals("fast_gemini", pickedPlanner?.id)

        val pickedAudio = router.selectVoiceAudioProvider(listOf(textOnlyCustom, reasoning, fastLite))
        assertEquals("fast_gemini", pickedAudio?.id)

        assertNull(router.selectVoiceAudioProvider(listOf(textOnlyCustom, reasoning)))
    }

    @Test
    fun truthfulnessContractAndEchoGuardWork() {
        val prompt = com.vesper.assistant.core.personas.PersonaManager.buildSystemInstruction(
            persona = com.vesper.assistant.core.personas.PersonaManager.defaultPersona,
            voice = com.vesper.assistant.core.voices.VoiceRegistry.voices.first(),
            isVoiceMode = true
        )
        assertTrue(prompt.contains("TRUTHFULNESS CONTRACT"))
        assertTrue(prompt.contains("\"verified\": true"))

        // Live mic must NEVER drop PCM frames due to external media playback.
        assertFalse(com.vesper.assistant.core.voice_engine.AudioPipeline.shouldGateForExternalMedia(true, 0.04f))
        assertFalse(com.vesper.assistant.core.voice_engine.AudioPipeline.shouldGateForExternalMedia(true, 0.25f))
        assertFalse(com.vesper.assistant.core.voice_engine.AudioPipeline.shouldGateForExternalMedia(false, 0.04f))
        assertTrue(com.vesper.assistant.core.voice_engine.AudioPipeline.shouldStreamMicChunk(isMuted = false, isCallPaused = false))
        assertFalse(com.vesper.assistant.core.voice_engine.AudioPipeline.shouldStreamMicChunk(isMuted = true, isCallPaused = false))
        assertFalse(com.vesper.assistant.core.voice_engine.AudioPipeline.shouldStreamMicChunk(isMuted = false, isCallPaused = true))

        // Only OfflineCommandRouter pauses local auto-triggers during external media when VESPER is not speaking.
        assertTrue(com.vesper.assistant.core.phone_control.OfflineCommandRouter.shouldPauseForExternalMedia(externalMediaPlaying = true, isAssistantSpeaking = false))
        assertFalse(com.vesper.assistant.core.phone_control.OfflineCommandRouter.shouldPauseForExternalMedia(externalMediaPlaying = true, isAssistantSpeaking = true))
        assertFalse(com.vesper.assistant.core.phone_control.OfflineCommandRouter.shouldPauseForExternalMedia(externalMediaPlaying = false, isAssistantSpeaking = false))

        assertTrue(
            com.vesper.assistant.core.voice_engine.VesperVoiceForegroundService.isExternalMediaUsage(
                android.media.AudioAttributes.USAGE_MEDIA
            )
        )
        assertFalse(
            com.vesper.assistant.core.voice_engine.VesperVoiceForegroundService.isExternalMediaUsage(
                android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION
            )
        )

        val v1AlphaUrl = com.vesper.assistant.core.voice_engine.GeminiLiveEngine.buildGeminiLiveWsUrl(
            apiKey = "test-key",
            customBaseUrl = "",
            apiMode = ApiMode.DIRECT,
            apiVersion = "v1alpha"
        )
        assertTrue(v1AlphaUrl.contains("v1alpha.GenerativeService.BidiGenerateContent"))
        val v1BetaUrl = com.vesper.assistant.core.voice_engine.GeminiLiveEngine.buildGeminiLiveWsUrl(
            apiKey = "test-key",
            customBaseUrl = "",
            apiMode = ApiMode.DIRECT,
            apiVersion = "v1beta"
        )
        assertTrue(v1BetaUrl.contains("v1beta.GenerativeService.BidiGenerateContent"))
    }

    @Test
    fun commercialHardeningHelpersWork() {
        // BrandConfig
        assertEquals("com.vesper.assistant", com.vesper.assistant.core.config.BrandConfig.PACKAGE_NAME)
        assertTrue(com.vesper.assistant.core.config.BrandConfig.isHttpsEndpointConfigured("https://api.vesper.app/verify"))
        assertFalse(com.vesper.assistant.core.config.BrandConfig.isHttpsEndpointConfigured("http://insecure.example.com"))
        assertFalse(com.vesper.assistant.core.config.BrandConfig.isHttpsEndpointConfigured(""))

        // CrashLogStore secret redaction
        val raw = "Failed calling https://api.example.com?api_key=abc123SECRET&token=xyz999 with Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abcdef and sk-1234567890abcdef AIzaSyD1234567890abcdefg gsk_1234567890abcdef"
        val sanitized = com.vesper.assistant.core.config.CrashLogStore.sanitizeSensitiveText(raw)
        assertFalse(sanitized.contains("abc123SECRET"))
        assertFalse(sanitized.contains("xyz999"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(sanitized.contains("sk-1234567890abcdef"))
        assertFalse(sanitized.contains("AIzaSyD1234567890abcdefg"))
        assertFalse(sanitized.contains("gsk_1234567890abcdef"))
        assertTrue(sanitized.contains("[REDACTED]"))
        assertTrue(sanitized.contains("[REDACTED_KEY]"))

        // DualSimHelper
        val sims = listOf(
            com.vesper.assistant.core.phone_control.SimSlotInfo(subscriptionId = 10, slotIndex = 0, displayName = "Personal", carrierName = "Jio"),
            com.vesper.assistant.core.phone_control.SimSlotInfo(subscriptionId = 20, slotIndex = 1, displayName = "Work", carrierName = "Airtel")
        )
        assertEquals(1, com.vesper.assistant.core.phone_control.DualSimHelper.parsePreferredSimSlot("Call Mom using sim 1"))
        assertEquals(2, com.vesper.assistant.core.phone_control.DualSimHelper.parsePreferredSimSlot("Text Rahul from sim2"))
        assertNull(com.vesper.assistant.core.phone_control.DualSimHelper.parsePreferredSimSlot("Call Mom now"))
        assertEquals(20, com.vesper.assistant.core.phone_control.DualSimHelper.resolveSim(sims, preferredSlot = 2)?.subscriptionId)
        assertEquals(10, com.vesper.assistant.core.phone_control.DualSimHelper.resolveSim(sims, carrierHint = "jio")?.subscriptionId)
        assertNull(com.vesper.assistant.core.phone_control.DualSimHelper.resolveSim(sims, preferredSlot = 3))

        // WindowNodeExtractor
        assertFalse(com.vesper.assistant.core.phone_control.WindowNodeExtractor.shouldAcceptWindowPackage("com.vesper.assistant", "com.vesper.assistant"))
        assertFalse(com.vesper.assistant.core.phone_control.WindowNodeExtractor.shouldAcceptWindowPackage("  ", "com.vesper.assistant"))
        assertTrue(com.vesper.assistant.core.phone_control.WindowNodeExtractor.shouldAcceptWindowPackage("com.google.android.youtube", "com.vesper.assistant"))
        assertEquals(540 to 600, com.vesper.assistant.core.phone_control.WindowNodeExtractor.normToPx(500, 250, 1080, 2400))
        assertEquals(500 to 250, com.vesper.assistant.core.phone_control.WindowNodeExtractor.pxToNorm(540, 600, 1080, 2400))
        assertFalse(com.vesper.assistant.core.phone_control.WindowNodeExtractor.isMeaningfulNode(false, false, false, false, "", ""))
        assertTrue(com.vesper.assistant.core.phone_control.WindowNodeExtractor.isMeaningfulNode(true, false, false, false, "", ""))
        assertEquals(
            "[2] Button | Search (Search videos) | search_btn | click | (820,90)",
            com.vesper.assistant.core.phone_control.WindowNodeExtractor.formatCompactNodeLine(
                index = 2,
                role = "Button",
                text = "Search",
                desc = "Search videos",
                shortId = "search_btn",
                flags = "click",
                normX = 820,
                normY = 90
            )
        )
    }

    @Test
    fun v22CoreReliabilityGuardsWork() {
        // 1. Fast planner timeouts & live model selector
        assertEquals(6L, ProviderRouter.FAST_PLANNER_CONNECT_TIMEOUT_SEC)
        assertEquals(15L, ProviderRouter.FAST_PLANNER_READ_TIMEOUT_SEC)
        val discoveredLive = listOf(
            com.vesper.assistant.core.config.VerifiedLiveModel(
                modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
                apiVersion = "v1beta"
            ),
            com.vesper.assistant.core.config.VerifiedLiveModel(
                modelId = "gemini-2.0-flash-live-001",
                apiVersion = "v1beta"
            )
        )
        val chosen = ProviderRouter.selectLiveVoiceModel(
            requestedModel = "gemini-2.0-flash-live-001",
            discoveredLiveModels = discoveredLive
        )
        assertEquals("gemini-2.0-flash-live-001", chosen.modelId)

        // 2. Android 15+ FGS microphone eligibility guard
        assertTrue(
            com.vesper.assistant.core.voice_engine.VesperVoiceForegroundService.canStartMicrophoneFgs(
                hasRecordAudio = true,
                isAppInForeground = true,
                hasOverlayPermission = false,
                isServiceAlreadyRunning = false
            )
        )
        assertFalse(
            com.vesper.assistant.core.voice_engine.VesperVoiceForegroundService.canStartMicrophoneFgs(
                hasRecordAudio = true,
                isAppInForeground = false,
                hasOverlayPermission = false,
                isServiceAlreadyRunning = false
            )
        )
        assertTrue(
            com.vesper.assistant.core.voice_engine.VesperVoiceForegroundService.canStartMicrophoneFgs(
                hasRecordAudio = true,
                isAppInForeground = false,
                hasOverlayPermission = true,
                isServiceAlreadyRunning = false
            )
        )

        // 3. DuplicateTurnGuard suppresses repeated consecutive turns & identical audio within window
        var fakeNow = 1_000L
        val dupGuard = com.vesper.assistant.core.voice_engine.GeminiLiveEngine.DuplicateTurnGuard(clockMs = { fakeNow })
        assertFalse(dupGuard.shouldSuppressTextDelta("Hello Rahul, opening now."))
        dupGuard.finishTurn()
        fakeNow = 1_400L
        assertTrue(dupGuard.shouldSuppressTextDelta("hello rahul, opening now."))
        assertFalse(dupGuard.shouldSuppressTextDelta("Playing your song now."))

        val pcmB64 = "A".repeat(600)
        fakeNow = 2_000L
        assertFalse(dupGuard.shouldSuppressAudioChunk(pcmB64))
        fakeNow = 2_200L
        assertTrue(dupGuard.shouldSuppressAudioChunk(pcmB64))
        fakeNow = 5_000L
        assertFalse(dupGuard.shouldSuppressAudioChunk(pcmB64))

        // 4. CommandDeduplicator 8s window & VesperControlOverlayService 30s timeout
        assertEquals(8_000L, com.vesper.assistant.core.phone_control.CommandDeduplicator.DEFAULT_WINDOW_MS)
        assertEquals(30_000L, com.vesper.assistant.core.phone_control.VesperControlOverlayService.CONFIRMATION_TIMEOUT_MS)

        // 5. WindowNodeExtractor depth/node limits & PiP filtering
        assertEquals(25, com.vesper.assistant.core.phone_control.WindowNodeExtractor.MAX_TREE_DEPTH)
        assertEquals(800, com.vesper.assistant.core.phone_control.WindowNodeExtractor.MAX_VISITED_NODES)
        assertTrue(
            com.vesper.assistant.core.phone_control.WindowNodeExtractor.isWindowTooSmallPiP(
                windowWidthPx = 300,
                screenWidthPx = 1080,
                pkg = "com.google.android.youtube"
            )
        )
        assertFalse(
            com.vesper.assistant.core.phone_control.WindowNodeExtractor.isWindowTooSmallPiP(
                windowWidthPx = 300,
                screenWidthPx = 1080,
                pkg = "com.android.permissioncontroller"
            )
        )
    }

    @Test
    fun v23SpeechTimeAndMultilingualRoutingWork() {
        val norm = com.vesper.assistant.core.phone_control.SpeechNormalizer
        // Colon preservation
        assertTrue(norm.normalizeForIntent("Set alarm for 7:30").contains("7:30"))
        assertTrue(norm.normalizeForIntent("Alarm at 07:30 PM").contains("07:30 pm"))
        assertTrue(norm.normalizeForIntent("Wake me at 18:45").contains("18:45"))

        // Time expression parsing (English + Hindi/Hinglish)
        assertEquals(7 to 30, norm.parseTimeExpression("alarm 7:30"))
        assertEquals(19 to 30, norm.parseTimeExpression("07:30 PM"))
        assertEquals(18 to 45, norm.parseTimeExpression("18:45"))
        assertEquals(7 to 30, norm.parseTimeExpression("saade saat baje"))
        assertEquals(7 to 45, norm.parseTimeExpression("paune aath baje"))
        assertEquals(6 to 15, norm.parseTimeExpression("sawa che baje"))
        assertEquals(7 to 30, norm.parseTimeExpression("7 bajkar 30 minute"))
        assertEquals(1 to 30, norm.parseTimeExpression("dedh baje"))
        assertEquals(2 to 30, norm.parseTimeExpression("dhai baje"))

        // Devanagari torch & music normalization
        assertEquals("torch off karo", norm.normalizeForIntent("टॉर्च बंद करो"))
        assertEquals("music pause", norm.normalizeForIntent("गाना बंद करो"))
        assertEquals("torch on karo", norm.normalizeForIntent("बत्ती जलाओ"))
    }

    @Test
    fun v23PhotoVsGalleryVsVisualQuestionAndMusicCoexistenceWork() {
        val guard = com.vesper.assistant.core.phone_control.IntentGuard
        val router = com.vesper.assistant.core.phone_control.OfflineCommandRouter
        val norm = com.vesper.assistant.core.phone_control.SpeechNormalizer

        // Pure visual Q&A stays conversational, NOT photo action
        assertTrue(guard.isPureVisualQuestion("Is photo me kya likha hai?"))
        assertFalse(guard.isPhotoActionIntent("Is photo me kya likha hai?"))
        assertEquals(
            com.vesper.assistant.core.phone_control.IntentRoute.NON_ACTION,
            guard.route("Is photo me kya likha hai?")
        )
        assertNull(router.parsePhotoCommand(norm.normalizeForIntent("Is photo me kya likha hai?")))

        // Actionable photo / camera / gallery commands route distinctly
        assertTrue(router.parsePhotoCommand(norm.normalizeForIntent("take a selfie")) is com.vesper.assistant.core.phone_control.ParsedPhotoCommand.Capture)
        assertEquals(
            "front",
            (router.parsePhotoCommand(norm.normalizeForIntent("selfie lo")) as com.vesper.assistant.core.phone_control.ParsedPhotoCommand.Capture).lens
        )
        assertTrue(router.parsePhotoCommand(norm.normalizeForIntent("switch to front camera")) is com.vesper.assistant.core.phone_control.ParsedPhotoCommand.SwitchLens)
        assertTrue(router.parsePhotoCommand(norm.normalizeForIntent("gallery me aaj ki photo dikhao")) is com.vesper.assistant.core.phone_control.ParsedPhotoCommand.SearchGallery)
        assertTrue(router.parsePhotoCommand(norm.normalizeForIntent("share latest photo on whatsapp")) is com.vesper.assistant.core.phone_control.ParsedPhotoCommand.SharePhoto)
        assertTrue(router.parsePhotoCommand(norm.normalizeForIntent("edit latest photo")) is com.vesper.assistant.core.phone_control.ParsedPhotoCommand.EditPhoto)

        // Photo never hijacks parseOpenAppQuery
        assertNull(router.parseOpenAppQuery(norm.normalizeForIntent("open photo")))

        // Music coexistence: explicit media/device controls parse even when music plays
        assertEquals(com.vesper.assistant.core.phone_control.MediaAction.PAUSE, router.parseMediaAction(norm.normalizeForIntent("pause")))
        assertEquals(com.vesper.assistant.core.phone_control.MediaAction.PAUSE, router.parseMediaAction(norm.normalizeForIntent("stop music")))
        assertEquals(com.vesper.assistant.core.phone_control.MediaAction.PAUSE, router.parseMediaAction(norm.normalizeForIntent("गाना बंद करो")))
        assertEquals(com.vesper.assistant.core.phone_control.MediaAction.NEXT, router.parseMediaAction(norm.normalizeForIntent("next song")))
        assertEquals("media" to 50, router.parseVolumeCommand(norm.normalizeForIntent("volume 50%")))
        assertEquals(true, router.parseFlashlight(norm.normalizeForIntent("torch on")))

        // Out-of-range brightness / volume rejected
        assertNull(router.parseBrightnessPercent(norm.normalizeForIntent("brightness 150%")))
        assertNull(router.parseBrightnessPercent(norm.normalizeForIntent("brightness -20%")))
        assertNull(router.parseVolumeCommand(norm.normalizeForIntent("volume 150%")))
        assertNull(router.parseVolumeCommand(norm.normalizeForIntent("volume -20%")))
    }

    @Test
    fun v23MultiStepDedupeAppMatchOutcomeAndGuardsWork() {
        val guard = com.vesper.assistant.core.phone_control.IntentGuard

        // 1. Multi-step Hinglish/English connector splitting
        val split1 = guard.extractMultiStepParts("YouTube open karo aur lo-fi song bajao")
        assertEquals("youtube", split1?.targetApp)
        assertTrue(split1?.goal?.contains("lo-fi") == true)

        val split2 = guard.extractMultiStepParts("WhatsApp open karke Rahul ko hello bhejo")
        assertEquals("whatsapp", split2?.targetApp)
        assertTrue(split2?.goal?.contains("rahul") == true)

        val split3 = guard.extractMultiStepParts("open chrome then search weather")
        assertEquals("chrome", split3?.targetApp)
        assertTrue(split3?.goal?.contains("weather") == true)

        // 2. CommandDeduplicator lock release on FAILED/CANCELLED vs keep on IN_FLIGHT/SUCCEEDED
        var fakeTime = 10_000L
        val dedupe = com.vesper.assistant.core.phone_control.CommandDeduplicator(clockMs = { fakeTime })
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.ALLOW,
            dedupe.evaluateAndAcquire("open_app", "YouTube")
        )
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.SKIP_DUPLICATE,
            dedupe.evaluateAndAcquire("open_app", "YouTube")
        )
        // Upgrade rule: open_app -> automate_app_task still upgrades!
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.UPGRADE_TO_MULTI_STEP,
            dedupe.evaluateAndAcquire("automate_app_task", "YouTube", "play music")
        )
        // Failure immediately releases lock so retry runs without waiting 8s
        dedupe.markOutcome("automate_app_task", "YouTube", "play music", com.vesper.assistant.core.phone_control.LockStatus.FAILED)
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.ALLOW,
            dedupe.evaluateAndAcquire("automate_app_task", "YouTube", "play music")
        )
        // Cancellation also releases immediately
        dedupe.markOutcome("automate_app_task", "YouTube", "play music", com.vesper.assistant.core.phone_control.LockStatus.CANCELLED)
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.ALLOW,
            dedupe.evaluateAndAcquire("automate_app_task", "YouTube", "play music")
        )
        // SUCCEEDED keeps lock active inside window
        dedupe.markOutcome("automate_app_task", "YouTube", "play music", com.vesper.assistant.core.phone_control.LockStatus.SUCCEEDED)
        fakeTime = 12_000L
        assertEquals(
            com.vesper.assistant.core.phone_control.DedupeDecision.SKIP_DUPLICATE,
            dedupe.evaluateAndAcquire("automate_app_task", "YouTube", "play music")
        )

        // 3. PhoneControlTools.matchAppCandidates strict scoring & disambiguation
        val apps = listOf(
            com.vesper.assistant.core.phone_control.PhoneControlTools.AppCandidate("WhatsApp", "com.whatsapp"),
            com.vesper.assistant.core.phone_control.PhoneControlTools.AppCandidate("WhatsApp Business", "com.whatsapp.w4b"),
            com.vesper.assistant.core.phone_control.PhoneControlTools.AppCandidate("Photos", "com.google.android.apps.photos"),
            com.vesper.assistant.core.phone_control.PhoneControlTools.AppCandidate("Gallery", "com.miui.gallery"),
            com.vesper.assistant.core.phone_control.PhoneControlTools.AppCandidate("YouTube", "com.google.android.youtube")
        )
        val exactWa = com.vesper.assistant.core.phone_control.PhoneControlTools.matchAppCandidates("WhatsApp", apps)
        assertTrue(exactWa is com.vesper.assistant.core.phone_control.AppLookupResult.Unique)
        assertEquals("com.whatsapp", (exactWa as com.vesper.assistant.core.phone_control.AppLookupResult.Unique).candidate.packageName)

        val ambigWa = com.vesper.assistant.core.phone_control.PhoneControlTools.matchAppCandidates("whats", apps)
        assertTrue(ambigWa is com.vesper.assistant.core.phone_control.AppLookupResult.Ambiguous)

        val fuzzyYt = com.vesper.assistant.core.phone_control.PhoneControlTools.matchAppCandidates("youtbe", apps)
        assertTrue(fuzzyYt is com.vesper.assistant.core.phone_control.AppLookupResult.Unique)
        assertEquals("com.google.android.youtube", (fuzzyYt as com.vesper.assistant.core.phone_control.AppLookupResult.Unique).candidate.packageName)

        val weakMiss = com.vesper.assistant.core.phone_control.PhoneControlTools.matchAppCandidates("xyzzqwert", apps)
        assertTrue(weakMiss is com.vesper.assistant.core.phone_control.AppLookupResult.NotFound)

        // 4. validatePercentRange strict bounds
        assertTrue(com.vesper.assistant.core.phone_control.PhoneControlTools.validatePercentRange(0))
        assertTrue(com.vesper.assistant.core.phone_control.PhoneControlTools.validatePercentRange(100))
        assertFalse(com.vesper.assistant.core.phone_control.PhoneControlTools.validatePercentRange(150))
        assertFalse(com.vesper.assistant.core.phone_control.PhoneControlTools.validatePercentRange(-20))

        // 5. isOutcomeStrictlyVerified gates TASK_DONE vs TASK_ERROR
        assertTrue(
            com.vesper.assistant.core.phone_control.PhoneControlOrchestrator.isOutcomeStrictlyVerified(
                com.vesper.assistant.core.phone_control.PhoneControlOutcome(true, "Opened YouTube.")
            )
        )
        assertFalse(
            com.vesper.assistant.core.phone_control.PhoneControlOrchestrator.isOutcomeStrictlyVerified(
                com.vesper.assistant.core.phone_control.PhoneControlOutcome(true, "Failed to open YouTube.")
            )
        )
        assertFalse(
            com.vesper.assistant.core.phone_control.PhoneControlOrchestrator.isOutcomeStrictlyVerified(
                com.vesper.assistant.core.phone_control.PhoneControlOutcome(true, "Opened Internet settings — please confirm or toggle Wi-Fi on screen.")
            )
        )

        // 6. AutomationGuards Play Store " of ", YouTube player evidence (no bare comments), short-label forbidden check
        val playOf = com.vesper.assistant.core.phone_control.AutomationGuards.evaluateDeterministicCompletion(
            packageName = "com.android.vending",
            goal = "install spotify",
            nodeTexts = listOf("Spotify", "12 MB of 45 MB", "Cancel")
        )
        assertTrue(playOf is com.vesper.assistant.core.phone_control.PlannedStepAction.Done)

        val ytBareComments = com.vesper.assistant.core.phone_control.AutomationGuards.evaluateDeterministicCompletion(
            packageName = "com.google.android.youtube",
            goal = "play lo-fi music",
            nodeTexts = listOf("Home", "Shorts", "Comments")
        )
        assertNull(ytBareComments)

        val ytMinimize = com.vesper.assistant.core.phone_control.AutomationGuards.evaluateDeterministicCompletion(
            packageName = "com.google.android.youtube",
            goal = "play lo-fi music",
            nodeTexts = listOf("Minimize", "Pause video")
        )
        assertTrue(ytMinimize is com.vesper.assistant.core.phone_control.PlannedStepAction.Done)

        assertNull(
            com.vesper.assistant.core.phone_control.AutomationGuards.checkForbiddenButton(
                targetLabel = "Lo-Fi Study • Share • Save • Download",
                packageName = "com.google.android.youtube",
                goal = "play lo-fi"
            )
        )
        assertTrue(
            com.vesper.assistant.core.phone_control.AutomationGuards.checkForbiddenButton(
                targetLabel = "Share",
                packageName = "com.google.android.youtube",
                goal = "play lo-fi"
            ) != null
        )

        // 7. WindowNodeExtractor recycle guard & same-app fingerprint change detection
        assertFalse(com.vesper.assistant.core.phone_control.WindowNodeExtractor.shouldRecycleNode(33))
        assertTrue(com.vesper.assistant.core.phone_control.WindowNodeExtractor.shouldRecycleNode(32))
        val fp1 = com.vesper.assistant.core.phone_control.WindowNodeExtractor.computeScreenFingerprint("com.whatsapp", listOf("Chats", "Search"), 6)
        val fp2 = com.vesper.assistant.core.phone_control.WindowNodeExtractor.computeScreenFingerprint("com.whatsapp", listOf("Delete chat?", "Cancel", "Delete"), 3)
        assertTrue(fp1 != fp2)
    }
}
