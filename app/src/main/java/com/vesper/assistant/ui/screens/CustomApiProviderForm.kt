package com.vesper.assistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.CustomHeader
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.ui.theme.CallRed
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.MutedGrey
import com.vesper.assistant.ui.theme.NavyNavBar
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.StatusGreen
import kotlin.math.roundToInt

/**
 * Slim, compact Custom API / Third-Party provider form.
 * Starts blank for adding new providers, auto-clears immediately after saving/updating,
 * and restores ALL original saved fields when editing an existing Custom API card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomApiProviderForm(
    discoveredModels: List<String>,
    editingProfile: SavedProviderProfile?,
    editingApiKey: String,
    resetToken: Int,
    isDiscoveringModels: Boolean,
    isTestingConnection: Boolean,
    statusMessage: String?,
    statusIsError: Boolean,
    onDiscoverModels: (baseUrl: String, apiKey: String, protocol: CustomApiProtocol, headers: List<CustomHeader>, timeoutSec: Int) -> Unit,
    onTestConnection: (baseUrl: String, apiKey: String, protocol: CustomApiProtocol, modelId: String, headers: List<CustomHeader>, timeoutSec: Int) -> Unit,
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
    ) -> Unit
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf("") }
    var modelId by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(CustomApiProtocol.AUTO_DETECT) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var timeoutSeconds by remember { mutableIntStateOf(AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC) }
    var voiceEndpointOverride by remember { mutableStateOf("") }
    val headers = remember { mutableStateListOf<CustomHeader>() }

    var modelSheetOpen by remember { mutableStateOf(false) }
    var protocolSheetOpen by remember { mutableStateOf(false) }

    // Populate ALL original saved fields on Edit; clear form cleanly on Cancel or after Save/Update
    LaunchedEffect(editingProfile?.id, editingApiKey, resetToken) {
        if (editingProfile != null) {
            apiKey = editingApiKey
            showKey = false
            baseUrl = editingProfile.baseUrl
            modelId = editingProfile.modelId
            protocol = editingProfile.protocol
            timeoutSeconds = editingProfile.timeoutSeconds.coerceIn(
                AppConfig.MIN_CUSTOM_TIMEOUT_SEC,
                AppConfig.MAX_CUSTOM_TIMEOUT_SEC
            )
            voiceEndpointOverride = editingProfile.voiceEndpointOverride
            headers.clear()
            headers.addAll(editingProfile.customHeaders)
            advancedExpanded = editingProfile.customHeaders.isNotEmpty() ||
                editingProfile.voiceEndpointOverride.isNotBlank() ||
                editingProfile.timeoutSeconds != AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC
        } else {
            apiKey = ""
            showKey = false
            baseUrl = ""
            modelId = ""
            protocol = CustomApiProtocol.AUTO_DETECT
            timeoutSeconds = AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC
            voiceEndpointOverride = ""
            headers.clear()
            advancedExpanded = false
        }
    }

    LaunchedEffect(discoveredModels) {
        if (editingProfile == null && discoveredModels.isNotEmpty() && modelId.isBlank()) {
            modelId = discoveredModels.first()
        }
    }

    val isEditing = editingProfile != null
    val canTest = baseUrl.isNotBlank() && !isTestingConnection
    val canSave = baseUrl.isNotBlank() && modelId.isNotBlank()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 1. API Key (Optional)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_api_key),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = CrispWhite
                )
                Text(
                    text = stringResource(R.string.custom_optional),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = CoolGrey
                )
            }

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
                    Icon(
                        imageVector = Icons.Outlined.VpnKey,
                        contentDescription = null,
                        tint = CoolGrey,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (apiKey.isEmpty()) {
                            Text(
                                text = stringResource(R.string.custom_api_key_placeholder),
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
                                .testTag("custom_api_key_input")
                        )
                    }

                    IconButton(
                        onClick = { showKey = !showKey },
                        modifier = Modifier.testTag("custom_toggle_key_visibility")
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
                        modifier = Modifier.testTag("custom_paste_key_button")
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

        // 2. Base URL
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.settings_base_url),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = CrispWhite
            )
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
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = CoolGrey,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (baseUrl.isEmpty()) {
                            Text(
                                text = stringResource(R.string.custom_base_url_placeholder),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                color = MutedGrey,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it.replace("\n", "").replace("\r", "") },
                            singleLine = true,
                            maxLines = 1,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                autoCorrectEnabled = false
                            ),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = CrispWhite,
                                fontSize = 13.sp
                            ),
                            cursorBrush = SolidColor(NeonCyan),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("custom_base_url_input")
                        )
                    }
                }
            }
        }

        // 3. Model ID (dropdown + cyan refresh right, slim 46.dp editable input below)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.custom_model_id),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = CrispWhite
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { modelSheetOpen = true },
                        modifier = Modifier.testTag("custom_model_picker_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.cd_open_model_list),
                            tint = CoolGrey,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            onDiscoverModels(
                                baseUrl,
                                apiKey,
                                protocol,
                                headers.toList(),
                                timeoutSeconds
                            )
                        },
                        enabled = !isDiscoveringModels,
                        modifier = Modifier.testTag("custom_discover_models_button")
                    ) {
                        if (isDiscoveringModels) {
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
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (modelId.isEmpty()) {
                        Text(
                            text = stringResource(R.string.custom_model_id_placeholder),
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            color = MutedGrey,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = modelId,
                        onValueChange = { modelId = it.replace("\n", "").replace("\r", "") },
                        singleLine = true,
                        maxLines = 1,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = CrispWhite,
                            fontSize = 13.sp
                        ),
                        cursorBrush = SolidColor(NeonCyan),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_model_id_input")
                    )
                }
            }
        }

        // 4. API Protocol selector
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.custom_api_protocol),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = CrispWhite
            )
            Surface(
                onClick = { protocolSheetOpen = true },
                shape = RoundedCornerShape(12.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .testTag("custom_protocol_selector")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Layers,
                        contentDescription = null,
                        tint = CoolGrey,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = protocol.label,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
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
        }

        // 5. Collapsible Advanced API Configuration (strictly single-line crisp header)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SlateSurface,
            border = BorderStroke(1.dp, if (advancedExpanded) CyanGlowBorder.copy(alpha = 0.55f) else SlateBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(horizontal = 12.dp)
                        .testTag("custom_advanced_toggle"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        tint = if (advancedExpanded) NeonCyan else CoolGrey,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.custom_advanced_config),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = CrispWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (advancedExpanded) Icons.Rounded.KeyboardArrowUp
                        else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = CoolGrey,
                        modifier = Modifier.size(18.dp)
                    )
                }

                AnimatedVisibility(visible = advancedExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.custom_timeout_label),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = CoolGrey
                                )
                                Text(
                                    text = "${timeoutSeconds}s",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp
                                    ),
                                    color = NeonCyan
                                )
                            }
                            Slider(
                                value = timeoutSeconds.toFloat(),
                                onValueChange = { timeoutSeconds = it.roundToInt().coerceIn(15, 60) },
                                valueRange = 15f..60f,
                                colors = SliderDefaults.colors(
                                    thumbColor = NeonCyan,
                                    activeTrackColor = NeonCyan,
                                    inactiveTrackColor = SlateBorder
                                ),
                                modifier = Modifier.testTag("custom_timeout_slider")
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.custom_voice_override_label),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = CoolGrey
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = NavyNavBar,
                                border = BorderStroke(1.dp, SlateBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (voiceEndpointOverride.isEmpty()) {
                                        Text(
                                            text = "https://api.openai.com/v1",
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                            color = MutedGrey,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = voiceEndpointOverride,
                                        onValueChange = { voiceEndpointOverride = it.replace("\n", "").replace("\r", "") },
                                        singleLine = true,
                                        maxLines = 1,
                                        textStyle = MaterialTheme.typography.bodySmall.copy(
                                            color = CrispWhite,
                                            fontSize = 12.sp
                                        ),
                                        cursorBrush = SolidColor(NeonCyan),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("custom_voice_override_input")
                                    )
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.custom_headers_label),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = CoolGrey
                                )
                                TextButton(
                                    onClick = { headers.add(CustomHeader()) },
                                    modifier = Modifier.testTag("custom_add_header_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = NeonCyan,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = stringResource(R.string.custom_add_header),
                                        color = NeonCyan,
                                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp)
                                    )
                                }
                            }

                            headers.forEachIndexed { index, header ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    HeaderTextField(
                                        value = header.key,
                                        placeholder = "Header",
                                        onValueChange = { headers[index] = header.copy(key = it) },
                                        modifier = Modifier.weight(0.9f)
                                    )
                                    HeaderTextField(
                                        value = header.value,
                                        placeholder = "Value",
                                        onValueChange = { headers[index] = header.copy(value = it) },
                                        modifier = Modifier.weight(1.1f)
                                    )
                                    IconButton(
                                        onClick = { headers.removeAt(index) }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = stringResource(R.string.cd_remove_header),
                                            tint = CoolGrey,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Status / Latency / HTTP Error Banner
        AnimatedVisibility(visible = !statusMessage.isNullOrBlank()) {
            statusMessage?.let { msg ->
                val tint = if (statusIsError) CallRed else StatusGreen
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = tint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, tint.copy(alpha = 0.42f)),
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

        // Slim Bottom Action Row: Test | Save (or Update)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                onClick = {
                    if (canTest) {
                        onTestConnection(
                            baseUrl,
                            apiKey,
                            protocol,
                            modelId,
                            headers.toList(),
                            timeoutSeconds
                        )
                    }
                },
                enabled = canTest,
                shape = RoundedCornerShape(12.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, if (canTest) CyanGlowBorder.copy(alpha = 0.55f) else SlateBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .testTag("custom_test_button")
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (isTestingConnection) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = NeonCyan
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Science,
                            contentDescription = null,
                            tint = if (canTest) CrispWhite else MutedGrey,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.custom_test_button),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        ),
                        color = if (canTest) CrispWhite else MutedGrey
                    )
                }
            }

            Surface(
                onClick = {
                    if (canSave) {
                        onSaveCustomProvider(
                            editingProfile?.id,
                            baseUrl,
                            apiKey,
                            apiKey.isBlank(),
                            modelId,
                            protocol,
                            headers.toList(),
                            timeoutSeconds,
                            voiceEndpointOverride
                        )
                    }
                },
                enabled = canSave,
                shape = RoundedCornerShape(12.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, if (canSave) CyanGlowBorder else SlateBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .testTag("custom_save_button")
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Save,
                        contentDescription = null,
                        tint = if (canSave) CrispWhite else MutedGrey,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (isEditing) R.string.custom_update_button else R.string.custom_save_button
                        ),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        ),
                        color = if (canSave) CrispWhite else MutedGrey
                    )
                }
            }
        }
    }

    // Bottom Sheet: Discovered Model IDs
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
                        text = stringResource(R.string.custom_model_id),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = CrispWhite
                    )
                    Text(
                        text = "${discoveredModels.size} found",
                        style = MaterialTheme.typography.labelMedium,
                        color = CoolGrey
                    )
                }

                if (discoveredModels.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SlateSurface,
                        border = BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.custom_no_models_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = CoolGrey,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .testTag("custom_model_sheet_list"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(discoveredModels, key = { it }) { id ->
                            val isSelected = id == modelId
                            Surface(
                                onClick = {
                                    modelId = id
                                    modelSheetOpen = false
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) CyanGlowWash else SlateSurface,
                                border = BorderStroke(1.dp, if (isSelected) CyanGlowBorder else SlateBorder),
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
                                        text = id,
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
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }

    // Bottom Sheet: API Protocol Picker
    if (protocolSheetOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { protocolSheetOpen = false },
            sheetState = sheetState,
            containerColor = NavyNavBar,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.custom_api_protocol),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = CrispWhite
                )
                CustomApiProtocol.entries.forEach { option ->
                    val isSelected = option == protocol
                    Surface(
                        onClick = {
                            protocol = option
                            protocolSheetOpen = false
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) CyanGlowWash else SlateSurface,
                        border = BorderStroke(1.dp, if (isSelected) CyanGlowBorder else SlateBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("protocol_option_${option.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (isSelected) NeonCyan else CrispWhite
                                )
                                Text(
                                    text = option.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CoolGrey
                                )
                            }
                            if (isSelected) {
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
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun HeaderTextField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = NavyNavBar,
        border = BorderStroke(1.dp, SlateBorder),
        modifier = modifier.height(40.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MutedGrey,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = { onValueChange(it.replace("\n", "").replace("\r", "")) },
                singleLine = true,
                maxLines = 1,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    color = CrispWhite,
                    fontSize = 12.sp
                ),
                cursorBrush = SolidColor(NeonCyan),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
