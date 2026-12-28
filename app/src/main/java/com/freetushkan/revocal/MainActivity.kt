package com.freetushkan.revocal

import android.app.Activity
import android.content.Context
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import com.freetushkan.revocal.audio.AiProcessingQueue
import com.freetushkan.revocal.audio.AiVocalRemover
import com.freetushkan.revocal.audio.AudioExportSettings
import com.freetushkan.revocal.audio.AudioExporter
import com.freetushkan.revocal.data.AccentPalette
import com.freetushkan.revocal.data.AppLanguage
import com.freetushkan.revocal.data.AppThemeMode
import com.freetushkan.revocal.data.PitchShiftSettings
import com.freetushkan.revocal.data.LocaleContext
import com.freetushkan.revocal.data.FileHistory
import com.freetushkan.revocal.data.AudioLibraryStorage
import com.freetushkan.revocal.data.AudioImportException
import com.freetushkan.revocal.data.AudioTags
import com.freetushkan.revocal.data.Track
import com.freetushkan.revocal.data.TrackSortOrder
import com.freetushkan.revocal.ui.AppNotice
import com.freetushkan.revocal.ui.AppNoticeBanner
import com.freetushkan.revocal.ui.LibraryScreen
import com.freetushkan.revocal.ui.PlayerScreen
import com.freetushkan.revocal.ui.SettingsScreen
import com.freetushkan.revocal.ui.UpdateConfirmationDialog
import com.freetushkan.revocal.ui.UpdateDownloadProgressDialog
import com.freetushkan.revocal.ui.theme.ReVocalTheme
import com.freetushkan.revocal.updates.DownloadProgress
import com.freetushkan.revocal.updates.ReleaseUpdate
import com.freetushkan.revocal.updates.ReleaseUpdateManager
import com.freetushkan.revocal.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

