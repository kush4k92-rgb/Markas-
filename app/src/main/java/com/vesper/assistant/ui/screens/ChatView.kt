package com.vesper.assistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.vesper.assistant.R
import com.vesper.assistant.core.chat_engine.ChatAttachment
import com.vesper.assistant.core.chat_engine.ChatMessage
import com.vesper.assistant.core.chat_engine.ChatRole
import com.vesper.assistant.core.config.ExecutionMode
import com.vesper.assistant.ui.components.DarkGridBackground
import com.vesper.assistant.ui.components.MarkdownText
import com.vesper.assistant.ui.components.UnifiedInputBar
import com.vesper.assistant.ui.components.UnifiedTopBar
import com.vesper.assistant.ui.theme.CallRed
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt
import kotlinx.coroutines.delay

/**
 * Screen 2: Chat Mode.
 * Preserves the exact top header and bottom input bar over the subtle dark grid.
 * Right-aligned slate-blue user bubbles; left-aligned deep navy cyan-bordered AI bubbles with Markdown & Copy.
 */
@Composable
fun ChatView(
    messages: List<ChatMessage>,
    inputText: String,
    isStreaming: Boolean,
    onInputChange: (String) -> Unit,
    attachment: ChatAttachment?,
    onAttachClick: () -> Unit,
    onRemoveAttachment: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenAiHub: () -> Unit,
    onStartVoice: () -> Unit,
    onSendMessage: () -> Unit,
    onRetryMessage: () -> Unit = {},
    failoverNotice: String? = null,
    showPermissionsShortcut: Boolean = false,
    onOpenPermissions: () -> Unit = {},
    executionMode: ExecutionMode = ExecutionMode.FAST,
    onToggleExecutionMode: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val lastTextLen = messages.lastOrNull()?.text?.length ?: 0

    LaunchedEffect(messages.size, lastTextLen) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    DarkGridBackground(modifier = modifier, showAmbientGlow = false) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            UnifiedTopBar(
                onOpenMenu = onOpenMenu,
                onOpenAiHub = onOpenAiHub,
                executionMode = executionMode,
                onToggleExecutionMode = onToggleExecutionMode
            )

            AnimatedVisibility(visible = !failoverNotice.isNullOrBlank()) {
                failoverNotice?.let { notice ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = SlateSurfaceAlt,
                            border = BorderStroke(1.dp, CyanGlowBorder.copy(alpha = 0.7f)),
                            modifier = Modifier.testTag("chat_failover_notice")
                        ) {
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = showPermissionsShortcut) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = onOpenPermissions,
                        shape = RoundedCornerShape(999.dp),
                        color = SlateSurfaceAlt,
                        border = BorderStroke(1.dp, CyanGlowBorder),
                        modifier = Modifier.testTag("chat_open_permissions_shortcut")
                    ) {
                        Text(
                            text = stringResource(R.string.permissions_open_shortcut),
                            style = MaterialTheme.typography.labelMedium,
                            color = NeonCyan,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("chat_message_list"),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(messages, key = { it.id }) { message ->
                    if (message.role == ChatRole.USER) {
                        UserMessageBubble(message = message)
                    } else {
                        AssistantMessageBubble(
                            message = message,
                            onRetry = if (message.isError && !isStreaming) onRetryMessage else null
                        )
                    }
                }
            }

            UnifiedInputBar(
                value = inputText,
                onValueChange = onInputChange,
                attachment = attachment,
                onAttachClick = onAttachClick,
                onRemoveAttachment = onRemoveAttachment,
                onMicClick = onStartVoice,
                onSendClick = onSendMessage,
                enabled = !isStreaming
            )
        }
    }
}

@Composable
private fun UserMessageBubble(message: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp),
            color = SlateSurfaceAlt,
            border = BorderStroke(1.dp, SlateBorder),
            modifier = Modifier.widthIn(max = 290.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!message.attachmentName.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.AttachFile,
                            contentDescription = null,
                            tint = NeonCyan,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = message.attachmentName,
                            style = MaterialTheme.typography.labelMedium,
                            color = NeonCyan
                        )
                    }
                }
                if (message.text.isNotBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = CrispWhite
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantMessageBubble(
    message: ChatMessage,
    onRetry: (() -> Unit)? = null
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember(message.id) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 6.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 18.dp),
            color = SlateSurface,
            border = BorderStroke(
                width = 1.dp,
                color = if (message.isError) CallRed.copy(alpha = 0.55f) else CyanGlowBorder.copy(alpha = 0.55f)
            ),
            modifier = Modifier.widthIn(max = 316.dp)
        ) {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp)
            ) {
                when {
                    message.text.isEmpty() && message.isStreaming -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = NeonCyan
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.call_thinking),
                                style = MaterialTheme.typography.bodyMedium,
                                color = CoolGrey
                            )
                        }
                    }
                    message.isError -> {
                        Text(
                            text = message.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = CallRed,
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                        if (onRetry != null) {
                            TextButton(
                                onClick = onRetry,
                                modifier = Modifier.testTag("retry_chat_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = NeonCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_retry),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = NeonCyan
                                )
                            }
                        }
                    }
                    else -> {
                        MarkdownText(
                            markdown = message.text,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                    }
                }

                if (!message.isStreaming && !message.isError && message.text.isNotBlank()) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(message.text))
                                copied = true
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .align(Alignment.CenterEnd)
                                .testTag("copy_reply_${message.id}")
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.cd_copy_reply),
                                tint = if (copied) NeonCyan else CoolGrey,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
