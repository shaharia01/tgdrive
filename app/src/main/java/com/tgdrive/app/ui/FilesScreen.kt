package com.tgdrive.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tgdrive.app.data.FileEntity
import com.tgdrive.app.util.FolderPath
import com.tgdrive.app.util.formatDate
import com.tgdrive.app.util.formatSize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val path by vm.path.collectAsState()
    val subFolders by vm.subFolders.collectAsState()
    val files by vm.files.collectAsState()
    val refreshing by vm.refreshing.collectAsState()

    var showNewFolder by remember { mutableStateOf(false) }
    var folderMenu by remember { mutableStateOf<FolderRow?>(null) }
    var renameTarget by remember { mutableStateOf<FolderRow?>(null) }
    var deleteFolderTarget by remember { mutableStateOf<FolderRow?>(null) }
    var fileMenu by remember { mutableStateOf<FileEntity?>(null) }
    var deleteFileTarget by remember { mutableStateOf<FileEntity?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.upload(uris)
    }

    fun openInTelegram(file: FileEntity?) {
        if (!openTelegramLink(context, vm.telegramLink(file))) vm.messages.tryEmit("Telegram isn't installed.")
    }

    BackHandler(enabled = path.isNotEmpty()) { vm.up() }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(if (path.isEmpty()) "My Drive" else FolderPath.leaf(path), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    TextButton(onClick = { vm.refresh() }, enabled = !refreshing) { Text("Refresh") }
                    TextButton(onClick = { showNewFolder = true }) { Text("New folder") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("⬆  Upload") }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            Breadcrumbs(path) { vm.open(it) }
            HorizontalDivider()

            if (subFolders.isEmpty() && files.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (refreshing) "Loading…" else "This folder is empty.\nTap Upload to add files.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                    items(subFolders, key = { "d:" + it.path }) { row ->
                        ListRow(
                            icon = "📁",
                            title = row.name,
                            subtitle = null,
                            onClick = { vm.open(row.path) },
                            menu = { folderMenu = row },
                        )
                    }
                    items(files, key = { "f:" + it.msgId }) { file ->
                        ListRow(
                            icon = "📄",
                            title = file.name,
                            subtitle = formatSize(file.size) + "  ·  " + formatDate(file.dateMs),
                            onClick = { vm.openFile(file) },
                            menu = { fileMenu = file },
                        )
                    }
                }
            }
        }
    }

    // ---- dialogs

    if (showNewFolder) {
        TextPrompt(
            title = "New folder",
            label = "Folder name",
            confirm = "Create",
            onDismiss = { showNewFolder = false },
            onConfirm = { vm.createFolder(it); showNewFolder = false },
        )
    }

    folderMenu?.let { row ->
        AlertDialog(
            onDismissRequest = { folderMenu = null },
            title = { Text(row.name) },
            text = { Text("Folder") },
            confirmButton = {
                Row {
                    TextButton(onClick = { renameTarget = row; folderMenu = null }) { Text("Rename") }
                    TextButton(onClick = { deleteFolderTarget = row; folderMenu = null }) { Text("Delete") }
                }
            },
            dismissButton = { TextButton(onClick = { folderMenu = null }) { Text("Close") } },
        )
    }

    renameTarget?.let { row ->
        TextPrompt(
            title = "Rename folder",
            label = "New name",
            initial = row.name,
            confirm = "Rename",
            onDismiss = { renameTarget = null },
            onConfirm = { vm.renameFolder(row.path, it); renameTarget = null },
        )
    }

    deleteFolderTarget?.let { row ->
        AlertDialog(
            onDismissRequest = { deleteFolderTarget = null },
            title = { Text("Delete “${row.name}”?") },
            text = { Text("The folder, its sub-folders and every file inside are permanently deleted from Telegram.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteFolder(row.path); deleteFolderTarget = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteFolderTarget = null }) { Text("Cancel") } },
        )
    }

    fileMenu?.let { file ->
        AlertDialog(
            onDismissRequest = { fileMenu = null },
            title = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text(formatSize(file.size) + "  ·  " + formatDate(file.dateMs)) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { vm.openFile(file); fileMenu = null }) { Text("Open") }
                    TextButton(onClick = { vm.download(file); fileMenu = null }) { Text("Download to phone") }
                    TextButton(onClick = { openInTelegram(file); fileMenu = null }) { Text("Open in Telegram") }
                    TextButton(onClick = { deleteFileTarget = file; fileMenu = null }) { Text("Delete") }
                }
            },
            dismissButton = { TextButton(onClick = { fileMenu = null }) { Text("Close") } },
        )
    }

    deleteFileTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { deleteFileTarget = null },
            title = { Text("Delete “${file.name}”?") },
            text = { Text("It is permanently deleted from Telegram.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteFile(file); deleteFileTarget = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteFileTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Breadcrumbs(path: String, onOpen: (String) -> Unit) {
    val parts = if (path.isEmpty()) emptyList() else path.split("/")
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { onOpen("") }) { Text("Drive") }
        var acc = ""
        for (part in parts) {
            acc = if (acc.isEmpty()) part else "$acc/$part"
            val target = acc
            Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { onOpen(target) }) { Text(part) }
        }
    }
}

@Composable
private fun ListRow(icon: String, title: String, subtitle: String?, onClick: () -> Unit, menu: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(icon, style = MaterialTheme.typography.headlineSmall)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TextButton(onClick = menu) { Text("⋮") }
    }
}

@Composable
fun TextPrompt(
    title: String,
    label: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    initial: String = "",
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
