package com.tgdrive.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tgdrive.app.data.Kind
import com.tgdrive.app.data.Status
import com.tgdrive.app.data.TransferEntity
import com.tgdrive.app.util.formatSize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersScreen(vm: MainViewModel) {
    val items by vm.transfers.collectAsState()
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("Transfers") },
                actions = { TextButton(onClick = { vm.clearFinished() }) { Text("Clear finished") } },
            )
        },
    ) { padding ->
        if (items.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No uploads or downloads yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.padding(padding)) {
                items(items, key = { it.id }) { t ->
                    TransferRow(t, onCancel = { vm.cancel(t) }, onRetry = { vm.retry(t) })
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun TransferRow(t: TransferEntity, onCancel: () -> Unit, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (t.kind == Kind.UP) "⬆" else "⬇", style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                Text(statusLine(t), style = MaterialTheme.typography.bodySmall, color = statusColor(t))
            }
            when (t.status) {
                Status.QUEUED, Status.RUNNING -> TextButton(onClick = onCancel) { Text("Cancel") }
                Status.FAILED, Status.CANCELLED -> TextButton(onClick = onRetry) { Text("Retry") }
                else -> {}
            }
        }
        if (t.status == Status.RUNNING) {
            if (t.size > 0) {
                LinearProgressIndicator(progress = { (t.done.toFloat() / t.size).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun statusColor(t: TransferEntity) =
    if (t.status == Status.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant

private fun statusLine(t: TransferEntity): String {
    val where = if (t.kind == Kind.UP) "→ " + (t.folderPath.ifEmpty { "Drive" }) else "→ Downloads/TgDrive"
    return when (t.status) {
        Status.QUEUED -> "Waiting · $where" + if (t.auto) " · auto-sync" else ""
        Status.RUNNING -> {
            val pct = if (t.size > 0) " (${(t.done * 100 / t.size).coerceIn(0, 100)}%)" else ""
            "${formatSize(t.done)}" + (if (t.size > 0) " of ${formatSize(t.size)}" else "") + pct
        }
        Status.DONE -> "Done · " + formatSize(t.size.coerceAtLeast(t.done)) + " · $where"
        Status.FAILED -> t.error ?: "Failed"
        Status.CANCELLED -> "Cancelled"
        else -> t.status
    }
}
