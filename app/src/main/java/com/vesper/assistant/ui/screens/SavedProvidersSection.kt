package com.vesper.assistant.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.ui.theme.AmberWarning
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.DeleteRed
import com.vesper.assistant.ui.theme.EnabledGreen
import com.vesper.assistant.ui.theme.MutedGrey
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt

/**
 * Slim, compact Saved Providers list rendered directly below the AI Provider form.
 * Each card displays 2 crisp rows:
 * - Top Row: Status dot + Provider Name + optional green Priority pill + compact Neon Cyan Toggle Switch
 * - Bottom Row: Ellipsized Model ID + subtle Direct/Custom tag + Pin / Edit / Delete icon buttons
 */
@Composable
fun SavedProvidersSection(
    providers: List<SavedProviderProfile>,
    editingProviderId: String?,
    cooldownSecondsByProvider: Map<String, Int>,
    onToggleEnabled: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    onEdit: (SavedProviderProfile) -> Unit,
    onDelete: (SavedProviderProfile) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.saved_providers_title),
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                ),
                color = CrispWhite
            )
            if (providers.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SlateSurface,
                    border = BorderStroke(1.dp, SlateBorder)
                ) {
                    Text(
                        text = providers.size.toString(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        ),
                        color = NeonCyan,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }

        if (providers.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.saved_providers_empty),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = CoolGrey,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                )
            }
        } else {
            providers.forEach { profile ->
                SavedProviderCard(
                    profile = profile,
                    isEditing = profile.id == editingProviderId,
                    cooldownRemainingSec = cooldownSecondsByProvider[profile.id] ?: 0,
                    onToggleEnabled = { onToggleEnabled(profile.id) },
                    onTogglePin = { onTogglePin(profile.id) },
                    onEdit = { onEdit(profile) },
                    onDelete = { onDelete(profile) }
                )
            }
        }
    }
}

@Composable
private fun SavedProviderCard(
    profile: SavedProviderProfile,
    isEditing: Boolean,
    cooldownRemainingSec: Int,
    onToggleEnabled: () -> Unit,
    onTogglePin: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val isInCooldown = cooldownRemainingSec > 0
    val dotColor = when {
        !profile.isEnabled -> MutedGrey
        isInCooldown -> AmberWarning
        else -> EnabledGreen
    }

    val borderColor = when {
        isEditing -> CyanGlowBorder
        profile.isPinned && profile.isEnabled -> EnabledGreen.copy(alpha = 0.42f)
        else -> SlateBorder
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SlateSurface,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("saved_provider_card_${profile.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 0.dp)
        ) {
            // Top Row: dot + Name | Priority pill | compact Neon Cyan Toggle Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = profile.displayName,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    ),
                    color = if (profile.isEnabled) CrispWhite else CoolGrey,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (profile.isPinned && profile.priorityRank != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = EnabledGreen.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, EnabledGreen.copy(alpha = 0.65f)),
                        modifier = Modifier.testTag("priority_badge_${profile.id}")
                    ) {
                        Text(
                            text = stringResource(R.string.priority_badge, profile.priorityRank),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.sp
                            ),
                            color = EnabledGreen,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                CompactCyanSwitch(
                    checked = profile.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("toggle_provider_${profile.id}")
                )
            }

            // Bottom Row: Ellipsized Model ID + subtle Direct/Custom tag | Pin, Edit, Delete icons
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 0.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = profile.modelId.ifBlank { profile.directProvider.defaultModel },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = CoolGrey,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = SlateSurfaceAlt,
                        border = BorderStroke(0.5.dp, SlateBorder)
                    ) {
                        Text(
                            text = if (isInCooldown) {
                                ProviderRouter.formatCooldown(cooldownRemainingSec)
                            } else {
                                profile.modeTag
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = if (isInCooldown) AmberWarning else MutedGrey,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onTogglePin,
                        modifier = Modifier.testTag("pin_provider_${profile.id}")
                    ) {
                        Icon(
                            imageVector = if (profile.isPinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                            contentDescription = stringResource(R.string.cd_pin_provider),
                            tint = if (profile.isPinned) NeonCyan else MutedGrey,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("edit_provider_${profile.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.cd_edit_provider),
                            tint = CoolGrey,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_provider_${profile.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.cd_delete_provider),
                            tint = DeleteRed,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Sleek compact pill toggle switch styled in Neon Cyan (#32DFF5) while reserving a 48.dp touch target.
 */
@Composable
private fun CompactCyanSwitch(
    checked: Boolean,
    onCheckedChange: () -> Unit,
    modifier: Modifier = Modifier
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) NeonCyan else SlateSurfaceAlt,
        animationSpec = tween(160),
        label = "switch_track"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 16.dp else 2.dp,
        animationSpec = tween(160),
        label = "switch_thumb"
    )
    val borderColor = if (checked) NeonCyan else SlateBorder

    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Switch,
                onClick = onCheckedChange
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(36.dp)
                .height(20.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = trackColor,
                border = BorderStroke(1.dp, borderColor),
                modifier = Modifier
                    .width(36.dp)
                    .height(20.dp)
            ) {}
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(if (checked) NavyBackground else CoolGrey)
            )
        }
    }
}
