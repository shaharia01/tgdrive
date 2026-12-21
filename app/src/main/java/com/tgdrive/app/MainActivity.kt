package com.tgdrive.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.tgdrive.app.ui.FilesScreen
import com.tgdrive.app.ui.PhotosScreen
import com.tgdrive.app.ui.openTelegramLink
import com.tgdrive.app.util.Media
import com.tgdrive.app.ui.LoginScreen
import com.tgdrive.app.ui.MainViewModel
import com.tgdrive.app.ui.SettingsScreen
import com.tgdrive.app.ui.TgDriveTheme
import com.tgdrive.app.ui.TransfersScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TgDriveTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Root(vm)
                }
            }
        }
    }
}

@Composable
private fun Root(vm: MainViewModel) {
    val loggedIn by vm.loggedIn.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(loggedIn) {
        if (loggedIn && Build.VERSION.SDK_INT >= 33) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        vm.openEvents.collect { request ->
            if (!Media.open(context, request.uri, request.mime)) {
                snackbar.showSnackbar("No app on this phone can open that kind of file.")
            }
        }
    }
    val notOnPhone by vm.notOnPhone.collectAsState()
    val opening by vm.opening.collectAsState()

    notOnPhone?.let { file ->
        AlertDialog(
            onDismissRequest = { vm.notOnPhone.value = null },
            title = { Text(file.name, maxLines = 2) },
            text = { Text("This file isn't on your phone. Download it to open it, or view it in Telegram.") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { vm.downloadAndOpen(file) }) { Text("Download & open") }
                    TextButton(onClick = {
                        vm.notOnPhone.value = null
                        if (!openTelegramLink(context, vm.telegramLink(file))) vm.messages.tryEmit("Telegram isn't installed.")
                    }) { Text("Open in Telegram") }
                }
            },
            dismissButton = { TextButton(onClick = { vm.notOnPhone.value = null }) { Text("Cancel") } },
        )
    }

    opening?.let { t ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Downloading") },
            text = {
                Column {
                    Text(t.name, maxLines = 2)
                    if (t.size > 0) {
                        LinearProgressIndicator(
                            progress = { (t.done.toFloat() / t.size).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.cancelOpening() }) { Text("Cancel") } },
        )
    }

    Box(Modifier.fillMaxSize()) {
        if (loggedIn) MainTabs(vm) else LoginScreen(vm)
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).padding(bottom = if (loggedIn) 88.dp else 16.dp),
        )
    }
}

@Composable
private fun MainTabs(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("🖼") }, label = { Text("Photos") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Text("📁") }, label = { Text("Files") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Text("⇅") }, label = { Text("Transfers") })
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Text("⚙") }, label = { Text("Settings") })
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (tab) {
                0 -> PhotosScreen(vm)
                1 -> FilesScreen(vm)
                2 -> TransfersScreen(vm)
                else -> SettingsScreen(vm)
            }
        }
    }
}
