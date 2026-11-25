package com.raspify.player.ui.downloads

import android.content.res.Resources
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.raspify.player.R

/**
 * A confirmation dialog of the downloads UI ("Rimuovere tutti i download?").
 *
 * @param title the question.
 * @param message what will happen.
 * @param confirmLabel the confirming button ("Rimuovi").
 * @param dismissLabel the cancelling button ("Annulla").
 * @param onConfirm confirmed; the dialog is closed by the caller ([onDismiss] is not called too).
 * @param onDismiss cancelled (button, back or tap outside).
 * @param icon the dialog icon.
 */
@Composable
internal fun DownloadConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    icon: ImageVector = Icons.Rounded.DeleteOutline,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = icon, contentDescription = null) },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}

/**
 * The snackbar text after a download request: "Download di «X» avviato" for one song ([songTitle] given),
 * "Download di N brani avviato" for a list, or the reason it waits (Wi-Fi, network). Null when nothing was queued.
 */
internal fun downloadStartMessage(
    resources: Resources,
    result: DownloadStartResult,
    count: Int,
    songTitle: String? = null,
): String? = when (result) {
    DownloadStartResult.NOTHING -> null
    DownloadStartResult.WAITING_FOR_WIFI -> resources.getString(R.string.downloads_snack_waiting_wifi)
    DownloadStartResult.WAITING_FOR_NETWORK -> resources.getString(R.string.downloads_snack_waiting_network)
    DownloadStartResult.WAITING_FOR_INTERNET -> resources.getString(R.string.downloads_snack_waiting_internet)
    DownloadStartResult.STARTED -> if (songTitle != null) {
        resources.getString(R.string.downloads_snack_song_started, songTitle)
    } else {
        resources.getQuantityString(R.plurals.downloads_snack_list_started, count, count)
    }
}
