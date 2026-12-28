package com.vesper.assistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.CustomHeader
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.personas.PersonaManager
import com.vesper.assistant.ui.theme.CallRed
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanBlueBrush
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.MutedGrey
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NavyNavBar
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt
import com.vesper.assistant.ui.theme.StatusGreen
import kotlinx.coroutines.launch

/**
 * Slim, compact AI Provider / Add Provider screen supporting:
 * - Multiple saved Direct API & Custom API providers
 * - Auto-clear form immediately on Save / Update
 * - Full original Edit flow (restores original tab, decrypted API Key, Base URL, Model ID, Protocol, Persona & Advanced config)
 * - Compact Saved Providers list with green Priority badges, Cyan enable switches, Pin/Edit/Delete + Undo Snackbar
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiProviderScreen(
    config: AppConfig,
    editingProfile: SavedProviderProfile?,
    editingApiKey: String,
    formResetToken: Int,
    cooldownSecondsByProvider: Map<String, Int>,
    isDetectingModels: Boolean,
    isTestingConnection: Boolean,
    statusMessage: String?,
    statusIsError: Boolean,
    onDetectModels: (ApiMode, VoiceProvider, String, String) -> Unit,
    onSaveDirectProvider: (editingId: String?, VoiceProvider, String, String, String) -> Unit,
    onDiscoverCustomModels: (String, String, CustomApiProtocol, List<CustomHeader>, Int) -> Unit,
    onTestCustomConnection: (String, String, CustomApiProtocol, String, List<CustomHeader>, Int) -> Unit,
    onSaveCustomProvider: (
        editingId: String?,
        baseUrl: String,
        apiKey: String,
        clearKeyIfBlank: Boolean,
        modelId: String,
        protocol: CustomApiProtocol,
        headers: List<CustomHeader>,
        timeoutSec: Int,
        voiceEndpointOverride: String
    ) -> Unit,
    onStartEditProvider: (SavedProviderProfile) -> Unit,
    onCancelEdit: () -> Unit,
    onToggleProviderEnabled: (String) -> Unit,
    onToggleProviderPin: (String) -> Unit,
    onDeleteProvider: (SavedProviderProfile) -> Unit,
    onUndoDeleteProvider: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val scrollState = rememberScrollState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var apiMode by remember { mutableStateOf(ApiMode.DIRECT) }
    var provider by remember { mutableStateOf(VoiceProvider.GOOGLE_GEMINI) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var selectedModel by remember { mutableStateOf(VoiceProvider.GOOGLE_GEMINI.defaultModel) }
    var selectedPersonaId by remember { mutableStateOf(PersonaManager.defaultPersona.id) }

    var providerMenuOpen by remember { mutableStateOf(false) }
    var modelSheetOpen by remember { mutableStateOf(false) }
    var personaMenuOpen by remember { mutableStateOf(false) }

    // Switch tab and populate ALL original Direct fields on Edit; clear back to blank on Cancel / Save
    LaunchedEffect(editingProfile?.id, editingApiKey, formResetToken) {
        if (editingProfile != null) {
            apiMode = editingProfile.apiMode
            if (editingProfile.apiMode == ApiMode.DIRECT) {
                provider = editingProfile.directProvider
                apiKey = editingApiKey
                showKey = false
                selectedModel = editingProfile.modelId.ifBlank { editingProfile.directProvider.defaultModel }
                selectedPersonaId = editingProfile.personaId
            }
            scrollState.animateScrollTo(0)
        } else {
            apiKey = ""
            showKey = false
            provider = VoiceProvider.GOOGLE_GEMINI
            selectedModel = VoiceProvider.GOOGLE_GEMINI.defaultModel
            selectedPersonaId = PersonaManager.defaultPersona.id
        }
    }

    val availableModels = remember(provider, config.provider, config.detectedModels, selectedModel) {
        val fetched = if (config.provider == provider) config.detectedModels else emptyList()
        if (fetched.isNotEmpty()) {
            (listOf(selectedModel).filter { it.isNotBlank() && it in fetched } + fetched).distinct()
        } else {
            (provider.defaultModels + selectedModel).filter { it.isNotBlank() }.distinct()
        }
    }

    val activePersona = remember(selectedPersonaId) { PersonaManager.findById(selectedPersonaId) }
    val isEditingDirect = editingProfile?.apiMode == ApiMode.DIRECT
    val isEditingAny = editingProfile != null
    val deletedLabelFormat = stringResource(R.string.provider_deleted_msg)
    val undoLabel = stringResource(R.string.action_undo)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(NavyBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("ai_provider_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = CrispWhite
                    )
                }
                Text(
                    text = stringResource(
                        if (apiMode == ApiMode.CUSTOM) R.string.add_provider_title else R.string.ai_provider_title
                    ),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp
                    ),
                    color = CrispWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Slim Segmented Pill Toggle: Direct API | Custom API (42.dp height)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SlateSurface,
                    border = BorderStroke(1.dp, SlateBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                ) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        ApiModeSegment(
                            label = stringResource(R.string.settings_direct_api),
                            selected = apiMode == ApiMode.DIRECT,
                            onClick = { if (!isEditingAny || editingProfile.apiMode == ApiMode.DIRECT) apiMode = ApiMode.DIRECT },
                            testTag = "api_mode_direct",
                            modifier = Modifier.weight(1f)
                        )
                        ApiModeSegment(
                            label = stringResource(R.string.settings_custom_api),
                            selected = apiMode == ApiMode.CUSTOM,
                            onClick = { if (!isEditingAny || editingProfile.apiMode == ApiMode.CUSTOM) apiMode = ApiMode.CUSTOM },
                            testTag = "api_mode_custom",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Edit Mode Indicator Pill with Cancel Action
                AnimatedVisibility(visible = editingProfile != null) {
                    editingProfile?.let { editing ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = CyanGlowWash,
                            border = BorderStroke(1.dp, CyanGlowBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("editing_provider_banner")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    tint = NeonCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.editing_provider_label, editing.displayName),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp
                                    ),
                                    color = NeonCyan,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onCancelEdit,
                                    modifier = Modifier.testTag("cancel_edit_provider_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_cancel),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = CrispWhite
                                    )
                                }
                            }
                        }
                    }
                }

                if (apiMode == ApiMode.CUSTOM) {
                    CustomApiProviderForm(
                        discoveredModels = config.customDetectedModels,
                        editingProfile = if (editingProfile?.apiMode == ApiMode.CUSTOM) editingProfile else null,
                        editingApiKey = if (editingProfile?.apiMode == ApiMode.CUSTOM) editingApiKey else "",
                        resetToken = formResetToken,
                        isDiscoveringModels = isDetectingModels,
                        isTestingConnection = isTestingConnection,
                        statusMessage = statusMessage,
                        statusIsError = statusIsError,
                        onDiscoverModels = onDiscoverCustomModels,
                        onTestConnection = onTestCustomConnection,
                        onSaveCustomProvider = onSaveCustomProvider
                    )
                } else {
                    // Slim Compact Direct API Form
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Provider Dropdown
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            CompactFieldLabel(stringResource(R.string.settings_provider))
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Surface(
                                    onClick = { providerMenuOpen = true },
                                    shape = RoundedCornerShape(12.dp),
                                    color = SlateSurface,
                                    border = BorderStroke(1.dp, SlateBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp)
                                        .testTag("provider_dropdown")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            shape = CircleShape,
                                            color = Color.Transparent,
                                            border = BorderStroke(1.5.dp, NeonCyan),
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = provider.badgeLetter,
                                                    style = MaterialTheme.typography.labelLarge.copy(
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 12.sp
                                                    ),
                                                    color = NeonCyan
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = provider.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Medium,
                                                fontSize = 13.sp
                                            ),
                                            color = CrispWhite,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = CoolGrey,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                DropdownMenu(
                                    expanded = providerMenuOpen,
                                    onDismissRequest = { providerMenuOpen = false },
                                    modifier = Modifier.background(SlateSurfaceAlt)
                                ) {
                                    VoiceProvider.entries.forEach { entry ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = entry.displayName,
                                                    color = if (entry == provider) NeonCyan else CrispWhite
                                                )
                                            },
                                            onClick = {
                                                provider = entry
                                                selectedModel = entry.defaultModel
                                                providerMenuOpen = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        // API Key Input (46.dp height, single-line masked + eye + paste)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            CompactFieldLabel(stringResource(R.string.settings_api_key))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = SlateSurface,
                                border = BorderStroke(1.dp, SlateBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(start = 12.dp, end = 0.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier.weight(1f),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (apiKey.isEmpty()) {
                                            Text(
                                                text = provider.keyPlaceholder,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                                color = MutedGrey,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        BasicTextField(
                                            value = apiKey,
                                            onValueChange = { apiKey = it.replace("\n", "").replace("\r", "") },
                                            singleLine = true,
                                            maxLines = 1,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Password,
                                                autoCorrectEnabled = false
                                            ),
                                            visualTransformation = if (showKey) {
                                                VisualTransformation.None
                                            } else {
                                                PasswordVisualTransformation()
                                            },
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                color = CrispWhite,
                                                fontSize = 13.sp
                                            ),
                                            cursorBrush = SolidColor(NeonCyan),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("api_key_input")
                                        )
                                    }

                                    IconButton(
                                        onClick = { showKey = !showKey },
                                        modifier = Modifier.testTag("toggle_api_key_visibility")
                                    ) {
                                        Icon(
                                            imageVector = if (showKey) Icons.Outlined.VisibilityOff
                                            else Icons.Outlined.Visibility,
                                            contentDescription = stringResource(R.string.cd_show_key),
                                            tint = CoolGrey,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }

                                    IconButton(
                                        onClick = {
                                            val pasted = clipboard.getText()?.text?.trim()
                                                ?.replace("\n", "")?.replace("\r", "").orEmpty()
                                            if (pasted.isNotEmpty()) apiKey = pasted
                                        },
                                        modifier = Modifier.testTag("paste_api_key_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentPaste,
                                            contentDescription = stringResource(R.string.cd_paste_key),
                                            tint = CoolGrey,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Model row + Refresh detect button + 46.dp picker
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CompactFieldLabel(stringResource(R.string.settings_model))
                                IconButton(
                                    onClick = { onDetectModels(ApiMode.DIRECT, provider, "", apiKey) },
                                    enabled = !isDetectingModels,
                                    modifier = Modifier.testTag("detect_models_button")
                                ) {
                                    if (isDetectingModels) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = NeonCyan
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = stringResource(R.string.cd_detect_models),
                                            tint = NeonCyan,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }

                            Surface(
                                onClick = { modelSheetOpen = true },
                                shape = RoundedCornerShape(12.dp),
                                color = SlateSurface,
                                border = BorderStroke(1.dp, SlateBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .testTag("model_dropdown")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = selectedModel.ifBlank {
                                            stringResource(R.string.settings_model_placeholder)
                                        },
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                        color = if (selectedModel.isNotBlank()) CrispWhite else CoolGrey,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = CoolGrey,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        // Persona Dropdown (46.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            CompactFieldLabel(stringResource(R.string.settings_persona))
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Surface(
                                    onClick = { personaMenuOpen = true },
                                    shape = RoundedCornerShape(12.dp),
                                    color = SlateSurface,
                                    border = BorderStroke(1.dp, SlateBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp)
                                        .testTag("persona_dropdown")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = activePersona.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Medium,
                                                fontSize = 13.sp
                                            ),
                                            color = CrispWhite,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = CoolGrey,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                DropdownMenu(
                                    expanded = personaMenuOpen,
                                    onDismissRequest = { personaMenuOpen = false },
                                    modifier = Modifier.background(SlateSurfaceAlt)
                                ) {
                                    PersonaManager.personas.forEach { p ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = p.title,
                                                    color = if (p.id == selectedPersonaId) NeonCyan else CrispWhite
                                                )
                                            },
                                            onClick = {
                                                selectedPersonaId = p.id
                                                personaMenuOpen = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        AnimatedVisibility(visible = !statusMessage.isNullOrBlank()) {
                            statusMessage?.let { msg ->
                                val tint = if (statusIsError) CallRed else StatusGreen
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = tint.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, tint.copy(alpha = 0.4f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = tint,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }

                        // Primary Button: Save & Connect / Update Provider (46.dp height)
                        Box(
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .fillMaxWidth()
                                .height(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyanBlueBrush)
                                .clickable {
                                    onSaveDirectProvider(
                                        if (isEditingDirect) editingProfile?.id else null,
                                        provider,
                                        apiKey,
                                        selectedModel,
                                        selectedPersonaId
                                    )
                                }
                                .testTag("save_connect_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(
                                    if (isEditingDirect) R.string.action_update_provider else R.string.settings_save_connect
                                ),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                ),
                                color = NavyBackground
                            )
                        }
                    }
                }

                // Saved Providers Section directly below the form
                SavedProvidersSection(
                    providers = config.savedProviders,
                    editingProviderId = editingProfile?.id,
                    cooldownSecondsByProvider = cooldownSecondsByProvider,
                    onToggleEnabled = onToggleProviderEnabled,
                    onTogglePin = onToggleProviderPin,
                    onEdit = onStartEditProvider,
                    onDelete = { target ->
                        onDeleteProvider(target)
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val result = snackbarHostState.showSnackbar(
                                message = deletedLabelFormat.format(target.displayName),
                                actionLabel = undoLabel,
                                duration = SnackbarDuration.Short
                            )
                            if (result == SnackbarResult.ActionPerformed) {
                                onUndoDeleteProvider()
                            }
                        }
                    }
                )

                Spacer(modifier = Modifier.height(14.dp))
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = SlateSurfaceAlt,
                contentColor = CrispWhite,
                actionColor = NeonCyan,
                shape = RoundedCornerShape(12.dp)
            )
        }
    }

    if (modelSheetOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { modelSheetOpen = false },
            sheetState = sheetState,
            containerColor = NavyNavBar,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_model),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = CrispWhite
                    )
                    Text(
                        text = "${availableModels.size} available",
                        style = MaterialTheme.typography.labelMedium,
                        color = CoolGrey
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .testTag("model_picker_sheet_list"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(availableModels, key = { it }) { modelId ->
                        val isSelected = modelId == selectedModel
                        Surface(
                            onClick = {
                                selectedModel = modelId
                                modelSheetOpen = false
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) CyanGlowWash else SlateSurface,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isSelected) CyanGlowBorder else SlateBorder
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = modelId,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                    ),
                                    color = if (isSelected) NeonCyan else CrispWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSelected) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = NeonCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun ApiModeSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(11.dp))
            .then(if (selected) Modifier.background(CyanBlueBrush) else Modifier)
            .testTag(testTag)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (selected) CrispWhite else CoolGrey,
            maxLines = 1
        )
    }
}

@Composable
private fun CompactFieldLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge.copy(
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        ),
        color = CrispWhite
    )
}