@UnstableApi
class MainActivity : ComponentActivity() {
    private var incomingExternalIntent by mutableStateOf<Intent?>(null)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleContext.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLogger.initialize(applicationContext)
        AppLogger.i("App", "MainActivity created")
        enableEdgeToEdge()
        val settings = getSharedPreferences("settings", Context.MODE_PRIVATE)
        setAudioHandlerEnabled(
            this,
            "ReceiveAudioActivity",
            settings.getBoolean(KEY_ACCEPT_SHARED_AUDIO_FILES, true),
        )
        setAudioHandlerEnabled(
            this,
            "OpenAudioLinkActivity",
            settings.getBoolean(KEY_ACCEPT_DIRECT_AUDIO_LINKS, true),
        )
        incomingExternalIntent = if (savedInstanceState == null) {
            intent.takeIf { it.isSupportedExternalAudioIntent() }?.let { Intent(it) }
        } else {
            savedInstanceState.getParcelableIntent(STATE_PENDING_EXTERNAL_INTENT)
        }
        clearReusableIntent()
        setContent {
            ReVocalApp(
                incomingIntent = incomingExternalIntent,
                onExternalIntentHandled = { handledIntent ->
                    if (incomingExternalIntent === handledIntent) {
                        incomingExternalIntent = null
                    }
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.takeIf { it.isSupportedExternalAudioIntent() }?.let {
            incomingExternalIntent = Intent(it)
        }
        clearReusableIntent()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        incomingExternalIntent?.let {
            outState.putParcelable(STATE_PENDING_EXTERNAL_INTENT, Intent(it))
        }
        super.onSaveInstanceState(outState)
    }

    private fun clearReusableIntent() {
        // A shared URI is a one-shot event, not the Activity's launch state.
        setIntent(Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
        })
    }
}

@UnstableApi
@Composable
private fun ReVocalApp(
    incomingIntent: Intent?,
    onExternalIntentHandled: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val history = remember { FileHistory(context) }
    val audioLibrary = remember { AudioLibraryStorage(context) }
    val preferences = remember {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    var language by remember {
        mutableStateOf(AppLanguage.fromPreference(preferences.getString("language", null)))
    }
    var accentPalette by remember {
        mutableStateOf(AccentPalette.fromPreference(preferences.getString("accent", null)))
    }
    var themeMode by remember {
        mutableStateOf(AppThemeMode.fromPreference(preferences.getString("theme", null)))
    }
    var pitchSettings by remember {
        mutableStateOf(PitchShiftSettings.load(preferences))
    }
    fun changePitchSettings(requested: PitchShiftSettings) {
        val normalized = requested.normalized()
        pitchSettings = normalized
        PitchShiftSettings.save(preferences, normalized)
    }
    var checkUpdatesOnStartup by remember {
        mutableStateOf(preferences.getBoolean("check_updates_on_startup", true))
    }
    var acceptSharedAudioFiles by remember {
        mutableStateOf(preferences.getBoolean(KEY_ACCEPT_SHARED_AUDIO_FILES, true))
    }
    var acceptDirectAudioLinks by remember {
        mutableStateOf(preferences.getBoolean(KEY_ACCEPT_DIRECT_AUDIO_LINKS, true))
    }
    val supportsOpusExport = remember { AudioExporter.hasOpusEncoder() }
    var exportSettings by remember {
        mutableStateOf(AudioExportSettings.load(preferences, supportsOpusExport))
    }
    fun changeExportSettings(requested: AudioExportSettings) {
        val normalized = requested.normalized(supportsOpusExport)
        exportSettings = normalized
        AudioExportSettings.save(preferences, normalized)
    }
    var historySortOrder by remember { mutableStateOf(history.currentSortOrder()) }
    var tracks by remember { mutableStateOf(history.all(historySortOrder)) }
    var libraryMigrationCompleted by remember { mutableStateOf(false) }
    var noticeId by remember { mutableLongStateOf(0L) }
    var appNotice by remember { mutableStateOf<AppNotice?>(null) }
    fun showAppNotice(message: String, isError: Boolean = false) {
        noticeId += 1
        val compactMessage = message.trim().let {
            if (it.length > 220) it.take(219).trimEnd() + "…" else it
        }
        appNotice = AppNotice(noticeId, compactMessage, isError)
    }
    val scope = rememberCoroutineScope()
    var activeTrack by remember { mutableStateOf<Track?>(null) }
    var activeTrackOpenAi by remember { mutableStateOf(false) }
    val aiQueueTasks by AiProcessingQueue.tasks.collectAsState()
    fun activateTrack(track: Track, openAiTab: Boolean = false) {
        activeTrack = track
        activeTrackOpenAi = openAiTab
    }

    var showingSettings by rememberSaveable { mutableStateOf(false) }

    var latestUpdate by remember { mutableStateOf<ReleaseUpdate?>(null) }
    var showUpdateConfirmation by remember { mutableStateOf(false) }
    var isCheckingUpdates by remember { mutableStateOf(false) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableStateOf<DownloadProgress?>(null) }
    var pendingInstallPath by rememberSaveable { mutableStateOf<String?>(null) }
    var isWaitingForInstallPermission by rememberSaveable { mutableStateOf(false) }

    val packageInstallerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val installerStatus = result.data?.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            Int.MIN_VALUE,
        )
        val installerMessage = result.data
            ?.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            .orEmpty()
        AppLogger.i(
            "Updater",
            "Package installer returned resultCode=${result.resultCode}, status=${installerStatus ?: "none"}, message=$installerMessage",
        )
        updateStatus = when {
            result.resultCode == Activity.RESULT_OK ||
                installerStatus == PackageInstaller.STATUS_SUCCESS ->
                context.getString(R.string.update_installation_complete)
            result.resultCode == Activity.RESULT_CANCELED ->
                context.getString(R.string.update_installation_closed)
            else ->
                context.getString(R.string.update_installer_result)
        }
    }

