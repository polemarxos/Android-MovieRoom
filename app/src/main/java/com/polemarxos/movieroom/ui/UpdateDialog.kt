package com.polemarxos.movieroom.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.polemarxos.movieroom.update.Updater

sealed interface UpdateState {
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Updater.Release) : UpdateState
    data class Downloading(val progress: Float) : UpdateState
    data class Failed(val message: String) : UpdateState
}

object UpdateUi {
    var state by mutableStateOf<UpdateState?>(null)
    var onDownload: (Updater.Release) -> Unit = {}
}

@Composable
fun UpdateDialog() {
    val s = UpdateUi.state ?: return
    val close = { UpdateUi.state = null }
    AlertDialog(
        onDismissRequest = { if (s !is UpdateState.Downloading) close() },
        title = { Text(if (s is UpdateState.Available) "MovieRoom ${s.release.version} is out" else "Updates") },
        text = {
            when (s) {
                UpdateState.Checking -> CircularProgressIndicator()
                UpdateState.UpToDate -> Text("You have the newest version.")
                is UpdateState.Available -> Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    Text(s.release.notes.ifBlank { "A new version is ready to install." })
                }
                is UpdateState.Downloading -> Column {
                    Text("Downloading...")
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                }
                is UpdateState.Failed -> Text("The update failed: ${s.message}")
            }
        },
        confirmButton = {
            when (s) {
                is UpdateState.Available -> TextButton(onClick = { UpdateUi.onDownload(s.release) }) { Text("Update") }
                is UpdateState.Downloading -> {}
                else -> TextButton(onClick = close) { Text("Close") }
            }
        },
        dismissButton = { if (s is UpdateState.Available) TextButton(onClick = close) { Text("Later") } },
    )
}
