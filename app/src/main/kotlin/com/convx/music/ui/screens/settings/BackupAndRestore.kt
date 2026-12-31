/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.screens.settings

import com.convx.music.ui.utils.appTopBarWindowInsets
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ExperimentalMaterial3Api
import com.convx.music.ui.ios.compat.AppTheme
import com.convx.music.ui.ios.compat.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.koin.androidx.compose.koinViewModel
import androidx.navigation.NavController
import com.convx.music.LocalPlayerAwareWindowInsets
import com.convx.music.R
import com.convx.music.backup.FlowLibraryBackup
import com.convx.music.db.entities.Song
import com.convx.music.ui.component.IosSettingsGroup
import com.convx.music.ui.component.IosSettingsItem
import com.convx.music.ui.menu.AddToPlaylistDialogOnline
import com.convx.music.ui.menu.CsvColumnMappingDialog
import com.convx.music.ui.menu.CsvImportProgressDialog
import com.convx.music.ui.menu.LoadingScreen
import com.convx.music.ui.utils.backToMain
import com.convx.music.viewmodels.BackupRestoreViewModel
import com.convx.music.viewmodels.ConvertedSongLog
import com.convx.music.viewmodels.CsvImportState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupAndRestore(
    navController: NavController,
    scrollBehavior: TopAppBarScrollBehavior,
    viewModel: BackupRestoreViewModel = koinViewModel(),
) {
    var importedTitle by remember { mutableStateOf("") }
    val importedSongs = remember { mutableStateListOf<Song>() }
    var showChoosePlaylistDialogOnline by rememberSaveable {
        mutableStateOf(false)
    }

    var isProgressStarted by rememberSaveable {
        mutableStateOf(false)
    }

    var progressPercentage by rememberSaveable {
        mutableIntStateOf(0)
    }

    // CSV column mapping state
    var csvImportState by remember { mutableStateOf<CsvImportState?>(null) }
    var showCsvColumnMapping by rememberSaveable { mutableStateOf(false) }
    var showCsvImportProgress by rememberSaveable { mutableStateOf(false) }
    var csvImportProgress by rememberSaveable { mutableIntStateOf(0) }
    val csvRecentLogs = remember { mutableStateListOf<ConvertedSongLog>() }
    var pendingCsvUri by remember { mutableStateOf<android.net.Uri?>(null) }

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val backupLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) {
                viewModel.backup(context, uri)
            }
        }
    val restoreLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                viewModel.restore(context, uri)
            }
        }
    val importPlaylistFromCsv =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            pendingCsvUri = uri
            val previewState = viewModel.previewCsvFile(context, uri)
            csvImportState = previewState
            showCsvColumnMapping = true
        }
    val importM3uLauncherOnline = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val result = viewModel.loadM3UOnline(context, uri)
        importedSongs.clear()
        importedSongs.addAll(result)

        if (importedSongs.isNotEmpty()) {
            showChoosePlaylistDialogOnline = true
        }
    }
    val flow7Detected = remember { FlowLibraryBackup.detectFlow7Index(context) }
    var legacyAudioBytes by remember { mutableStateOf(FlowLibraryBackup.legacyFlow7AudioSizeBytes(context)) }
    val exportJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            runCatching { FlowLibraryBackup.exportToUri(context, viewModel.database, uri) }
                .onSuccess { res ->
                    android.widget.Toast.makeText(context, "Exported ${res.playlistCount} playlists (${res.trackCount} songs)", android.widget.Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    android.widget.Toast.makeText(context, "JSON export failed: ${it.message}", android.widget.Toast.LENGTH_SHORT).show()
                }
        }
    }
    val importJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch(Dispatchers.IO) {
            val raw = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            val res = raw?.let { FlowLibraryBackup.importFromJson(viewModel.database, it) }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (res != null && res.playlistCount > 0) {
                    android.widget.Toast.makeText(context, "Imported ${res.playlistCount} playlists (${res.trackCount} songs)", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    android.widget.Toast.makeText(context, "No valid Flow JSON playlists found", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    SettingsPage(
        navController = navController,
        title = stringResource(R.string.backup_restore),
        pageColor = AppTheme.colorScheme.background,
        horizontalPadding = 16.dp,
    ) {
        IosSettingsGroup(
            items = listOf(
                IosSettingsItem(
                    title = { Text(stringResource(R.string.action_backup)) },
                    icon = painterResource(R.drawable.backup),
                    onClick = {
                        val formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
                        backupLauncher.launch(
                            "${context.getString(R.string.app_name)}_${
                                LocalDateTime.now().format(formatter)
                            }.backup"
                        )
                    },
                ),
                IosSettingsItem(
                    title = { Text(stringResource(R.string.action_restore)) },
                    icon = painterResource(R.drawable.restore),
                    onClick = {
                        restoreLauncher.launch(arrayOf("application/octet-stream"))
                    },
                ),
                IosSettingsItem(
                    title = { Text(stringResource(R.string.import_online)) },
                    icon = painterResource(R.drawable.playlist_add),
                    onClick = {
                        importM3uLauncherOnline.launch(arrayOf("audio/*"))
                    }
                ),
                IosSettingsItem(
                    title = { Text(stringResource(R.string.import_csv)) },
                    icon = painterResource(R.drawable.playlist_add),
                    onClick = {
                        importPlaylistFromCsv.launch(arrayOf("text/csv", "text/comma-separated-values", "application/csv", "text/plain"))
                    }
                ),
                IosSettingsItem(
                    title = { Text(stringResource(R.string.import_from_spotify)) },
                    icon = painterResource(R.drawable.spotify),
                    onClick = {
                        navController.navigate("settings/spotify")
                    }
                ),
                IosSettingsItem(
                    title = { Text("Export Playlists JSON (Flow)") },
                    description = { Text("Save playlists & liked songs as safe JSON") },
                    icon = painterResource(R.drawable.backup),
                    onClick = {
                        val formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
                        exportJsonLauncher.launch("flow-library-backup-${LocalDateTime.now().format(formatter)}.json")
                    }
                ),
                IosSettingsItem(
                    title = { Text("Import Flow JSON / 7.x Index") },
                    description = { Text("Restore playlists without risking binary DB crashes") },
                    icon = painterResource(R.drawable.restore),
                    onClick = {
                        importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }
                ),
            ) + (if (flow7Detected != null) listOf(
                IosSettingsItem(
                    title = { Text("Import Detected Flow 7.x Library") },
                    description = { Text("Reads downloads/index.json safely (keeps old files untouched)") },
                    icon = painterResource(R.drawable.playlist_add),
                    onClick = {
                        coroutineScope.launch(Dispatchers.IO) {
                            val raw = runCatching { flow7Detected.readText() }.getOrNull()
                            val res = raw?.let { FlowLibraryBackup.importFromJson(viewModel.database, it) }
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                val msg = if (res != null && res.playlistCount > 0) {
                                    "Imported ${res.playlistCount} Flow 7.x playlists (${res.trackCount} songs)"
                                } else "No importable Flow 7.x playlists found"
                                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                )
            ) else emptyList<IosSettingsItem>()) + (if (legacyAudioBytes > 0L) listOf(
                IosSettingsItem(
                    title = { Text("Clean Legacy Flow 7.x Data") },
                    description = {
                        val mb = String.format(java.util.Locale.US, "%.1f", legacyAudioBytes / (1024.0 * 1024.0))
                        Text("Frees $mb MB of unused Flow 7.x audio & cache (keeps playlist index)")
                    },
                    icon = painterResource(R.drawable.delete),
                    onClick = {
                        coroutineScope.launch(Dispatchers.IO) {
                            val freed = FlowLibraryBackup.deleteLegacyFlow7Audio(context)
                            val remaining = FlowLibraryBackup.legacyFlow7AudioSizeBytes(context)
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                legacyAudioBytes = remaining
                                val mb = String.format(java.util.Locale.US, "%.1f", freed / (1024.0 * 1024.0))
                                android.widget.Toast.makeText(context, "Freed $mb MB of legacy Flow 7.x data", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                )
            ) else emptyList())
        )
        AppleMusicPlaylistImport(navController)
    
    }

    AddToPlaylistDialogOnline(
        isVisible = showChoosePlaylistDialogOnline,
        allowSyncing = false,
        initialTextFieldValue = importedTitle,
        songs = importedSongs,
        onDismiss = { showChoosePlaylistDialogOnline = false },
        onProgressStart = { newVal -> isProgressStarted = newVal },
        onPercentageChange = { newPercentage -> progressPercentage = newPercentage }
    )

    LaunchedEffect(progressPercentage, isProgressStarted) {
        if (isProgressStarted && progressPercentage == 99) {
            delay(10000)
            if (progressPercentage == 99) {
                isProgressStarted = false
                progressPercentage = 0
            }
        }
    }

    LoadingScreen(
        isVisible = isProgressStarted,
        value = progressPercentage,
    )

    // CSV column mapping dialog
    csvImportState?.let { state ->
        CsvColumnMappingDialog(
            isVisible = showCsvColumnMapping,
            csvState = state,
            onDismiss = {
                showCsvColumnMapping = false
                csvImportState = null
            },
            onConfirm = { mappingState ->
                showCsvColumnMapping = false
                csvImportState = mappingState
                pendingCsvUri?.let { uri ->
                    showCsvImportProgress = true
                    coroutineScope.launch(Dispatchers.Default) {
                        val result = viewModel.importPlaylistFromCsv(
                            context,
                            uri,
                            mappingState,
                            onProgress = { progress ->
                                csvImportProgress = progress
                            },
                            onLogUpdate = { logs ->
                                csvRecentLogs.clear()
                                csvRecentLogs.addAll(logs)
                            },
                        )
                        importedSongs.clear()
                        importedSongs.addAll(result)
                        if (result.isNotEmpty()) {
                            showCsvImportProgress = false
                            csvImportProgress = 0
                            csvRecentLogs.clear()
                            showChoosePlaylistDialogOnline = true
                        }
                    }
                }
            },
        )
    }

    // CSV import progress dialog
    CsvImportProgressDialog(
        isVisible = showCsvImportProgress,
        progress = csvImportProgress,
        recentLogs = csvRecentLogs.toList(),
        onDismiss = {
            // Cannot dismiss while importing
        },
    )
}
