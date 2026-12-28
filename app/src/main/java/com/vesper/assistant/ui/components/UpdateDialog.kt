package com.vesper.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.updater.UpdateManifest
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.DeleteRed
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface

@Composable
fun UpdateDialog(
    manifest: UpdateManifest,
    isDownloading: Boolean,
    progress: Float,
    errorMessage: String?,
    onDownloadAndInstall: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!manifest.isMandatory && !isDownloading) onDismiss() },
        containerColor = SlateSurface,
        title = {
            Text(
                text = "${stringResource(R.string.update_dialog_title)} • v${manifest.versionName}",
                color = CrispWhite,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = manifest.changelog,
                    color = CoolGrey,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                if (isDownloading) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        color = NeonCyan,
                        trackColor = SlateBorder,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (!errorMessage.isNullOrBlank()) {
                    Text(text = errorMessage, color = DeleteRed, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDownloadAndInstall,
                enabled = !isDownloading,
                colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = NavyBackground),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.testTag("update_download_install_button")
            ) {
                Text(
                    text = if (isDownloading) "Downloading..." else stringResource(R.string.update_download_install),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            if (!manifest.isMandatory && !isDownloading) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.update_later), color = CoolGrey)
                }
            }
        }
    )
}
