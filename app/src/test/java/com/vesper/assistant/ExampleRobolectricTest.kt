package com.vesper.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vesper.assistant.core.chat_engine.ChatEngine
import com.vesper.assistant.core.chat_engine.ChatMessage
import com.vesper.assistant.core.chat_engine.ChatRole
import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.core.phone_control.PermissionManager
import com.vesper.assistant.core.phone_control.PhoneControlEngine
import com.vesper.assistant.core.phone_control.PlannedStepAction
import com.vesper.assistant.core.phone_control.ToolCallResult
import com.vesper.assistant.core.phone_control.VesperAccessibilityService
import com.vesper.assistant.core.phone_control.VesperToolRegistry
import com.vesper.assistant.core.sessions.SessionMessage
import com.vesper.assistant.core.sessions.SessionRecord
import com.vesper.assistant.core.sessions.SessionRepository
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read string and commercial package id from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertTrue("Expected non-blank app_name", appName.isNotBlank())
        assertEquals("com.vesper.assistant", context.packageName)
    }

    @Test
    fun `chatEngine automatically fails over from 429 to priority two`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port

        server.createContext("/p1/v1/chat/completions") { exchange ->
            val body = """{"error":{"message":"Quota exceeded"}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(429, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/p2/v1/chat/completions") { exchange ->
            val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Failover \"}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{\"content\":\"succeeded.\"}}]}\n\n" +
                "data: [DONE]\n\n"
            val bytes = sse.toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val router = ProviderRouter()
            val p1 = SavedProviderProfile(
                id = "p1",
                apiMode = ApiMode.CUSTOM,
                displayName = "Primary",
                baseUrl = "http://127.0.0.1:$port/p1/v1",
                modelId = "primary-model",
                protocol = CustomApiProtocol.OPENAI_COMPATIBLE,
                priorityRank = 1,
                hasApiKey = true
            )
            val p2 = SavedProviderProfile(
                id = "p2",
                apiMode = ApiMode.CUSTOM,
                displayName = "DeepSeek",
                baseUrl = "http://127.0.0.1:$port/p2/v1",
                modelId = "deepseek-chat",
                protocol = CustomApiProtocol.OPENAI_COMPATIBLE,
                priorityRank = 2,
                hasApiKey = true
            )
            var switchedLabel: String? = null
            val chunks = ChatEngine().streamWithFailover(
                router = router,
                candidates = listOf(p1, p2),
                resolveApiKey = { "test-key" },
                systemInstruction = "You are concise.",
                history = listOf(ChatMessage(role = ChatRole.USER, text = "Hello")),
                onProviderSwitched = { switched, isFailover ->
                    if (isFailover) switchedLabel = ProviderRouter.failoverLabel(switched)
                }
            ).toList()

            assertEquals("Failover succeeded.", chunks.joinToString(""))
            assertEquals("Switched to Priority 2 • DeepSeek", switchedLabel)
            assertTrue(router.isInCooldown("p1"))
            assertFalse(router.isInCooldown("p2"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `sessionRepository persists pin rename bulk delete and undo restore`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SessionRepository(context)
        val existingIds = repo.sessions.value.map { it.id }.toSet()
        if (existingIds.isNotEmpty()) repo.deleteSessions(existingIds)

        val s1 = SessionRecord(
            id = "s1",
            title = "First Auto",
            timestampMs = 1_000_000L,
            durationSeconds = 30L,
            voiceName = "Marcus",
            personaTitle = "Senior Advisor",
            messages = listOf(SessionMessage("user", "Hello"))
        )
        val s2 = SessionRecord(
            id = "s2",
            title = "Second Auto",
            timestampMs = 2_000_000L,
            durationSeconds = 40L,
            voiceName = "Elena",
            personaTitle = "Senior Advisor",
            messages = listOf(SessionMessage("user", "Hi"))
        )
        repo.saveSession(s1)
        repo.saveSession(s2)
        assertEquals(listOf("s2", "s1"), repo.sessions.value.map { it.id })

        repo.toggleSaved("s1")
        assertEquals(listOf("s1", "s2"), repo.sessions.value.map { it.id })
        assertTrue(repo.sessions.value.first { it.id == "s1" }.isSaved)

        repo.renameSession("s1", "My Pinned Strategy")
        repo.saveSession(s1.copy(title = "Overwritten Auto", isSaved = false, isCustomTitle = false))
        val reloaded = SessionRepository(context).sessions.value.first { it.id == "s1" }
        assertEquals("My Pinned Strategy", reloaded.title)
        assertTrue(reloaded.isCustomTitle)
        assertTrue(reloaded.isSaved)

        val deleted = repo.deleteSessions(setOf("s1", "s2"))
        assertEquals(2, deleted.size)
        assertTrue(repo.sessions.value.isEmpty())

        repo.restoreSessions(deleted)
        assertEquals(listOf("s1", "s2"), repo.sessions.value.map { it.id })
    }

    @Test
    fun `phoneControlEngine parses submit action screen hash and sparse detection`() {
        val tap = PhoneControlEngine.parsePlannedActionJson("""{"action":"tap","query":"Search","reason":"Open search"}""")
        assertTrue(tap is PlannedStepAction.TapQuery)
        assertEquals("Search", (tap as PlannedStepAction.TapQuery).query)

        val typeNoSubmit = PhoneControlEngine.parsePlannedActionJson("""{"action":"type","text":"lo-fi music"}""")
        assertTrue(typeNoSubmit is PlannedStepAction.TypeText)
        assertEquals("lo-fi music", (typeNoSubmit as PlannedStepAction.TypeText).text)
        assertFalse(typeNoSubmit.submit)

        val typeWithSubmit = PhoneControlEngine.parsePlannedActionJson("""{"action":"type","text":"vesper ai","submit":true}""")
        assertTrue(typeWithSubmit is PlannedStepAction.TypeText)
        assertEquals("vesper ai", (typeWithSubmit as PlannedStepAction.TypeText).text)
        assertTrue(typeWithSubmit.submit)

        val scroll = PhoneControlEngine.parsePlannedActionJson("""{"action":"scroll","direction":"up"}""")
        assertTrue(scroll is PlannedStepAction.Scroll)
        assertEquals(VesperAccessibilityService.ScrollDirection.UP, (scroll as PlannedStepAction.Scroll).direction)

        val done = PhoneControlEngine.parsePlannedActionJson("""{"action":"done","summary":"Playing lo-fi music."}""")
        assertTrue(done is PlannedStepAction.Done)
        assertEquals("Playing lo-fi music.", (done as PlannedStepAction.Done).summary)

        // Screen hash ignores pure coordinate jitter while catching label/package changes
        val screenA1 = """{"package":"com.youtube","nodes":[{"text":"Search","cls":"EditText","edit":true,"x":100,"y":120},{"text":"Trending","cls":"Button","click":true,"x":200,"y":300}]}"""
        val screenA2 = """{"package":"com.youtube","nodes":[{"text":"Search","cls":"EditText","edit":true,"x":104,"y":124},{"text":"Trending","cls":"Button","click":true,"x":202,"y":305}]}"""
        val screenB = """{"package":"com.youtube","nodes":[{"text":"Search","cls":"EditText","edit":true,"x":100,"y":120},{"text":"Subscriptions","cls":"Button","click":true,"x":200,"y":300}]}"""
        assertEquals(PhoneControlEngine.computeScreenHash(screenA1), PhoneControlEngine.computeScreenHash(screenA2))
        assertNotEquals(PhoneControlEngine.computeScreenHash(screenA1), PhoneControlEngine.computeScreenHash(screenB))

        // Sparse / unlabeled detection
        val sparseScreen = """{"package":"com.game","nodes":[{"cls":"View","click":true,"x":100,"y":200}]}"""
        assertTrue(PhoneControlEngine.isScreenSparseOrUnlabeled(sparseScreen))

        val unlabeledScreen = """{"package":"com.app","nodes":[
            {"cls":"ImageView","click":true,"x":10,"y":10},
            {"cls":"ImageView","click":true,"x":20,"y":10},
            {"cls":"ImageView","click":true,"x":30,"y":10},
            {"text":"OK","cls":"Button","click":true,"x":40,"y":10}
        ]}"""
        assertTrue(PhoneControlEngine.isScreenSparseOrUnlabeled(unlabeledScreen))

        val labeledScreen = """{"package":"com.app","nodes":[
            {"text":"Home","cls":"Button","click":true,"x":10,"y":10},
            {"text":"Search","cls":"Button","click":true,"x":20,"y":10},
            {"text":"Library","cls":"Button","click":true,"x":30,"y":10}
        ]}"""
        assertFalse(PhoneControlEngine.isScreenSparseOrUnlabeled(labeledScreen))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val summary = PermissionManager.loadSummary(context)
        assertEquals(16, summary.totalCount)
        assertEquals(7, summary.coreItems.size)
        assertEquals(9, summary.runtimeItems.size)
    }

    @Test
    fun `phoneControlEngine extracts balanced json and parses all 18 actions`() {
        val fenced = "Here is the next step:\n```json\n{\"action\":\"tap_node\",\"index\":4,\"sensitive\":true,\"reason\":\"Confirm pay\"}\n```\nDone."
        assertEquals(
            """{"action":"tap_node","index":4,"sensitive":true,"reason":"Confirm pay"}""",
            PhoneControlEngine.extractBalancedJsonObject(fenced)
        )

        val tapNode = PhoneControlEngine.parsePlannedActionJson(fenced) as PlannedStepAction.TapNode
        assertEquals(4, tapNode.index)
        assertTrue(tapNode.sensitive)

        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"open_app","app":"YouTube"}""") is PlannedStepAction.OpenApp)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"tap_xy","x":500,"y":300}""") is PlannedStepAction.TapXY)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"double_tap_xy","x":400,"y":400}""") is PlannedStepAction.DoubleTapXY)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"long_press_xy","x":200,"y":700,"duration_ms":800}""") is PlannedStepAction.LongPressXY)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"clear_and_type","text":"vesper","submit":true}""") is PlannedStepAction.ClearAndType)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"swipe","x1":200,"y1":800,"x2":200,"y2":200}""") is PlannedStepAction.Swipe)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"press_enter"}""") is PlannedStepAction.PressEnter)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"hide_keyboard"}""") is PlannedStepAction.HideKeyboard)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"back"}""") is PlannedStepAction.Back)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"home"}""") is PlannedStepAction.Home)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"recents"}""") is PlannedStepAction.Recents)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"wait","ms":900}""") is PlannedStepAction.Wait)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"ask_user_handover","reason":"Enter OTP"}""") is PlannedStepAction.AskUserHandover)
        assertTrue(PhoneControlEngine.parsePlannedActionJson("""{"action":"fail","reason":"App crashed"}""") is PlannedStepAction.Fail)
    }

    @Test
    fun `vesperToolRegistry exports all 24 tool schemas across providers`() {
        assertEquals(24, VesperToolRegistry.toolNames.size)
        assertTrue(VesperToolRegistry.toolNames.contains("read_current_screen"))
        assertTrue(VesperToolRegistry.toolNames.contains("capture_photo"))
        assertTrue(VesperToolRegistry.toolNames.contains("switch_camera_lens"))
        assertTrue(VesperToolRegistry.toolNames.contains("search_gallery_photos"))
        assertTrue(VesperToolRegistry.toolNames.contains("select_and_share_photo"))
        assertTrue(VesperToolRegistry.toolNames.contains("open_photo_for_editing"))
        assertEquals(
            24,
            VesperToolRegistry.toGeminiToolsArray()
                .getJSONObject(0)
                .getJSONArray("functionDeclarations")
                .length()
        )
        assertEquals(24, VesperToolRegistry.toOpenAiChatToolsArray().length())
        assertEquals(24, VesperToolRegistry.toOpenAiRealtimeToolsArray().length())
        assertEquals(24, VesperToolRegistry.toAnthropicToolsArray().length())
        val fallback = VesperToolRegistry.toCompactPromptFallback()
        assertTrue(fallback.contains("open_app"))
        assertTrue(fallback.contains("automate_app_task"))
        assertTrue(fallback.contains("read_current_screen"))
        assertTrue(fallback.contains("capture_photo"))
        assertTrue(fallback.contains("search_gallery_photos"))
    }

    @Test
    fun `chatEngine parses fallback tool json and executes native openAi tool call`() = runBlocking {
        val parsed = ChatEngine.parseFallbackToolCallJson("""{"vesper_tool":"open_app","arguments":{"app_name":"YouTube"}}""")
        assertEquals("open_app", parsed?.name)
        assertEquals("YouTube", org.json.JSONObject(parsed!!.argumentsJson).optString("app_name"))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        var executedToolName: String? = null
        var executedApp: String? = null

        server.createContext("/v1/chat/completions") { exchange ->
            val sse = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"open_app\",\"arguments\":\"{\\\"app_name\\\":\\\"YouTube\\\"}\"}}]}}]}\n\n" +
                "data: [DONE]\n\n"
            val bytes = sse.toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val router = ProviderRouter()
            val profile = SavedProviderProfile(
                id = "t1",
                apiMode = ApiMode.CUSTOM,
                displayName = "TestTool",
                baseUrl = "http://127.0.0.1:$port/v1",
                modelId = "gpt-4o-mini",
                protocol = CustomApiProtocol.OPENAI_COMPATIBLE,
                priorityRank = 1,
                hasApiKey = true
            )
            val output = ChatEngine().streamWithFailover(
                router = router,
                candidates = listOf(profile),
                resolveApiKey = { "key" },
                systemInstruction = "Use tools.",
                history = listOf(ChatMessage(role = ChatRole.USER, text = "Open YouTube")),
                onToolCall = { req ->
                    executedToolName = req.name
                    executedApp = org.json.JSONObject(req.argumentsJson).optString("app_name")
                    ToolCallResult(
                        callId = req.callId,
                        name = req.name,
                        success = true,
                        resultText = "Opened YouTube."
                    )
                }
            ).toList().joinToString("")

            assertEquals("open_app", executedToolName)
            assertEquals("YouTube", executedApp)
            assertTrue(output.contains("Opened YouTube."))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `phoneControlEngine filters out realtime websocket only voice models`() {
        val wsVoice = SavedProviderProfile(
            id = "ws1",
            apiMode = ApiMode.CUSTOM,
            displayName = "Realtime",
            baseUrl = "wss://api.openai.com/v1/realtime",
            modelId = "gpt-4o-realtime-preview",
            protocol = CustomApiProtocol.OPENAI_COMPATIBLE,
            priorityRank = 1,
            hasApiKey = true
        )
        val fastText = SavedProviderProfile(
            id = "txt1",
            apiMode = ApiMode.CUSTOM,
            displayName = "TextModel",
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o-mini",
            protocol = CustomApiProtocol.OPENAI_COMPATIBLE,
            priorityRank = 2,
            hasApiKey = true
        )
        val filtered = PhoneControlEngine.filterPlannerCandidates(ProviderRouter(), listOf(wsVoice, fastText))
        assertEquals(listOf("txt1"), filtered.map { it.id })
    }

    @Test
    fun `backupManager encrypts round trips and rejects wrong password`() {
        val payload = com.vesper.assistant.core.config.BackupPayload(
            includeApiKeys = false,
            configJson = org.json.JSONObject().put("executionMode", "bg"),
            privacyShieldPackages = setOf("com.phonepe.app"),
            memoriesJson = org.json.JSONArray().put(org.json.JSONObject().put("text", "Prefers concise replies"))
        )
        val encrypted = com.vesper.assistant.core.config.BackupManager.encryptPayload(payload, "SecretPass#1")
        assertFalse(encrypted.contains("Prefers concise replies"))

        val decrypted = com.vesper.assistant.core.config.BackupManager.decryptPayload(encrypted, "SecretPass#1")
        assertEquals("bg", decrypted.configJson.optString("executionMode"))
        assertTrue(decrypted.privacyShieldPackages.contains("com.phonepe.app"))
        assertEquals(1, decrypted.memoriesJson.length())

        var threw = false
        try {
            com.vesper.assistant.core.config.BackupManager.decryptPayload(encrypted, "WrongPass")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected wrong password to throw", threw)
    }

    @Test
    fun `phase1 and phase2 json helpers work accurately`() = runBlocking {
        // Non-blocking voice tool response payloads
        val geminiResp = com.vesper.assistant.core.voice_engine.GeminiLiveEngine.buildToolResponseJson(
            callId = "c1",
            name = "automate_app_task",
            resultText = "{\"status\":\"started\"}"
        )
        val geminiRespStr = geminiResp.toString()
        assertTrue(geminiRespStr.contains("toolResponse"))
        assertTrue(geminiRespStr.contains("c1"))

        val openAiResp = com.vesper.assistant.core.voice_engine.OpenAiRealtimeEngine.buildFunctionCallOutputJson(
            callId = "o1",
            output = "{\"status\":\"started\"}"
        )
        val openAiRespStr = openAiResp.toString()
        assertTrue(openAiRespStr.contains("function_call_output"))
        assertTrue(openAiRespStr.contains("o1"))

        // Batch planning capped at 3 actions & abort-on-failure
        val batchJson = """{"actions":[
            {"action":"tap","query":"Search"},
            {"action":"type","text":"music","submit":true},
            {"action":"wait","ms":300},
            {"action":"back"}
        ]}"""
        val batch = PhoneControlEngine.parsePlannedBatchJson(batchJson)
        assertEquals(3, batch.size)

        var executedCount = 0
        val completed = PhoneControlEngine.executeVerifiedBatch(batch) { _ ->
            executedCount += 1
            executedCount == 1 // 2nd action fails -> abort immediately
        }
        assertEquals(1, completed)
        assertEquals(2, executedCount)

        // Screen context reader text extraction
        val tree = """{"package":"com.vesper.reader","nodes":[{"text":"Headline One"},{"text":"Summary text"},{"text":""}]}"""
        val readable = com.vesper.assistant.core.phone_control.ScreenContextReader.extractReadableTextFromTreeJson(tree)
        assertTrue(readable.contains("Headline One"))
        assertTrue(readable.contains("Summary text"))

        // Update manifest parser & SHA-256 verification
        val manifest = com.vesper.assistant.core.updater.AppUpdateChecker.parseManifest(
            """{"versionCode":3,"versionName":"2.1.0","apkUrl":"https://example.com/v.apk","sha256":"abcdef1234567890abcdef1234567890","changelog":"Speed boost"}"""
        )
        assertEquals(3, manifest?.versionCode)
        assertEquals("2.1.0", manifest?.versionName)

        val tempFile = java.io.File.createTempFile("vesper_test", ".bin")
        try {
            tempFile.writeText("vesper-integrity-check")
            val expected = com.vesper.assistant.core.updater.AppUpdateChecker.sha256Hex("vesper-integrity-check".toByteArray())
            assertTrue(com.vesper.assistant.core.updater.AppUpdateChecker.verifyFileSha256(tempFile, expected))
            assertFalse(com.vesper.assistant.core.updater.AppUpdateChecker.verifyFileSha256(tempFile, "0".repeat(64)))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `personaRepository persists custom personas across reloads`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.vesper.assistant.core.personas.PersonaRepository(context)
        repo.customPersonas.value.forEach { repo.deleteCustomPersona(it.id) }

        val saved = repo.saveCustomPersona(
            name = "Legal Counsel",
            roleTitle = "Contract Specialist",
            tone = com.vesper.assistant.core.personas.PersonaTone.ANALYTICAL,
            instructions = "Identify risks, indemnity traps, and key negotiation points."
        )
        assertTrue(saved != null)
        val reloaded = com.vesper.assistant.core.personas.PersonaRepository(context).customPersonas.value
        assertEquals(1, reloaded.size)
        assertEquals("Legal Counsel", reloaded.first().name)
        assertEquals(com.vesper.assistant.core.personas.PersonaTone.ANALYTICAL, reloaded.first().tone)
    }

    @Test
    fun `verified tool payloads and system task result frames are valid json`() {
        val verifiedJson = com.vesper.assistant.core.phone_control.PhoneControlOrchestrator
            .buildVerifiedToolPayloadJson("completed", true, "Opened YouTube.")
        assertTrue(verifiedJson.contains("\"verified\":true"))
        assertTrue(verifiedJson.contains("\"status\":\"completed\""))

        val inProgress = com.vesper.assistant.core.voice_engine.GeminiLiveEngine.buildInProgressToolPayloadJson()
        assertTrue(inProgress.contains("\"status\":\"in_progress\""))
        assertTrue(inProgress.contains("\"verified\":false"))

        val sysTurn = com.vesper.assistant.core.voice_engine.GeminiLiveEngine.buildSystemTaskResultJson(verifiedJson).toString()
        assertTrue(sysTurn.contains("[SYSTEM_TASK_RESULT]"))
        assertTrue(sysTurn.contains("clientContent"))

        val openAiTurn = com.vesper.assistant.core.voice_engine.OpenAiRealtimeEngine.buildSystemTaskResultItemJson(verifiedJson).toString()
        assertTrue(openAiTurn.contains("[SYSTEM_TASK_RESULT]"))
        assertTrue(openAiTurn.contains("conversation.item.create"))
    }

    @Test
    fun `gemini live model detector and tool schema audit are strictly compliant`() {
        val sampleModelsJson = """{
            "models": [
                {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.0-flash-live-001", "supportedGenerationMethods": ["bidiGenerateContent"]},
                {"name": "models/gemini-2.5-flash-native-audio-preview-12-2025", "supportedGenerationMethods": ["bidiGenerateContent"]}
            ]
        }"""
        val verified = com.vesper.assistant.core.config.ModelDetector.parseGeminiBidiLiveModels(sampleModelsJson, "v1beta")
        assertEquals(2, verified.size)
        assertEquals("gemini-2.5-flash-native-audio-preview-12-2025", verified.first().modelId)
        assertFalse(verified.any { it.modelId == "gemini-2.5-flash-lite" })

        val geminiTools = VesperToolRegistry.toGeminiToolsArray()
        val forbidden = VesperToolRegistry.findForbiddenGeminiSchemaKeys(geminiTools)
        assertTrue("Expected zero forbidden Gemini schema keys, found: $forbidden", forbidden.isEmpty())

        val decls = geminiTools.getJSONObject(0).getJSONArray("functionDeclarations")
        var checkedStopAutomation = false
        for (i in 0 until decls.length()) {
            val fn = decls.getJSONObject(i)
            if (fn.optString("name") == "stop_automation") {
                checkedStopAutomation = true
                assertFalse("Zero-arg stop_automation should omit empty parameters object", fn.has("parameters"))
            }
        }
        assertTrue(checkedStopAutomation)
    }

    @Test
    fun `crashLogStore persists entries in newest-first order and enforces ring buffer cap`() {
        val tempFile = java.io.File.createTempFile("vesper_crash_test", ".json")
        try {
            tempFile.delete()
            for (i in 1..25) {
                val cleanMsg = com.vesper.assistant.core.config.CrashLogStore.sanitizeSensitiveText(
                    "Crash #$i with key=secret_$i"
                )
                com.vesper.assistant.core.config.CrashLogStore.appendEntry(
                    file = tempFile,
                    entry = com.vesper.assistant.core.config.CrashLogEntry(
                        timestampMs = 1_000L + i,
                        threadName = "main",
                        exceptionType = "IllegalStateException",
                        message = cleanMsg,
                        stackTop = "at Test.kt:$i",
                        appVersion = "2.1.0 (1)",
                        androidSdk = 36
                    ),
                    maxEntries = 20
                )
            }
            val loaded = com.vesper.assistant.core.config.CrashLogStore.readAllFromFile(tempFile)
            assertEquals(20, loaded.size)
            assertEquals(1_025L, loaded.first().timestampMs)
            assertEquals(1_006L, loaded.last().timestampMs)
            assertFalse(loaded.first().message.contains("secret_25"))
            assertTrue(loaded.first().message.contains("[REDACTED]"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `v22 guards backup rules audio cues live setup and app cache work`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Deterministic AutomationGuards completion & purchase safety
        assertTrue(com.vesper.assistant.core.phone_control.AutomationGuards.isPureOpenAppGoal("open youtube", "YouTube"))
        assertFalse(com.vesper.assistant.core.phone_control.AutomationGuards.isPureOpenAppGoal("open youtube and play lo-fi", "YouTube"))

        val playStoreInstalledScreen = """{"package":"com.android.vending","nodes":[
            {"text":"WhatsApp Messenger","cls":"TextView","click":false},
            {"text":"Open","cls":"Button","click":true},
            {"text":"Uninstall","cls":"Button","click":true}
        ]}"""
        val playDone = com.vesper.assistant.core.phone_control.AutomationGuards.evaluateDeterministicCompletion(
            packageName = "com.android.vending",
            goal = "install whatsapp on play store",
            nodeTexts = listOf("WhatsApp Messenger", "Open", "Uninstall")
        )
        assertTrue(playDone is com.vesper.assistant.core.phone_control.PlannedStepAction.Done)

        val forbidden = com.vesper.assistant.core.phone_control.AutomationGuards.checkForbiddenButton(
            targetLabel = "Uninstall",
            packageName = "com.android.vending",
            goal = "install whatsapp"
        )
        assertTrue(forbidden != null)

        // 2. Backup rules exclude KeyStore-backed vesper_secure_vault.xml
        val backupXml = context.resources.getXml(R.xml.backup_rules)
        val backupContent = buildString {
            var evt = backupXml.eventType
            while (evt != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (evt == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    append(backupXml.name).append(":")
                    for (i in 0 until backupXml.attributeCount) {
                        append(backupXml.getAttributeValue(i)).append(";")
                    }
                }
                evt = backupXml.next()
            }
        }
        assertTrue(backupContent.contains("vesper_secure_vault.xml"))

        // 3. AudioCuePlayer synthesis and Silent/Vibrate/DND gates
        val pcm = com.vesper.assistant.core.voice_engine.AudioCuePlayer.synthesizePcm(
            com.vesper.assistant.core.voice_engine.CueType.LISTEN_START
        )
        assertTrue(pcm.isNotEmpty() && pcm.size < 4000)
        assertFalse(
            com.vesper.assistant.core.voice_engine.AudioCuePlayer.shouldPlayCue(
                soundCuesEnabled = true,
                ringerMode = android.media.AudioManager.RINGER_MODE_SILENT,
                interruptionFilter = android.app.NotificationManager.INTERRUPTION_FILTER_ALL
            )
        )
        assertFalse(
            com.vesper.assistant.core.voice_engine.AudioCuePlayer.shouldPlayCue(
                soundCuesEnabled = true,
                ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL,
                interruptionFilter = android.app.NotificationManager.INTERRUPTION_FILTER_NONE
            )
        )
        assertTrue(
            com.vesper.assistant.core.voice_engine.AudioCuePlayer.shouldPlayCue(
                soundCuesEnabled = true,
                ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL,
                interruptionFilter = android.app.NotificationManager.INTERRUPTION_FILTER_ALL
            )
        )

        // 4. GeminiLiveEngine setup payload includes contextWindowCompression & sessionResumption without transparent
        val setup = com.vesper.assistant.core.voice_engine.GeminiLiveEngine.buildSetupPayloadJson(
            modelPath = "models/gemini-2.5-flash-native-audio-preview-12-2025",
            systemInstruction = "Be helpful",
            voiceId = "Puck",
            includeTools = true,
            includeSessionFeatures = true,
            resumptionHandle = "resume_abc_123"
        ).toString()
        assertTrue(setup.contains("contextWindowCompression"))
        assertTrue(setup.contains("slidingWindow"))
        assertTrue(setup.contains("sessionResumption"))
        assertTrue(setup.contains("resume_abc_123"))
        assertFalse(setup.contains("transparent"))

        // 5. Launchable app cache invalidation
        com.vesper.assistant.core.phone_control.PhoneControlTools.indexInstalledApps(context, forceRefresh = true)
        com.vesper.assistant.core.phone_control.PhoneControlTools.invalidateAppCache()
        assertEquals(0, com.vesper.assistant.core.phone_control.PhoneControlTools.getCachedAppCount())
    }

    @Test
    fun `v23 pending background command store enforces TTL and single consume`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = com.vesper.assistant.core.phone_control.PendingBackgroundCommandStore
        val saved = store.createAndSave(
            context = context,
            originalCommand = "open youtube and play lo-fi",
            targetApp = "youtube",
            returnPackage = "com.example.caller",
            executionMode = com.vesper.assistant.core.config.ExecutionMode.BG
        )
        val intent = store.attachToIntent(android.content.Intent(), saved)
        val extracted = store.extractFromIntent(context, intent)
        assertTrue(extracted != null)
        assertEquals(saved.id, extracted?.id)
        assertTrue(store.shouldConsume(extracted, nowMs = saved.createdAtMs + 10_000L))
        assertFalse(store.shouldConsume(extracted, nowMs = saved.createdAtMs + com.vesper.assistant.core.phone_control.PendingBackgroundCommand.TTL_MS + 1L))

        store.markConsumed(context, saved.id)
        assertEquals(null, store.extractFromIntent(context, intent))
        assertFalse(store.shouldConsume(store.load(context), nowMs = saved.createdAtMs + 1_000L))
    }

    @Test
    fun `v23 brightness and volume reject out of range values strictly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bHigh = com.vesper.assistant.core.phone_control.PhoneControlTools.setBrightness(context, 150)
        assertFalse(bHigh.success)
        assertFalse(bHigh.verified)
        val bLow = com.vesper.assistant.core.phone_control.PhoneControlTools.setBrightness(context, -20)
        assertFalse(bLow.success)
        assertFalse(bLow.verified)
        val vHigh = com.vesper.assistant.core.phone_control.PhoneControlTools.setVolume(context, "media", 150)
        assertFalse(vHigh.success)
        assertFalse(vHigh.verified)
        val vLow = com.vesper.assistant.core.phone_control.PhoneControlTools.setVolume(context, "media", -10)
        assertFalse(vLow.success)
        assertFalse(vLow.verified)

        val geminiTools = VesperToolRegistry.toGeminiToolsArray()
        val forbidden = VesperToolRegistry.findForbiddenGeminiSchemaKeys(geminiTools)
        assertTrue("Expected zero forbidden Gemini schema keys with 24 tools, found: $forbidden", forbidden.isEmpty())
    }

    @Test
    fun `audit fixes preserve mute lock truthful verified unicode memories and exact listener match`() {
        // 1. Mute Lock must survive failover/reconnect (resetCallState=false) and only reset on full end
        assertFalse(com.vesper.assistant.core.voice_engine.VoiceSessionController.shouldResetMuteOnStop(false))
        assertTrue(com.vesper.assistant.core.voice_engine.VoiceSessionController.shouldResetMuteOnStop(true))

        // 2. ToolCallResult carries explicit verified flag independently of success
        val unverified = ToolCallResult("c1", "open_whatsapp_chat", success = true, resultText = "Multiple contacts", verified = false)
        assertFalse(unverified.verified)
        val defaultVerified = ToolCallResult("c2", "set_volume", success = false, resultText = "Failed")
        assertFalse(defaultVerified.verified)

        // 3. Strict verification treats disambiguation / prompt / invalid outcomes as unverified
        assertFalse(
            com.vesper.assistant.core.phone_control.PhoneControlOrchestrator.isOutcomeStrictlyVerified(
                com.vesper.assistant.core.phone_control.PhoneControlOutcome(true, "I found multiple contacts for \"Rahul\". Which one should I call?")
            )
        )
        assertFalse(
            com.vesper.assistant.core.phone_control.PhoneControlOrchestrator.isOutcomeStrictlyVerified(
                com.vesper.assistant.core.phone_control.PhoneControlOutcome(true, "Opened Bluetooth prompt — please tap Allow on screen.")
            )
        )
        assertTrue(
            com.vesper.assistant.core.phone_control.PhoneControlOrchestrator.isOutcomeStrictlyVerified(
                com.vesper.assistant.core.phone_control.PhoneControlOutcome(true, "Opened WhatsApp chat for Rahul.")
            )
        )

        // 4. MemoryRepository preserves Devanagari/Hindi characters in normalization & prompt cap
        val hindiKey = com.vesper.assistant.core.memory.MemoryRepository.normalizeKey("मेरा नाम राहुल है!")
        assertTrue("Expected Devanagari memory key to remain non-empty", hindiKey.isNotEmpty())
        val capped = com.vesper.assistant.core.memory.MemoryRepository.capForPrompt(
            listOf("मेरा नाम राहुल है", "मेरा नाम राहुल है!", "Prefers concise English")
        )
        assertEquals(2, capped.size)

        // 5. PermissionManager rejects substring spoof packages for notification listener
        val flat = "com.vesper.assistant/com.vesper.assistant.core.phone_control.VesperNotificationService"
        val short = "com.vesper.assistant/.core.phone_control.VesperNotificationService"
        assertTrue(PermissionManager.matchesNotificationListenerEntry(flat, flat, short))
        assertTrue(PermissionManager.matchesNotificationListenerEntry(short, flat, short))
        assertFalse(PermissionManager.matchesNotificationListenerEntry("com.vesper.assistant.evil/.Listener", flat, short))
        assertFalse(PermissionManager.matchesNotificationListenerEntry("", flat, short))

        // 6. ThirdPartyVoiceEngine TTS fallback aligns with VoicePreviewPlayer
        assertEquals(
            listOf("gemini-2.5-flash-preview-tts", "gemini-3.1-flash-tts-preview"),
            com.vesper.assistant.core.voice_engine.ThirdPartyVoiceEngine.GEMINI_TTS_MODELS
        )
    }

    @Test
    fun `audit notification reader respects PrivacyShield filter predicate`() {
        val blockedSet = setOf("com.phonepe.app", "com.google.android.apps.authenticator2")
        val filtered = com.vesper.assistant.core.phone_control.VesperNotificationService.readNotifications(
            appFilter = null,
            isPackageBlocked = { it in blockedSet }
        )
        assertTrue(filtered.none { it.packageName in blockedSet })
        val replyCandidate = com.vesper.assistant.core.phone_control.VesperNotificationService.findLatestReplyable(
            appOrSenderQuery = "PhonePe",
            isPackageBlocked = { it in blockedSet }
        )
        assertEquals(null, replyCandidate)
    }
}
