package com.vesper.assistant.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.sessions.SessionRecord
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanBlueBrush
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.DeleteRed
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NavyNavBar
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt
import kotlinx.coroutines.launch

/**
 * Compact Slide-Out Menu Drawer (Screen 4):
 * - Header: VESPER + close (✕)
 * - Slim "+ New Chat" pill (41.dp height, 12.dp corner radius)
 * - Collapsible "Recent" section with bulk-delete multi-select header
 * - Saved-first chat list with inline Pin/Save, Rename, and Delete + Undo snackbar
 */
@Composable
fun MenuDrawer(
    visible: Boolean,
    sessions: List<SessionRecord>,
    activeSessionId: String?,
    onDismiss: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSession: (SessionRecord) -> Unit,
    onToggleSaveSession: (String) -> Unit,
    onRenameSession: (String, String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onDeleteSessions: (Set<String>) -> Unit,
    onUndoDeleteSessions: () -> Unit
) {
    var recentExpanded by remember { mutableStateOf(true) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var renameTarget by remember { mutableStateOf<SessionRecord?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val context = LocalContext.current
    val undoLabel = stringResource(R.string.action_undo)
    val singleDeletedMsg = stringResource(R.string.chat_deleted_msg)

    // Keep selection clean when drawer closes or sessions change
    LaunchedEffect(visible) {
        if (!visible) {
            multiSelectMode = false
            selectedIds = emptySet()
            renameTarget = null
        }
    }

    LaunchedEffect(sessions) {
        val validIds = sessions.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(validIds)
        if (sessions.isEmpty() && multiSelectMode) {
            multiSelectMode = false
        }
    }

    BackHandler(enabled = visible && multiSelectMode) {
        multiSelectMode = false
        selectedIds = emptySet()
    }

    val savedSessions = remember(sessions) { sessions.filter { it.isSaved } }
    val unsavedSessions = remember(sessions) { sessions.filterNot { it.isSaved } }
    val showSectionLabels = savedSessions.isNotEmpty() && unsavedSessions.isNotEmpty()

    val showUndoSnackbar: (String) -> Unit = { message ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = undoLabel,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                onUndoDeleteSessions()
            }
        }
    }

    val bulkDeletedFormatter: (Int) -> String = { count ->
        context.getString(R.string.chats_deleted_msg, count)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(initialOffsetX = { -it }, animationSpec = tween(260)),
            exit = slideOutHorizontally(targetOffsetX = { -it }, animationSpec = tween(220))
        ) {
            Surface(
                color = NavyNavBar,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.88f)
                    .widthIn(max = 360.dp)
                    .testTag("menu_drawer")
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        // Compact Drawer Header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.brand_wordmark),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 2.0.sp,
                                    fontSize = 18.sp
                                ),
                                color = CrispWhite
                            )
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.testTag("close_menu_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_close),
                                    tint = CoolGrey,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        // Slim "+ New Chat" option (41.dp visual height, 48.dp interactive target)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .height(41.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyanBlueBrush)
                                .clickable(onClick = onNewChat)
                                .testTag("new_chat_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = NavyBackground,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.drawer_new_chat),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    ),
                                    color = NavyBackground
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Tappable "Recent" Header with Expand/Collapse & Bulk-Delete Toggle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { recentExpanded = !recentExpanded }
                                    .padding(horizontal = 4.dp, vertical = 6.dp)
                                    .testTag("recent_section_toggle"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = NeonCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.drawer_recent),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    ),
                                    color = CrispWhite
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = if (recentExpanded) {
                                        Icons.Rounded.KeyboardArrowUp
                                    } else {
                                        Icons.Rounded.KeyboardArrowDown
                                    },
                                    contentDescription = stringResource(R.string.cd_toggle_recent),
                                    tint = CoolGrey,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            if (sessions.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        if (!recentExpanded) recentExpanded = true
                                        if (multiSelectMode) {
                                            multiSelectMode = false
                                            selectedIds = emptySet()
                                        } else {
                                            multiSelectMode = true
                                            selectedIds = emptySet()
                                        }
                                    },
                                    modifier = Modifier.testTag("bulk_select_toggle_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteSweep,
                                        contentDescription = stringResource(R.string.cd_bulk_select),
                                        tint = if (multiSelectMode) NeonCyan else CoolGrey,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        // Multi-Select Action Bar
                        AnimatedVisibility(
                            visible = recentExpanded && multiSelectMode && sessions.isNotEmpty(),
                            enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                            exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
                        ) {
                            val allSelected = selectedIds.size == sessions.size && sessions.isNotEmpty()
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SlateSurfaceAlt,
                                border = BorderStroke(1.dp, SlateBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("bulk_action_bar")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.drawer_selected_count, selectedIds.size),
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp
                                        ),
                                        color = NeonCyan,
                                        maxLines = 1
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TextButton(
                                            onClick = {
                                                selectedIds = if (allSelected) {
                                                    emptySet()
                                                } else {
                                                    sessions.map { it.id }.toSet()
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                            modifier = Modifier.testTag("bulk_select_all_button")
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (allSelected) R.string.drawer_deselect_all
                                                    else R.string.drawer_select_all
                                                ),
                                                fontSize = 11.sp,
                                                color = CrispWhite
                                            )
                                        }
                                        TextButton(
                                            onClick = {
                                                val toDelete = selectedIds
                                                if (toDelete.isNotEmpty()) {
                                                    onDeleteSessions(toDelete)
                                                    val msg = if (toDelete.size == 1) {
                                                        singleDeletedMsg
                                                    } else {
                                                        bulkDeletedFormatter(toDelete.size)
                                                    }
                                                    multiSelectMode = false
                                                    selectedIds = emptySet()
                                                    showUndoSnackbar(msg)
                                                }
                                            },
                                            enabled = selectedIds.isNotEmpty(),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                            colors = ButtonDefaults.textButtonColors(
                                                contentColor = DeleteRed,
                                                disabledContentColor = DeleteRed.copy(alpha = 0.4f)
                                            ),
                                            modifier = Modifier.testTag("bulk_delete_confirm_button")
                                        ) {
                                            Text(
                                                text = stringResource(R.string.action_delete),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        TextButton(
                                            onClick = {
                                                multiSelectMode = false
                                                selectedIds = emptySet()
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                            modifier = Modifier.testTag("bulk_cancel_button")
                                        ) {
                                            Text(
                                                text = stringResource(R.string.action_cancel),
                                                fontSize = 11.sp,
                                                color = CoolGrey
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Expandable Recent Chats List
                        AnimatedVisibility(
                            visible = recentExpanded,
                            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            if (sessions.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = SlateSurface,
                                    border = BorderStroke(1.dp, SlateBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.drawer_empty_recent),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = CoolGrey,
                                        modifier = Modifier.padding(14.dp)
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = 2.dp, bottom = 68.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (showSectionLabels) {
                                        item(key = "section_saved_label") {
                                            DrawerSectionLabel(
                                                text = stringResource(R.string.drawer_saved),
                                                color = NeonCyan
                                            )
                                        }
                                    }

                                    items(savedSessions, key = { it.id }) { session ->
                                        SlimChatRow(
                                            session = session,
                                            isActive = session.id == activeSessionId,
                                            multiSelectMode = multiSelectMode,
                                            isSelected = session.id in selectedIds,
                                            onClick = {
                                                if (multiSelectMode) {
                                                    selectedIds = if (session.id in selectedIds) {
                                                        selectedIds - session.id
                                                    } else {
                                                        selectedIds + session.id
                                                    }
                                                } else {
                                                    onOpenSession(session)
                                                }
                                            },
                                            onLongClick = {
                                                if (!multiSelectMode) {
                                                    multiSelectMode = true
                                                    selectedIds = setOf(session.id)
                                                }
                                            },
                                            onToggleSave = { onToggleSaveSession(session.id) },
                                            onRename = { renameTarget = session },
                                            onDelete = {
                                                onDeleteSession(session.id)
                                                showUndoSnackbar(singleDeletedMsg)
                                            }
                                        )
                                    }

                                    if (showSectionLabels) {
                                        item(key = "section_all_divider") {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(top = 4.dp, bottom = 2.dp)
                                            ) {
                                                HorizontalDivider(thickness = 1.dp, color = SlateBorder)
                                                Spacer(modifier = Modifier.height(6.dp))
                                                DrawerSectionLabel(
                                                    text = stringResource(R.string.drawer_all),
                                                    color = CoolGrey
                                                )
                                            }
                                        }
                                    }

                                    items(unsavedSessions, key = { it.id }) { session ->
                                        SlimChatRow(
                                            session = session,
                                            isActive = session.id == activeSessionId,
                                            multiSelectMode = multiSelectMode,
                                            isSelected = session.id in selectedIds,
                                            onClick = {
                                                if (multiSelectMode) {
                                                    selectedIds = if (session.id in selectedIds) {
                                                        selectedIds - session.id
                                                    } else {
                                                        selectedIds + session.id
                                                    }
                                                } else {
                                                    onOpenSession(session)
                                                }
                                            },
                                            onLongClick = {
                                                if (!multiSelectMode) {
                                                    multiSelectMode = true
                                                    selectedIds = setOf(session.id)
                                                }
                                            },
                                            onToggleSave = { onToggleSaveSession(session.id) },
                                            onRename = { renameTarget = session },
                                            onDelete = {
                                                onDeleteSession(session.id)
                                                showUndoSnackbar(singleDeletedMsg)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) { data ->
                        Snackbar(
                            containerColor = SlateSurfaceAlt,
                            contentColor = CrispWhite,
                            actionColor = NeonCyan,
                            shape = RoundedCornerShape(12.dp),
                            snackbarData = data
                        )
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        RenameChatDialog(
            currentTitle = target.title,
            onDismiss = { renameTarget = null },
            onSave = { newTitle ->
                onRenameSession(target.id, newTitle)
                renameTarget = null
            }
        )
    }
}

@Composable
private fun DrawerSectionLabel(
    text: String,
    color: Color
) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
            letterSpacing = 1.0.sp
        ),
        color = color,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SlimChatRow(
    session: SessionRecord,
    isActive: Boolean,
    multiSelectMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSave: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val borderColor = when {
        multiSelectMode && isSelected -> CyanGlowBorder
        isActive -> CyanGlowBorder
        session.isSaved -> NeonCyan.copy(alpha = 0.28f)
        else -> SlateBorder
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isActive || isSelected) SlateSurfaceAlt else SlateSurface,
        border = BorderStroke(width = 1.dp, color = borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .testTag("drawer_session_${session.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = if (multiSelectMode) 2.dp else 12.dp,
                    end = if (multiSelectMode) 12.dp else 0.dp,
                    top = 2.dp,
                    bottom = 2.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (multiSelectMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onClick() },
                    colors = CheckboxDefaults.colors(
                        checkedColor = NeonCyan,
                        uncheckedColor = CoolGrey,
                        checkmarkColor = NavyBackground
                    ),
                    modifier = Modifier.testTag("select_session_${session.id}")
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (session.isSaved) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(NeonCyan)
                        )
                    }
                    Text(
                        text = session.title,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isActive || session.isSaved) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 13.sp
                        ),
                        color = if (isActive) NeonCyan else CrispWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = SessionRecord.formatDateTime(session.timestampMs),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = CoolGrey,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!multiSelectMode) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End
                ) {
                    IconButton(
                        onClick = onToggleSave,
                        modifier = Modifier.testTag("save_session_${session.id}")
                    ) {
                        Icon(
                            imageVector = if (session.isSaved) {
                                Icons.Rounded.Bookmark
                            } else {
                                Icons.Outlined.BookmarkBorder
                            },
                            contentDescription = stringResource(R.string.cd_save_chat),
                            tint = if (session.isSaved) NeonCyan else CoolGrey,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    IconButton(
                        onClick = onRename,
                        modifier = Modifier.testTag("rename_session_${session.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.cd_rename_chat),
                            tint = CoolGrey.copy(alpha = 0.9f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_session_${session.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.cd_delete_chat),
                            tint = DeleteRed,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameChatDialog(
    currentTitle: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var draftTitle by remember(currentTitle) { mutableStateOf(currentTitle) }
    val canSave = draftTitle.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = {
            Text(
                text = stringResource(R.string.rename_chat_title),
                color = CrispWhite,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            )
        },
        text = {
            OutlinedTextField(
                value = draftTitle,
                onValueChange = { draftTitle = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.rename_chat_placeholder),
                        color = CoolGrey
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NeonCyan,
                    unfocusedBorderColor = SlateBorder,
                    focusedTextColor = CrispWhite,
                    unfocusedTextColor = CrispWhite,
                    cursorColor = NeonCyan,
                    focusedContainerColor = NavyBackground,
                    unfocusedContainerColor = NavyBackground
                ),
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { if (canSave) onSave(draftTitle.trim()) }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rename_chat_input")
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (canSave) onSave(draftTitle.trim()) },
                enabled = canSave,
                modifier = Modifier.testTag("rename_chat_save_button")
            ) {
                Text(
                    text = stringResource(R.string.action_save),
                    color = if (canSave) NeonCyan else CoolGrey.copy(alpha = 0.4f),
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("rename_chat_cancel_button")
            ) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    color = CoolGrey
                )
            }
        }
    )
}
