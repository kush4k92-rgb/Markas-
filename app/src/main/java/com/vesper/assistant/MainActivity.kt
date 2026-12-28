package com.vesper.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vesper.assistant.core.config.CrashLogStore
import com.vesper.assistant.core.triggers.VesperAssistActivity
import com.vesper.assistant.ui.VesperScreen
import com.vesper.assistant.ui.VesperViewModel
import com.vesper.assistant.ui.components.MenuDrawer
import com.vesper.assistant.ui.components.UpdateDialog
import com.vesper.assistant.ui.screens.ActiveVoiceScreen
import com.vesper.assistant.ui.screens.AiHubScreen
import com.vesper.assistant.ui.screens.AiProviderScreen
import com.vesper.assistant.ui.screens.BackupRestoreDialog
import com.vesper.assistant.ui.screens.ChatView
import com.vesper.assistant.ui.screens.CustomAppScreen
import com.vesper.assistant.ui.screens.HomeScreen
import com.vesper.assistant.ui.screens.LicenseScreen
import com.vesper.assistant.ui.screens.MemoryScreen
import com.vesper.assistant.ui.screens.OnboardingScreen
import com.vesper.assistant.ui.screens.PermissionsScreen
import com.vesper.assistant.ui.screens.PersonaBuilderScreen
import com.vesper.assistant.ui.screens.PrivacyShieldScreen
import com.vesper.assistant.ui.screens.SettingsScreen
import com.vesper.assistant.ui.screens.VoiceStudioScreen
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.VesperTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VesperViewModel by viewModels()
    private val pendingVoiceTrigger = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLogStore.install(this)
        val navyArgb = NavyBackground.toArgb()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(navyArgb),
            navigationBarStyle = SystemBarStyle.dark(navyArgb)
        )
        @Suppress("DEPRECATION")
        window.statusBarColor = navyArgb
        @Suppress("DEPRECATION")
        window.navigationBarColor = navyArgb
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        handleIncomingIntent(intent)
        setContent {
            VesperTheme {
                VesperApp(
                    viewModel = viewModel,
                    pendingVoiceTrigger = pendingVoiceTrigger.value,
                    onVoiceTriggerHandled = { pendingVoiceTrigger.value = false }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setAppForegroundState(true)
    }

    override fun onStop() {
        viewModel.setAppForegroundState(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(VesperAssistActivity.EXTRA_START_VOICE_DIRECT, false) == true) {
            intent.removeExtra(VesperAssistActivity.EXTRA_START_VOICE_DIRECT)
            pendingVoiceTrigger.value = true
        }
        val pendingBg = com.vesper.assistant.core.phone_control.PendingBackgroundCommandStore
            .extractFromIntent(this, intent)
        if (com.vesper.assistant.core.phone_control.PendingBackgroundCommandStore.shouldConsume(pendingBg) && pendingBg != null) {
            com.vesper.assistant.core.phone_control.PendingBackgroundCommandStore.markConsumed(this, pendingBg.id)
            intent?.removeExtra(com.vesper.assistant.core.phone_control.PendingBackgroundCommandStore.EXTRA_PENDING_COMMAND_ID)
            intent?.removeExtra(com.vesper.assistant.core.phone_control.PendingBackgroundCommandStore.EXTRA_ORIGINAL_COMMAND)
            viewModel.executePendingBackgroundCommand(pendingBg)
        }
    }
}

@Composable
private fun VesperApp(
    viewModel: VesperViewModel,
    pendingVoiceTrigger: Boolean = false,
    onVoiceTriggerHandled: () -> Unit = {}
) {
    val context = LocalContext.current

    val currentScreen by viewModel.currentScreen.collectAsStateWithLifecycle()
    val isMenuOpen by viewModel.isMenuOpen.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val customPersonas by viewModel.customPersonas.collectAsStateWithLifecycle()
    val protectedPackages by viewModel.protectedPackages.collectAsStateWithLifecycle()
    val shieldApps by viewModel.shieldApps.collectAsStateWithLifecycle()
    val dailyUsage by viewModel.dailyUsage.collectAsStateWithLifecycle()
    val licenseState by viewModel.licenseState.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val inputText by viewModel.inputText.collectAsStateWithLifecycle()
    val pendingAttachment by viewModel.pendingAttachment.collectAsStateWithLifecycle()
    val isChatStreaming by viewModel.isChatStreaming.collectAsStateWithLifecycle()

    val callState by viewModel.callState.collectAsStateWithLifecycle()
    val inputAmplitude by viewModel.inputAmplitude.collectAsStateWithLifecycle()
    val outputAmplitude by viewModel.outputAmplitude.collectAsStateWithLifecycle()
    val isMuted by viewModel.isMuted.collectAsStateWithLifecycle()
    val bargeInPulse by viewModel.bargeInPulse.collectAsStateWithLifecycle()
    val previewState by viewModel.previewState.collectAsStateWithLifecycle()

    val isDetectingModels by viewModel.isDetectingModels.collectAsStateWithLifecycle()
    val isTestingConnection by viewModel.isTestingConnection.collectAsStateWithLifecycle()
    val providerStatusMessage by viewModel.providerStatusMessage.collectAsStateWithLifecycle()
    val providerStatusIsError by viewModel.providerStatusIsError.collectAsStateWithLifecycle()
    val editingProfile by viewModel.editingProfile.collectAsStateWithLifecycle()
    val editingApiKey by viewModel.editingApiKey.collectAsStateWithLifecycle()
    val formResetToken by viewModel.formResetToken.collectAsStateWithLifecycle()
    val cooldownSeconds by viewModel.cooldownSecondsByProvider.collectAsStateWithLifecycle()
    val chatFailoverNotice by viewModel.chatFailoverNotice.collectAsStateWithLifecycle()
    val voiceFailoverNotice by viewModel.voiceFailoverNotice.collectAsStateWithLifecycle()
    val voiceToolsWarning by viewModel.voiceToolsWarning.collectAsStateWithLifecycle()
    val permissionsSummary by viewModel.permissionsSummary.collectAsStateWithLifecycle()
    val showPermissionsShortcut by viewModel.showPermissionsShortcut.collectAsStateWithLifecycle()
    val pendingConfirmation by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val pendingHandover by viewModel.pendingHandover.collectAsStateWithLifecycle()
    val diagnosticsSnapshot by viewModel.diagnosticsSnapshot.collectAsStateWithLifecycle()
    val latestCrashReport by viewModel.latestCrashReport.collectAsStateWithLifecycle()

    val showBackupDialog by viewModel.showBackupDialog.collectAsStateWithLifecycle()
    val backupStatusMessage by viewModel.backupStatusMessage.collectAsStateWithLifecycle()
    val backupStatusIsError by viewModel.backupStatusIsError.collectAsStateWithLifecycle()

    val licenseStatusMessage by viewModel.licenseStatusMessage.collectAsStateWithLifecycle()
    val licenseStatusIsError by viewModel.licenseStatusIsError.collectAsStateWithLifecycle()
    val isActivatingLicense by viewModel.isActivatingLicense.collectAsStateWithLifecycle()

    val availableUpdate by viewModel.availableUpdate.collectAsStateWithLifecycle()
    val isDownloadingUpdate by viewModel.isDownloadingUpdate.collectAsStateWithLifecycle()
    val updateProgress by viewModel.updateProgress.collectAsStateWithLifecycle()
    val updateErrorMessage by viewModel.updateErrorMessage.collectAsStateWithLifecycle()

    var pendingBackupPassword by remember { mutableStateOf("") }
    var pendingBackupIncludeKeys by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startActiveVoiceSession()
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.attachDocument(uri)
        }
    }

    val backupExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackupToUri(uri, pendingBackupPassword, pendingBackupIncludeKeys)
        }
    }

    val backupImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importBackupFromUri(uri, pendingBackupPassword)
        }
    }

    val requestVoiceStart: () -> Unit = {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            viewModel.startActiveVoiceSession()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(pendingVoiceTrigger) {
        if (pendingVoiceTrigger) {
            onVoiceTriggerHandled()
            if (currentScreen == VesperScreen.Onboarding) {
                viewModel.completeOnboarding()
            }
            requestVoiceStart()
        }
    }

    val openAttachmentPicker: () -> Unit = {
        documentPickerLauncher.launch(arrayOf("image/*", "text/*", "application/pdf"))
    }

    BackHandler(enabled = isMenuOpen || (currentScreen != VesperScreen.Home && currentScreen != VesperScreen.Onboarding)) {
        if (isMenuOpen) {
            viewModel.setMenuOpen(false)
        } else if (currentScreen == VesperScreen.Chat) {
            viewModel.newChat()
        } else {
            viewModel.navigateBack()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = currentScreen,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(150)) },
            label = "vesper_screen"
        ) { screen ->
            when (screen) {
                VesperScreen.Onboarding -> OnboardingScreen(
                    config = config,
                    permissionsSummary = permissionsSummary,
                    previewState = previewState,
                    onOpenAiProvider = { viewModel.openAiProvider(fromOnboarding = true) },
                    onSelectVoice = viewModel::selectVoice,
                    onPreviewVoice = viewModel::previewVoice,
                    onStopPreview = viewModel::stopPreview,
                    onSelectExecutionMode = viewModel::setExecutionMode,
                    onOpenPermissions = viewModel::openPermissions,
                    onComplete = viewModel::completeOnboarding
                )

                VesperScreen.Home -> HomeScreen(
                    inputText = inputText,
                    onInputChange = viewModel::updateInputText,
                    attachment = pendingAttachment,
                    onAttachClick = openAttachmentPicker,
                    onRemoveAttachment = viewModel::clearAttachment,
                    onOpenMenu = { viewModel.setMenuOpen(true) },
                    onOpenAiHub = viewModel::openSettings,
                    onStartVoice = requestVoiceStart,
                    onSendMessage = viewModel::sendMessage,
                    executionMode = config.executionMode,
                    onToggleExecutionMode = viewModel::toggleExecutionMode
                )

                VesperScreen.Chat -> ChatView(
                    messages = messages,
                    inputText = inputText,
                    isStreaming = isChatStreaming,
                    onInputChange = viewModel::updateInputText,
                    attachment = pendingAttachment,
                    onAttachClick = openAttachmentPicker,
                    onRemoveAttachment = viewModel::clearAttachment,
                    onOpenMenu = { viewModel.setMenuOpen(true) },
                    onOpenAiHub = viewModel::openSettings,
                    onStartVoice = requestVoiceStart,
                    onSendMessage = viewModel::sendMessage,
                    onRetryMessage = viewModel::retryLastMessage,
                    failoverNotice = chatFailoverNotice,
                    showPermissionsShortcut = showPermissionsShortcut,
                    onOpenPermissions = viewModel::openPermissions,
                    executionMode = config.executionMode,
                    onToggleExecutionMode = viewModel::toggleExecutionMode
                )

                VesperScreen.ActiveVoice -> ActiveVoiceScreen(
                    callState = callState,
                    inputAmplitude = inputAmplitude,
                    outputAmplitude = outputAmplitude,
                    isMuted = isMuted,
                    bargeInPulse = bargeInPulse,
                    outputVolume = config.outputVolume,
                    speechSpeed = config.speechSpeed,
                    onToggleMute = viewModel::toggleMute,
                    onVoiceOff = viewModel::endActiveVoiceSession,
                    onRetry = requestVoiceStart,
                    onVolumeChange = viewModel::setOutputVolume,
                    onSpeedChange = viewModel::setSpeechSpeed,
                    failoverNotice = voiceFailoverNotice,
                    toolsWarning = voiceToolsWarning,
                    executionMode = config.executionMode,
                    onToggleExecutionMode = viewModel::toggleExecutionMode
                )

                VesperScreen.Settings -> SettingsScreen(
                    memoryCount = memories.size,
                    memoryEnabled = config.memoryEnabled,
                    licenseLabel = licenseState.tier.displayLabel,
                    appVersionName = BuildConfig.VERSION_NAME,
                    onOpenAiHub = viewModel::openAiHub,
                    onOpenCustomApp = viewModel::openCustomApp,
                    onOpenMemory = viewModel::openMemory,
                    onOpenBackupRestore = viewModel::openBackupDialog,
                    onOpenLicense = viewModel::openLicense,
                    onCheckForUpdates = viewModel::checkForUpdates,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.CustomApp -> CustomAppScreen(
                    permissionsSummary = permissionsSummary,
                    diagnostics = diagnosticsSnapshot,
                    latestCrashReport = latestCrashReport,
                    executionMode = config.executionMode,
                    protectedAppsCount = protectedPackages.size,
                    floatingTriggerEnabled = config.floatingTriggerEnabled,
                    soundCuesEnabled = config.soundCuesEnabled,
                    onSelectExecutionMode = viewModel::setExecutionMode,
                    onOpenPrivacyShield = viewModel::openPrivacyShield,
                    onToggleFloatingTrigger = viewModel::setFloatingTriggerEnabled,
                    onToggleSoundCues = viewModel::setSoundCuesEnabled,
                    onRefreshDiagnostics = viewModel::refreshDiagnostics,
                    onOpenPermissions = viewModel::openPermissions,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.Permissions -> PermissionsScreen(
                    summary = permissionsSummary,
                    onRefresh = viewModel::refreshPermissions,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.PrivacyShield -> PrivacyShieldScreen(
                    apps = shieldApps,
                    protectedPackages = protectedPackages,
                    onRefreshApps = viewModel::refreshShieldApps,
                    onToggleApp = viewModel::toggleProtectedApp,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.Memory -> MemoryScreen(
                    memories = memories,
                    memoryEnabled = config.memoryEnabled,
                    onToggleMemoryEnabled = viewModel::setMemoryEnabled,
                    onAddMemory = viewModel::addMemory,
                    onEditMemory = viewModel::editMemory,
                    onDeleteMemory = viewModel::deleteMemory,
                    onClearAll = viewModel::clearAllMemories,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.PersonaBuilder -> PersonaBuilderScreen(
                    customPersonas = customPersonas,
                    onSavePersona = viewModel::saveCustomPersona,
                    onDeletePersona = viewModel::deleteCustomPersona,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.License -> LicenseScreen(
                    licenseState = licenseState,
                    statusMessage = licenseStatusMessage,
                    statusIsError = licenseStatusIsError,
                    isActivating = isActivatingLicense,
                    deviceFingerprint = viewModel.licenseManager.deviceFingerprintHash(),
                    onActivate = viewModel::activateLicense,
                    onDeactivate = viewModel::deactivateLicense,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.AiHub -> AiHubScreen(
                    usage = dailyUsage,
                    visionDailyCap = config.visionDailyCap,
                    onSelectVisionCap = viewModel::setVisionDailyCap,
                    onOpenAiProvider = { viewModel.openAiProvider(fromOnboarding = false) },
                    onOpenVoiceStudio = viewModel::openVoiceStudio,
                    onOpenPersonas = viewModel::openPersonaBuilder,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.AiProvider -> AiProviderScreen(
                    config = config,
                    editingProfile = editingProfile,
                    editingApiKey = editingApiKey,
                    formResetToken = formResetToken,
                    cooldownSecondsByProvider = cooldownSeconds,
                    isDetectingModels = isDetectingModels,
                    isTestingConnection = isTestingConnection,
                    statusMessage = providerStatusMessage,
                    statusIsError = providerStatusIsError,
                    onDetectModels = viewModel::detectModels,
                    onSaveDirectProvider = viewModel::saveDirectProvider,
                    onDiscoverCustomModels = viewModel::discoverCustomModels,
                    onTestCustomConnection = viewModel::testCustomConnection,
                    onSaveCustomProvider = viewModel::saveCustomProvider,
                    onStartEditProvider = viewModel::startEditProvider,
                    onCancelEdit = viewModel::cancelEditProvider,
                    onToggleProviderEnabled = viewModel::toggleProviderEnabled,
                    onToggleProviderPin = viewModel::toggleProviderPin,
                    onDeleteProvider = viewModel::deleteProvider,
                    onUndoDeleteProvider = viewModel::undoDeleteProvider,
                    onBack = viewModel::navigateBack
                )

                VesperScreen.VoiceStudio -> VoiceStudioScreen(
                    activeVoiceId = config.selectedVoiceId,
                    previewState = previewState,
                    onSelectVoice = viewModel::selectVoice,
                    onPreviewVoice = viewModel::previewVoice,
                    onStopPreview = viewModel::stopPreview,
                    onBack = viewModel::navigateBack
                )
            }
        }

        if (showBackupDialog) {
            BackupRestoreDialog(
                statusMessage = backupStatusMessage,
                statusIsError = backupStatusIsError,
                onExportClick = { pwd, includeKeys ->
                    pendingBackupPassword = pwd
                    pendingBackupIncludeKeys = includeKeys
                    backupExportLauncher.launch("vesper-backup.vesper")
                },
                onImportClick = { pwd ->
                    pendingBackupPassword = pwd
                    backupImportLauncher.launch(arrayOf("*/*"))
                },
                onDismiss = viewModel::dismissBackupDialog
            )
        }

        availableUpdate?.let { manifest ->
            UpdateDialog(
                manifest = manifest,
                isDownloading = isDownloadingUpdate,
                progress = updateProgress,
                errorMessage = updateErrorMessage,
                onDownloadAndInstall = viewModel::downloadAndInstallUpdate,
                onDismiss = viewModel::dismissUpdateDialog
            )
        }

        // Slide-Out Menu Drawer overlay
        MenuDrawer(
            visible = isMenuOpen,
            sessions = sessions,
            activeSessionId = activeSessionId,
            onDismiss = { viewModel.setMenuOpen(false) },
            onNewChat = viewModel::newChat,
            onOpenSession = viewModel::openSession,
            onToggleSaveSession = viewModel::toggleSaveSession,
            onRenameSession = viewModel::renameSession,
            onDeleteSession = viewModel::deleteSession,
            onDeleteSessions = viewModel::deleteSessions,
            onUndoDeleteSessions = viewModel::undoDeleteSessions
        )

        pendingConfirmation?.let { confirm ->
            AlertDialog(
                onDismissRequest = { viewModel.resolveConfirmation(false) },
                containerColor = SlateSurface,
                title = {
                    Text(
                        text = confirm.title,
                        color = CrispWhite,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Text(
                        text = confirm.detail,
                        color = CoolGrey
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = { viewModel.resolveConfirmation(true) },
                        modifier = Modifier.testTag("safety_confirm_allow_button")
                    ) {
                        Text(
                            text = stringResource(R.string.overlay_action_allow),
                            color = NeonCyan,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { viewModel.resolveConfirmation(false) },
                        modifier = Modifier.testTag("safety_confirm_cancel_button")
                    ) {
                        Text(
                            text = stringResource(R.string.overlay_action_cancel),
                            color = CoolGrey
                        )
                    }
                }
            )
        }

        pendingHandover?.let { handover ->
            AlertDialog(
                onDismissRequest = { viewModel.resolveHandover(false) },
                containerColor = SlateSurface,
                title = {
                    Text(
                        text = handover.title,
                        color = CrispWhite,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Text(
                        text = handover.detail,
                        color = CoolGrey
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = { viewModel.resolveHandover(true) },
                        modifier = Modifier.testTag("handover_resume_button")
                    ) {
                        Text(
                            text = stringResource(R.string.overlay_action_resume),
                            color = NeonCyan,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { viewModel.resolveHandover(false) },
                        modifier = Modifier.testTag("handover_cancel_button")
                    ) {
                        Text(
                            text = stringResource(R.string.overlay_action_cancel),
                            color = CoolGrey
                        )
                    }
                }
            )
        }
    }
}
