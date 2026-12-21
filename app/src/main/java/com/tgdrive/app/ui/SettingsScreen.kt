package com.tgdrive.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import com.tgdrive.app.util.Media

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val wifiOnly by vm.wifiOnly.collectAsState()
    val autoSync by vm.autoSync.collectAsState()
    val syncFolders by vm.syncFolders.collectAsState()
    val account by vm.accountName.collectAsState()

    val mediaAccess by vm.mediaAccess.collectAsState()
    val buckets by vm.buckets.collectAsState()
    val counts by vm.bucketCounts.collectAsState()
    val mediaPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.onMediaPermissionResult()
    }

    var pendingTree by remember { mutableStateOf<Uri?>(null) }
    var confirmSignOut by remember { mutableStateOf(false) }

    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) pendingTree = uri
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { TopAppBar(title = { Text("Settings") }) },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Account", style = MaterialTheme.typography.titleMedium)
            Text(account ?: "Signed in", color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()

            Text("Photo & video backup", style = MaterialTheme.typography.titleMedium)
            SwitchRow(
                title = "Back up automatically",
                subtitle = "New photos and videos in the folders below are uploaded as full-quality originals, newest first.",
                checked = autoSync,
                onChange = vm::setAutoSync,
            )
            SwitchRow(
                title = "Wi-Fi only",
                subtitle = "Backup waits for an unmetered (Wi-Fi) connection and never uses mobile data.",
                checked = wifiOnly,
                onChange = vm::setWifiOnly,
            )
            if (mediaAccess) {
                Text("Folders to back up", style = MaterialTheme.typography.titleSmall)
                BackupFolders(buckets, counts, vm::setBucketEnabled, vm::setAllBuckets)
            } else {
                Text("TgDrive can't see your gallery yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { mediaPermission.launch(Media.permissions()) }) { Text("Allow access to photos") }
            }
            OutlinedButton(onClick = { vm.syncNow() }) { Text("Back up now") }
            HorizontalDivider()

            Text("Other folders to back up (documents, downloads, ...)", style = MaterialTheme.typography.titleSmall)
            if (syncFolders.isEmpty()) {
                Text("None yet. Add a folder such as Camera or Downloads.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (f in syncFolders) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.label)
                        Text("→ " + f.target, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { vm.removeSyncFolder(f) }) { Text("Remove") }
                }
            }
            OutlinedButton(onClick = { treePicker.launch(null) }) { Text("Add folder") }
            HorizontalDivider()

            Text("Index", style = MaterialTheme.typography.titleMedium)
            Text(
                "Browsing uses a copy stored on this phone. Use this if files changed in Telegram and the list looks out of date.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { vm.rebuildIndex() }) { Text("Rebuild index from Telegram") }
            HorizontalDivider()

            Button(onClick = { confirmSignOut = true }) { Text("Sign out") }
        }
    }

    pendingTree?.let { tree ->
        AlertDialog(
            onDismissRequest = { pendingTree = null },
            title = { Text("Upload existing files too?") },
            text = { Text("Choose whether to upload everything already in this folder, or only files added from now on.") },
            confirmButton = {
                TextButton(onClick = { vm.addSyncFolder(tree, includeExisting = true); pendingTree = null }) { Text("Include existing") }
            },
            dismissButton = {
                TextButton(onClick = { vm.addSyncFolder(tree, includeExisting = false); pendingTree = null }) { Text("Only new files") }
            },
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text("This removes the session and local index from this phone. Your files stay safe in Telegram.") },
            confirmButton = { TextButton(onClick = { confirmSignOut = false; vm.signOut() }) { Text("Sign out") } },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
