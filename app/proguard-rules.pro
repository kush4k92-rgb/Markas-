# VESPER Release APK R8/ProGuard hardening rules

# Preserve line numbers and source file info for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# Keep all serialized config, session, voice, and phone-control data models
-keep class com.vesper.assistant.core.config.SavedProviderProfile { *; }
-keep class com.vesper.assistant.core.config.SavedProviderProfile$* { *; }
-keep class com.vesper.assistant.core.config.CustomHeader { *; }
-keep class com.vesper.assistant.core.config.CustomApiProtocol { *; }
-keep class com.vesper.assistant.core.config.ApiMode { *; }
-keep class com.vesper.assistant.core.config.AppConfig { *; }
-keep class com.vesper.assistant.core.config.VoiceProvider { *; }
-keep class com.vesper.assistant.core.config.CustomApiConfig { *; }
-keep class com.vesper.assistant.core.sessions.SessionRecord { *; }
-keep class com.vesper.assistant.core.sessions.SessionMessage { *; }
-keep class com.vesper.assistant.core.chat_engine.ChatMessage { *; }
-keep class com.vesper.assistant.core.chat_engine.ChatAttachment { *; }
-keep class com.vesper.assistant.core.chat_engine.ChatRole { *; }
-keep class com.vesper.assistant.core.voices.VoiceProfile { *; }
-keep class com.vesper.assistant.core.personas.PersonaProfile { *; }

