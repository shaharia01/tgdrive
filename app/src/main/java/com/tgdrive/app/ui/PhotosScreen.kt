package com.tgdrive.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tgdrive.app.data.BackupBucketEntity
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private sealed interface Row2 {
    data class Header(val key: String, val label: String) : Row2
    data class Cell(val entry: GridEntry) : Row2
}

private fun dayOf(ms: Long): Long {
    val c = Calendar.getInstance()
    c.timeInMillis = ms
    return c.get(Calendar.YEAR) * 1000L + c.get(Calendar.DAY_OF_YEAR)
}

private fun dayLabel(ms: Long): String {
    val day = dayOf(ms)
    val now = System.currentTimeMillis()
    return when (day) {
        dayOf(now) -> "Today"
        dayOf(now - 24L * 3600 * 1000) -> "Yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
    }
}

/** Entries grouped under a heading per day, as a flat list the grid can show. */
private fun groupByDay(entries: List<GridEntry>): List<Row2> {
    val out = ArrayList<Row2>(entries.size + 64)
    var current = Long.MIN_VALUE
    for (e in entries) {
        val d = dayOf(e.dateMs)
        if (d != current) {
            current = d
            out.add(Row2.Header("h:$d", dayLabel(e.dateMs)))
        }
        out.add(Row2.Cell(e))
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotosScreen(vm: MainViewModel) {
    val access by vm.mediaAccess.collectAsState()
    val entries by vm.gridEntries.collectAsState()
    val configured by vm.backupConfigured.collectAsState()
    val autoSync by vm.autoSync.collectAsState()
    val wifiOnly by vm.wifiOnly.collectAsState()
    val status by vm.backupStatus.collectAsState()
    val buckets by vm.buckets.collectAsState()
    val counts by vm.bucketCounts.collectAsState()

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.onMediaPermissionResult()
    }

    LaunchedEffect(access) {
        if (access) {
            vm.loadMedia()
            while (true) {
                delay(5000)
                vm.refreshBackupStatus()
            }
        }
    }

    if (!access) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("☁", style = MaterialTheme.typography.displayLarge)
            Text("Back up your photos & videos", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Text(
                "Allow TgDrive to see your gallery. Your photos and videos are saved to your own private Telegram " +
                    "storage as full-quality originals, automatically, whenever you're on Wi-Fi.",
                modifier = Modifier.padding(vertical = 16.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = { permission.launch(com.tgdrive.app.util.Media.permissions()) }) { Text("Allow access to photos") }
        }
        return
    }

    val rows = remember(entries) { groupByDay(entries) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { TopAppBar(title = { Text("Photos") }) },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            modifier = Modifier.padding(padding).fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "status", span = { GridItemSpan(maxLineSpan) }) {
                Card(Modifier.fillMaxWidth().padding(12.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!configured) {
                            Text("Choose what to back up", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Pick the gallery folders to save to Telegram. New photos and videos in them are uploaded " +
                                    "automatically" + if (wifiOnly) ", on Wi-Fi only." else ".",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            BackupFolders(buckets, counts, vm::setBucketEnabled, vm::setAllBuckets)
                            Button(onClick = { vm.startBackup() }, modifier = Modifier.fillMaxWidth()) { Text("Start backup") }
                        } else if (!autoSync) {
                            Text("Backup is off", style = MaterialTheme.typography.titleMedium)
                            Button(onClick = { vm.setAutoSync(true) }) { Text("Turn on backup") }
                        } else {
                            Text(
                                if (status.total == 0) "Backup is on"
                                else if (status.done >= status.total) "All ${status.total} photos & videos backed up"
                                else "Backed up ${status.done} of ${status.total}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (status.total > 0 && status.done < status.total) {
                                LinearProgressIndicator(
                                    progress = { status.done.toFloat() / status.total },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Text(
                                if (wifiOnly) "Waits for Wi-Fi. Folders can be changed in Settings." else "Uses any connection. Folders can be changed in Settings.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (rows.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "No photos or videos yet.",
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(
                rows,
                key = { if (it is Row2.Header) it.key else (it as Row2.Cell).entry.key },
                span = { if (it is Row2.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { if (it is Row2.Header) "header" else "cell" },
            ) { row ->
                when (row) {
                    is Row2.Header -> Text(
                        row.label,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 14.dp, bottom = 6.dp),
                    )
                    is Row2.Cell -> PhotoCell(row.entry, vm)
                }
            }
        }
    }
}

@Composable
private fun PhotoCell(entry: GridEntry, vm: MainViewModel) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, entry.key) {
        value = entry.local?.let { Thumbs.local(context, it.uri) }
            ?: entry.cloud?.let { vm.cloudThumb(it) }
    }
    Box(
        Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable {
                val local = entry.local
                if (local != null) vm.openLocal(local) else entry.cloud?.let { vm.openFile(it) }
            },
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(bitmap = bmp, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else if (entry.cloud != null) {
            Text(if (entry.isVideo) "🎞" else "🖼", style = MaterialTheme.typography.headlineSmall)
        }
        if (entry.isVideo) {
            Badge("▶", Alignment.BottomStart)
        }
        if (entry.local == null) {
            Badge("☁", Alignment.TopEnd)        // only in Telegram
        } else if (entry.backedUp) {
            Badge("✓", Alignment.BottomEnd)     // on the phone and safely backed up
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Badge(text: String, align: Alignment) {
    Box(
        Modifier
            .align(align)
            .padding(4.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.5f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(text, color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

/** Switches for the gallery folders (Camera, Screenshots, WhatsApp Images, ...). */
@Composable
fun BackupFolders(
    buckets: List<BackupBucketEntity>,
    counts: Map<Long, Int>,
    onToggle: (Long, Boolean) -> Unit,
    onAll: (Boolean) -> Unit,
) {
    val visible = buckets.filter { (counts[it.bucketId] ?: 0) > 0 }
    if (visible.isEmpty()) {
        Text("No gallery folders found yet.", style = MaterialTheme.typography.bodySmall)
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { onAll(true) }) { Text("Select all") }
        TextButton(onClick = { onAll(false) }) { Text("None") }
    }
    for (b in visible) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(b.name, style = MaterialTheme.typography.bodyLarge)
                Text("${counts[b.bucketId] ?: 0} items", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = b.enabled, onCheckedChange = { onToggle(b.bucketId, it) })
        }
    }
}