    fun launchPackageInstaller(apkFile: File) {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            throw IllegalStateException("The downloaded update file is missing.")
        }
        val apkUri = FileProvider.getUriForFile(
            context,
            context.packageName + ".fileprovider",
            apkFile,
        )
        val installerIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }
        AppLogger.i("Updater", "Requesting Android package installer for ${apkFile.name}")
        updateStatus = context.getString(R.string.update_installer_opening)
        packageInstallerLauncher.launch(installerIntent)
    }

    val installPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val savedPath = pendingInstallPath
        pendingInstallPath = null
        isWaitingForInstallPermission = false
        if (context.packageManager.canRequestPackageInstalls() && !savedPath.isNullOrBlank()) {
            runCatching { launchPackageInstaller(File(savedPath)) }
                .onFailure { error ->
                    AppLogger.e("Updater", "Could not open installer after permission was granted", error)
                    updateStatus = context.getString(R.string.update_download_failed)
                }
        } else {
            AppLogger.w("Updater", "Install permission was not granted; downloaded APK kept for retry")
            updateStatus = context.getString(R.string.install_permission_denied)
        }
    }

    BackHandler(enabled = activeTrack != null || showingSettings) {
        when {
            activeTrack != null -> {
                AppLogger.i("Navigation", "System Back: closing player")
                activeTrack = null
            }
            showingSettings -> {
                AppLogger.i("Navigation", "System Back: closing settings")
                showingSettings = false
            }
        }
    }

    fun changeLanguage(value: AppLanguage) {
        if (value == language) return
        AppLogger.i("Settings", "Language changed to ${value.preferenceValue}")
        preferences.edit().putString("language", value.preferenceValue).apply()
        language = value
        context.findActivity()?.recreate()
    }

    fun changeAccent(value: AccentPalette) {
        AppLogger.i("Settings", "Accent changed to ${value.preferenceValue}")
        preferences.edit().putString("accent", value.preferenceValue).apply()
        accentPalette = value
    }

    fun changeTheme(value: AppThemeMode) {
        AppLogger.i("Settings", "Theme changed to ${value.preferenceValue}")
        preferences.edit().putString("theme", value.preferenceValue).apply()
        themeMode = value
    }

    fun changeStartupUpdateCheck(enabled: Boolean) {
        preferences.edit().putBoolean("check_updates_on_startup", enabled).apply()
        checkUpdatesOnStartup = enabled
    }

    fun changeSharedAudioHandler(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ACCEPT_SHARED_AUDIO_FILES, enabled).apply()
        setAudioHandlerEnabled(context, "ReceiveAudioActivity", enabled)
        acceptSharedAudioFiles = enabled
        AppLogger.i("Settings", "External audio-file handler enabled=$enabled")
    }

    fun changeDirectAudioLinkHandler(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ACCEPT_DIRECT_AUDIO_LINKS, enabled).apply()
        setAudioHandlerEnabled(context, "OpenAudioLinkActivity", enabled)
        acceptDirectAudioLinks = enabled
        AppLogger.i("Settings", "Direct audio-link handler enabled=$enabled")
    }

    suspend fun checkForUpdates(showStatus: Boolean) {
        if (isCheckingUpdates) return
        AppLogger.i("Updater", "Update check started; manual=$showStatus")
        isCheckingUpdates = true
        try {
            val found = withContext(Dispatchers.IO) {
                ReleaseUpdateManager.findNewerRelease(BuildConfig.VERSION_NAME)
            }
            latestUpdate = found
            AppLogger.i("Updater", if (found == null) "No matching release found" else "Release found: ${found.version}")
            if (found != null) showUpdateConfirmation = true
            updateStatus = when {
                found != null && showStatus ->
                    context.getString(R.string.update_available, found.version)
                found == null && showStatus ->
                    context.getString(R.string.no_updates_available)
                else -> null
            }
        } catch (error: Exception) {
            AppLogger.e("Updater", "Release check failed", error)
            // Startup checks are deliberately silent; manual checks expose a concise detail.
            if (showStatus) {
                updateStatus = context.getString(R.string.update_check_failed)
            }
        } finally {
            isCheckingUpdates = false
        }
    }

    fun installLatestUpdate() {
        val release = latestUpdate ?: return
        if (isDownloadingUpdate || isWaitingForInstallPermission) return
        scope.launch {
            AppLogger.i("Updater", "User confirmed download for version ${release.version}")
            isDownloadingUpdate = true
            downloadProgress = DownloadProgress(0L, release.sizeBytes)
            updateStatus = context.getString(R.string.downloading_update)
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    ReleaseUpdateManager.downloadApk(context, release) { progress ->
                        scope.launch { downloadProgress = progress }
                    }
                }
                downloadProgress = DownloadProgress(
                    downloadedBytes = apkFile.length(),
                    totalBytes = release.sizeBytes.takeIf { it > 0L } ?: apkFile.length(),
                )

                if (!context.packageManager.canRequestPackageInstalls()) {
                    pendingInstallPath = apkFile.absolutePath
                    isWaitingForInstallPermission = true
                    updateStatus = context.getString(R.string.request_install_permission)
                    AppLogger.i("Updater", "Requesting install permission for cached APK: ${apkFile.absolutePath}")
                    val permissionIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    )
                    installPermissionLauncher.launch(permissionIntent)
                } else {
                    launchPackageInstaller(apkFile)
                }
            } catch (error: Exception) {
                pendingInstallPath = null
                isWaitingForInstallPermission = false
                AppLogger.e("Updater", "Download or install handoff failed", error)
                updateStatus = context.getString(R.string.update_download_failed)
            } finally {
                isDownloadingUpdate = false
            }
        }
    }

    LaunchedEffect(checkUpdatesOnStartup) {
        if (checkUpdatesOnStartup) checkForUpdates(showStatus = false)
    }

    LaunchedEffect(Unit) {
        // Older versions stored external SAF URIs. Replace them with private copies
        // whenever their persisted read permission is still available.
        val legacyTracks = history.all(TrackSortOrder.ADDED)
            .filter { it.internalFileName.isNullOrBlank() }
        legacyTracks.forEach { legacy ->
            runCatching {
                withContext(Dispatchers.IO) { audioLibrary.migrateLegacyTrack(legacy) }
            }.onSuccess { migrated ->
                if (migrated.uri != legacy.uri) {
                    history.replace(legacy.uri, migrated)
                    AppLogger.i("Library", "Migrated legacy audio entry: ${legacy.name}")
                }
            }.onFailure { error ->
                AppLogger.w(
                    "Library",
                    "Could not migrate legacy audio entry ${legacy.name}: ${error.localizedMessage}",
                )
            }
        }
        tracks = history.all(historySortOrder)
        libraryMigrationCompleted = true
    }

    LaunchedEffect(incomingIntent, libraryMigrationCompleted) {
        val received = incomingIntent ?: return@LaunchedEffect
        if (!libraryMigrationCompleted) return@LaunchedEffect
        val action = received.action
        AppLogger.i(
            "Import",
            "Incoming external intent: action=$action, type=${received.type ?: "none"}, " +
                "hasStream=${received.hasExtra(Intent.EXTRA_STREAM)}, " +
                "clipItems=${received.clipData?.itemCount ?: 0}",
        )
        val viewScheme = received.data?.scheme?.lowercase()
        val isFileView = action == Intent.ACTION_VIEW &&
            (viewScheme == "content" || viewScheme == "file")
        val isSharedFile = action == Intent.ACTION_SEND ||
            action == Intent.ACTION_SEND_MULTIPLE || isFileView
        val isDirectLink = action == Intent.ACTION_VIEW &&
            (viewScheme == "http" || viewScheme == "https")
        var wasCancelled = false
        try {
            if ((isSharedFile && !acceptSharedAudioFiles) ||
                (isDirectLink && !acceptDirectAudioLinks)
            ) {
                AppLogger.w("Import", "Ignored incoming intent because its handler is disabled: $action")
                return@LaunchedEffect
            }

            val incomingUris = when (action) {
                Intent.ACTION_SEND -> listOfNotNull(readSingleStreamUri(received))
                Intent.ACTION_SEND_MULTIPLE -> readMultipleStreamUris(received)
                Intent.ACTION_VIEW -> listOfNotNull(received.data)
                else -> emptyList()
            }
            if (incomingUris.isEmpty()) {
                AppLogger.w("Import", "Ignored incoming intent without a usable file URI: $action")
                return@LaunchedEffect
            }

            var importedCount = 0
            val importedTracks = mutableListOf<Track>()
            incomingUris.forEach { sourceUri ->
                val savedTrack = withContext(Dispatchers.IO) {
                    if (sourceUri.scheme.equals("http", true) ||
                        sourceUri.scheme.equals("https", true)
                    ) {
                        audioLibrary.importFromUrl(sourceUri.toString())
                    } else {
                        audioLibrary.importFromUri(
                            sourceUri,
                            queryDisplayName(context, sourceUri),
                        )
                    }
                }
                history.add(savedTrack)
                importedTracks += savedTrack
                importedCount++
                AppLogger.i("Import", "Saved external audio file: ${savedTrack.name}")
            }
            tracks = history.all(historySortOrder)
            showAppNotice(
                context.getString(R.string.files_added_to_library, importedCount),
            )
            showingSettings = false
            importedTracks.firstOrNull()?.let(::activateTrack)
        } catch (cancelled: CancellationException) {
            // Activity recreation is not an import failure and must not show a toast.
            wasCancelled = true
            throw cancelled
        } catch (error: Exception) {
            AppLogger.e("Import", "External audio import failed", error)
            showAppNotice(audioImportErrorMessage(context, error), isError = true)
        } finally {
            if (!wasCancelled) onExternalIntentHandled(received)
        }
    }

    val openDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val track = withContext(Dispatchers.IO) {
                        audioLibrary.importFromUri(uri, queryDisplayName(context, uri))
                    }
                    history.add(track)
                    tracks = history.all(historySortOrder)
                    activateTrack(track)
                    AppLogger.i("Library", "Copied audio file into app library: ${track.name}")
                } catch (error: Exception) {
                    AppLogger.e("Library", "Could not import selected audio", error)
                    showAppNotice(audioImportErrorMessage(context, error), isError = true)
                }
            }
        }
    }

    ReVocalTheme(accentPalette, themeMode) {
        Box(Modifier.fillMaxSize()) {
            if (activeTrack == null) {
                if (showingSettings) {
                    SettingsScreen(
                        language = language,
                        onLanguageChange = ::changeLanguage,
                        accentPalette = accentPalette,
                        onAccentChange = ::changeAccent,
                        themeMode = themeMode,
                        onThemeModeChange = ::changeTheme,
                        pitchSettings = pitchSettings,
                        onPitchSettingsChange = ::changePitchSettings,
                        exportSettings = exportSettings,
                        supportsOpusExport = supportsOpusExport,
                        onExportSettingsChange = ::changeExportSettings,
                        checkUpdatesOnStartup = checkUpdatesOnStartup,
                        onCheckUpdatesOnStartupChange = ::changeStartupUpdateCheck,
                        acceptSharedAudioFiles = acceptSharedAudioFiles,
                        onAcceptSharedAudioFilesChange = ::changeSharedAudioHandler,
                        acceptDirectAudioLinks = acceptDirectAudioLinks,
                        onAcceptDirectAudioLinksChange = ::changeDirectAudioLinkHandler,
                        appVersion = BuildConfig.VERSION_NAME,
                        buildDate = BuildConfig.BUILD_DATE,
                        gitCommit = BuildConfig.GIT_COMMIT,
                        update = latestUpdate,
                        isCheckingUpdates = isCheckingUpdates,
                        isDownloadingUpdate = isDownloadingUpdate,
                        isWaitingForInstallPermission = isWaitingForInstallPermission,
                        downloadProgress = downloadProgress,
                        updateStatus = updateStatus,
                        onCheckUpdates = { scope.launch { checkForUpdates(showStatus = true) } },
                        onReviewUpdate = { if (latestUpdate != null) showUpdateConfirmation = true },
                        onShowNotice = ::showAppNotice,
                        onBack = {
                            AppLogger.i("Navigation", "Settings back button pressed")
                            showingSettings = false
                        },
                    )
                } else {
                    LibraryScreen(
                        language = language,
                        history = tracks,
                        historySortOrder = historySortOrder,
                        aiQueue = aiQueueTasks,
                        onHistorySortOrderChange = { order ->
                            history.setSortOrder(order)
                            historySortOrder = order
                            tracks = history.all(order)
                        },
                        onPickFile = { openDocument.launch(arrayOf("audio/*")) },
                        onOpenTrack = { track ->
                            AppLogger.i("Library", "Opening track: ${track.name}")
                            val openedAt = System.currentTimeMillis()
                            history.markOpened(track.uri, openedAt)
                            tracks = history.all(historySortOrder)
                            activateTrack(track.copy(lastOpenedAt = openedAt))
                        },
                        onOpenAiTask = { trackUri ->
                            val track = history.all(TrackSortOrder.ADDED).firstOrNull { it.uri == trackUri }
                            if (track == null) {
                                AppLogger.w("Library", "Could not reopen AI task: track is missing ($trackUri)")
                            } else {
                                AppLogger.i("Library", "Reopening AI task: ${track.name}")
                                val openedAt = System.currentTimeMillis()
                                history.markOpened(track.uri, openedAt)
                                tracks = history.all(historySortOrder)
                                activateTrack(track.copy(lastOpenedAt = openedAt), openAiTab = true)
                            }
                        },
                        onDeleteFromHistory = { uri ->
                            if (aiQueueTasks.none { it.uri == uri }) {
                                val trackToDelete = history.all(TrackSortOrder.ADDED).firstOrNull { it.uri == uri }
                                history.remove(uri)
                                trackToDelete?.let(audioLibrary::deleteOwnedCopy)
                                tracks = history.all(historySortOrder)
                                context.getSharedPreferences("ai_profile_selection", Context.MODE_PRIVATE)
                                    .edit().remove("last-profile:$uri").apply()
                                context.getSharedPreferences("track_playback_state", Context.MODE_PRIVATE)
                                    .edit()
                                    .remove("mode:$uri")
                                    .remove("range-start:$uri")
                                    .remove("range-end:$uri")
                                    .remove("pitch:$uri")
                                    .apply()
                                scope.launch(Dispatchers.IO) {
                                    AiVocalRemover.deleteCachedOutput(context, Uri.parse(uri))
                                }
                            }
                        },
                        onOpenSettings = {
                            AppLogger.i("Navigation", "Opening settings")
                            showingSettings = true
                        },
                    )
                }
            }

            val playerInstances = listOfNotNull(activeTrack)
            playerInstances.forEach { track ->
                val isVisible = true
                key(track.uri) {
                    PlayerScreen(
                        language = language,
                        title = track.name,
                        uri = track.uri,
                        modifier = Modifier.fillMaxSize(),
                        visible = isVisible,
                        openAiTab = activeTrackOpenAi,
                        exportSettings = exportSettings,
                        pitchSettings = pitchSettings,
                        initialTrackTags = track.tags,
                        trackTagsEdited = track.tagsEdited,
                        onShowNotice = ::showAppNotice,
                        onRenameTrack = { requestedName, requestedTags ->
                            val safeName = normalizeRenamedTrackName(track.name, requestedName)
                            if (safeName.isNotBlank()) {
                                val renamed = track.copy(
                                    name = safeName,
                                    tags = requestedTags,
                                    tagsEdited = true,
                                )
                                history.update(renamed)
                                tracks = history.all(historySortOrder)
                                if (activeTrack?.uri == track.uri) activeTrack = renamed
                                AiProcessingQueue.updateTitle(track.uri, safeName)
                                AppLogger.i("Library", "Updated audio name and optional tags: $safeName")
                            }
                        },
                        onBack = {
                            if (isVisible) {
                                AppLogger.i("Navigation", "Player back button pressed")
                                activeTrack = null
                            }
                        },
                    )
                }
            }

            AppNoticeBanner(
                notice = appNotice,
                onDismiss = { dismissedId ->
                    if (appNotice?.id == dismissedId) appNotice = null
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        if (isDownloadingUpdate && !showingSettings) {
            UpdateDownloadProgressDialog(
                version = latestUpdate?.version.orEmpty(),
                progress = downloadProgress,
                fallbackTotalBytes = latestUpdate?.sizeBytes ?: 0L,
            )
        }

        if (showUpdateConfirmation && latestUpdate != null) {
            UpdateConfirmationDialog(
                currentVersion = BuildConfig.VERSION_NAME,
                currentBuildDate = BuildConfig.BUILD_DATE,
                update = latestUpdate!!,
                onConfirm = {
                    showUpdateConfirmation = false
                    installLatestUpdate()
                },
                onDismiss = { showUpdateConfirmation = false },
            )
        }
    }
}

private const val KEY_ACCEPT_SHARED_AUDIO_FILES = "accept_shared_audio_files"
private const val KEY_ACCEPT_DIRECT_AUDIO_LINKS = "accept_direct_audio_links"
private const val STATE_PENDING_EXTERNAL_INTENT = "pending_external_audio_intent"

private fun Bundle.getParcelableIntent(key: String): Intent? {
    if (Build.VERSION.SDK_INT >= 33) {
        return getParcelable(key, Intent::class.java)
    }
    @Suppress("DEPRECATION")
    return getParcelable(key) as? Intent
}

private fun Intent.isSupportedExternalAudioIntent(): Boolean = when (action) {
    Intent.ACTION_SEND -> readSingleStreamUri(this) != null
    Intent.ACTION_SEND_MULTIPLE -> readMultipleStreamUris(this).isNotEmpty()
    Intent.ACTION_VIEW -> when (data?.scheme?.lowercase()) {
        "content", "file", "http", "https" -> true
        else -> false
    }
    else -> false
}

private fun setAudioHandlerEnabled(context: Context, aliasName: String, enabled: Boolean) {
    val component = ComponentName(
        context.packageName,
        "${context.packageName}.$aliasName",
    )
    context.packageManager.setComponentEnabledSetting(
        component,
        if (enabled) {
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        },
        android.content.pm.PackageManager.DONT_KILL_APP,
    )
}

private fun readSingleStreamUri(intent: Intent): Uri? {
    val fromExtra = if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        @Suppress("DEPRECATION")
        (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
    }
    return fromExtra
        ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        ?: intent.data?.takeIf { it.scheme.equals("content", true) || it.scheme.equals("file", true) }
}

private fun readMultipleStreamUris(intent: Intent): List<Uri> {
    val fromExtras = if (intent.action == Intent.ACTION_SEND) {
        listOfNotNull(readSingleStreamUri(intent))
    } else if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    }
    val fromClipData = buildList {
        val clip = intent.clipData ?: return@buildList
        for (index in 0 until clip.itemCount) {
            clip.getItemAt(index).uri?.let(::add)
        }
    }
    return (fromExtras + fromClipData).distinct()
}

private fun normalizeRenamedTrackName(previousName: String, requestedName: String): String {
    val cleaned = requestedName
        .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
        .replace('/', '_')
        .replace('\\', '_')
        .trim()
        .take(180)
    if (cleaned.isBlank()) return ""
    val previousExtension = previousName.substringAfterLast('.', "")
        .takeIf { '.' in previousName && it.isNotBlank() }
    return if (previousExtension != null &&
        !cleaned.endsWith(".$previousExtension", ignoreCase = true)
    ) {
        "$cleaned.$previousExtension"
    } else {
        cleaned
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
    }
}.getOrNull()

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun audioImportErrorMessage(context: Context, error: Throwable): String {
    val messageRes = when ((error as? AudioImportException)?.reason) {
        AudioImportException.Reason.UNSUPPORTED_FORMAT -> R.string.audio_import_rejected
        AudioImportException.Reason.INVALID_LINK -> R.string.audio_import_invalid_link
        AudioImportException.Reason.SOURCE_UNAVAILABLE -> R.string.audio_import_unavailable
        AudioImportException.Reason.SERVER_ERROR -> R.string.audio_import_server_error
        AudioImportException.Reason.TOO_LARGE -> R.string.audio_import_too_large
        AudioImportException.Reason.EMPTY_FILE -> R.string.audio_import_empty
        AudioImportException.Reason.STORAGE_ERROR -> R.string.audio_import_storage_error
        AudioImportException.Reason.NETWORK_ERROR -> R.string.audio_import_network_error
        else -> if (error is SecurityException || error is FileNotFoundException) {
            R.string.audio_import_unavailable
        } else {
            R.string.audio_import_failed
        }
    }
    return context.getString(messageRes)
}