# Keep Phone Control Engine planner DTOs, models, and tool contracts
-keep class com.vesper.assistant.core.phone_control.PlannedStepAction { *; }
-keep class com.vesper.assistant.core.phone_control.PlannedStepAction$* { *; }
-keep class com.vesper.assistant.core.phone_control.PhoneControlOutcome { *; }
-keep class com.vesper.assistant.core.phone_control.ConnectivityTarget { *; }
-keep class com.vesper.assistant.core.phone_control.ConnectivityCommand { *; }
-keep class com.vesper.assistant.core.phone_control.AutomationState { *; }
-keep class com.vesper.assistant.core.phone_control.PendingTaskState { *; }
-keep class com.vesper.assistant.core.phone_control.PendingTaskType { *; }
-keep class com.vesper.assistant.core.phone_control.ContactCandidate { *; }
-keep class com.vesper.assistant.core.phone_control.DiagnosticTraceEntry { *; }
-keep class com.vesper.assistant.core.phone_control.DiagnosticsSnapshot { *; }
-keep class com.vesper.assistant.core.phone_control.ToolCallRequest { *; }
-keep class com.vesper.assistant.core.phone_control.ToolCallResult { *; }
-keep class com.vesper.assistant.core.phone_control.HandoverRequest { *; }
-keep class com.vesper.assistant.core.phone_control.MediaAction { *; }
-keep class com.vesper.assistant.core.phone_control.NotificationSnapshot { *; }
-keep class com.vesper.assistant.core.phone_control.IntentClassification { *; }
-keep class com.vesper.assistant.core.phone_control.VesperAccessibilityService { *; }
-keep class com.vesper.assistant.core.phone_control.VesperNotificationService { *; }
-keep class com.vesper.assistant.core.phone_control.VesperControlOverlayService { *; }
-keep class com.vesper.assistant.core.voice_engine.VesperVoiceForegroundService { *; }
-keep class com.vesper.assistant.core.config.ExecutionMode { *; }
-keep class com.vesper.assistant.core.config.BackupManager { *; }
-keep class com.vesper.assistant.core.config.BackupPayload { *; }
-keep class com.vesper.assistant.core.config.UsageTracker { *; }
-keep class com.vesper.assistant.core.config.DailyUsageSnapshot { *; }
-keep class com.vesper.assistant.core.memory.MemoryEntry { *; }
-keep class com.vesper.assistant.core.memory.MemoryRepository { *; }
-keep class com.vesper.assistant.core.personas.PersonaTone { *; }
-keep class com.vesper.assistant.core.personas.CustomPersonaRecord { *; }
-keep class com.vesper.assistant.core.personas.PersonaRepository { *; }
-keep class com.vesper.assistant.core.privacy.PrivacyShieldRepository { *; }
-keep class com.vesper.assistant.core.privacy.ShieldedAppItem { *; }
-keep class com.vesper.assistant.core.license.LicenseManager { *; }
-keep class com.vesper.assistant.core.license.LicenseState { *; }
-keep class com.vesper.assistant.core.license.LicenseTier { *; }
-keep class com.vesper.assistant.core.license.FeatureGate { *; }
-keep class com.vesper.assistant.core.updater.AppUpdateChecker { *; }
-keep class com.vesper.assistant.core.updater.UpdateManifest { *; }
-keep class com.vesper.assistant.VesperApplication { *; }
-keep class com.vesper.assistant.core.config.BrandConfig { *; }
-keep class com.vesper.assistant.core.config.CrashLogStore { *; }
-keep class com.vesper.assistant.core.config.CrashLogEntry { *; }
-keep class com.vesper.assistant.core.config.ModelDetector$VerifiedLiveModel { *; }
-keep class com.vesper.assistant.core.phone_control.AutomationGuards { *; }
-keep class com.vesper.assistant.core.phone_control.PhoneControlEngine { *; }
-keep class com.vesper.assistant.core.phone_control.PhoneControlOrchestrator { *; }
-keep class com.vesper.assistant.core.phone_control.CommandDeduplicator { *; }
-keep class com.vesper.assistant.core.phone_control.WindowNodeExtractor { *; }
-keep class com.vesper.assistant.core.phone_control.DualSimHelper { *; }
-keep class com.vesper.assistant.core.phone_control.SimSlotInfo { *; }
-keep class com.vesper.assistant.core.phone_control.IntentGuard { *; }
-keep class com.vesper.assistant.core.phone_control.IntentRoute { *; }
-keep class com.vesper.assistant.core.phone_control.OfflineCommandRouter { *; }
-keep class com.vesper.assistant.core.phone_control.ScreenContextReader { *; }
-keep class com.vesper.assistant.core.voice_engine.AudioCuePlayer { *; }
-keep class com.vesper.assistant.core.voice_engine.CueType { *; }
-keep class com.vesper.assistant.core.voice_engine.GeminiLiveEngine$DuplicateTurnGuard { *; }
-keep class com.vesper.assistant.core.triggers.VesperAssistActivity { *; }
-keep class com.vesper.assistant.core.triggers.VesperQuickSettingsTile { *; }
-keep class com.vesper.assistant.core.triggers.PackageChangeReceiver { *; }
-keep class com.vesper.assistant.core.triggers.VesperVoiceInteractionService { *; }
-keep class com.vesper.assistant.core.triggers.VesperVoiceInteractionSessionService { *; }
-keep class com.vesper.assistant.core.triggers.VesperRecognitionService { *; }
-keep class com.vesper.assistant.core.phone_control.PhotoCameraTools { *; }
-keep class com.vesper.assistant.core.phone_control.PendingBackgroundCommandStore { *; }
-keep class com.vesper.assistant.core.phone_control.PendingBackgroundCommand { *; }
-keep class com.vesper.assistant.core.phone_control.CommandDeduplicator$LockStatus { *; }
-keep class com.vesper.assistant.core.phone_control.AppLookupResult { *; }
-keep class com.vesper.assistant.core.phone_control.AppLookupResult$* { *; }
-keep class com.vesper.assistant.core.phone_control.ParsedPhotoCommand { *; }
-keep class com.vesper.assistant.core.phone_control.ParsedPhotoCommand$* { *; }
-keep class com.vesper.assistant.core.phone_control.OfflineCommandRouter$ParsedPhotoCommand { *; }
-keep class com.vesper.assistant.core.phone_control.OfflineCommandRouter$ParsedPhotoCommand$* { *; }
-keep class com.vesper.assistant.core.phone_control.OfflineRouteResult { *; }
-keep class com.vesper.assistant.core.phone_control.ToolExecutionResult { *; }
-keep class com.vesper.assistant.core.phone_control.MultiStepParts { *; }
-keep class com.vesper.assistant.core.phone_control.PendingAppChoice { *; }

# Keep enums cleanly for valueOf/values lookups
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# OkHttp / Okio / org.json safety
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keep class org.json.** { *; }
