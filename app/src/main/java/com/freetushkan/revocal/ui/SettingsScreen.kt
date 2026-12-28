package com.freetushkan.revocal.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freetushkan.revocal.R
import com.freetushkan.revocal.data.AccentPalette
import com.freetushkan.revocal.data.AppLanguage
import com.freetushkan.revocal.data.AppThemeMode
import com.freetushkan.revocal.data.PitchShiftSettings
import com.freetushkan.revocal.data.PitchShiftStep
import com.freetushkan.revocal.data.PitchShiftUnit
import com.freetushkan.revocal.audio.AudioExportFormat
import com.freetushkan.revocal.audio.AudioExportSettings
import com.freetushkan.revocal.updates.DownloadProgress
import com.freetushkan.revocal.updates.ReleaseUpdate
import com.freetushkan.revocal.util.AppLogger
import com.freetushkan.revocal.util.ProcessExitDiagnostics

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    language: AppLanguage,
    onLanguageChange: (AppLanguage) -> Unit,
    accentPalette: AccentPalette,
    onAccentChange: (AccentPalette) -> Unit,
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    pitchSettings: PitchShiftSettings,
    onPitchSettingsChange: (PitchShiftSettings) -> Unit,
    exportSettings: AudioExportSettings,
    supportsOpusExport: Boolean,
    onExportSettingsChange: (AudioExportSettings) -> Unit,
    checkUpdatesOnStartup: Boolean,
    onCheckUpdatesOnStartupChange: (Boolean) -> Unit,
    acceptSharedAudioFiles: Boolean,
    onAcceptSharedAudioFilesChange: (Boolean) -> Unit,
    acceptDirectAudioLinks: Boolean,
    onAcceptDirectAudioLinksChange: (Boolean) -> Unit,
    appVersion: String,
    buildDate: String,
    gitCommit: String,
    update: ReleaseUpdate?,
    isCheckingUpdates: Boolean,
    isDownloadingUpdate: Boolean,
    isWaitingForInstallPermission: Boolean,
    downloadProgress: DownloadProgress?,
    updateStatus: String?,
    onCheckUpdates: () -> Unit,
    onReviewUpdate: () -> Unit,
    onShowNotice: (String, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    // Keep the Settings destination on top for both toolbar and Android edge-swipe Back.
    BackHandler(onBack = onBack)
    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    var showClearLogsConfirmation by remember { mutableStateOf(false) }
    var diagnosticsText by remember { mutableStateOf("") }

    val exportLogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { destination ->
        if (destination != null) {
            runCatching {
                val output = context.contentResolver.openOutputStream(destination)
                    ?: throw IllegalStateException("Could not open the selected destination.")
                output.use { it.write(diagnosticsText.toByteArray(Charsets.UTF_8)) }
            }.onSuccess {
                AppLogger.i("Diagnostics", "Log exported by user")
                onShowNotice(context.getString(R.string.log_exported), false)
            }.onFailure { error ->
                AppLogger.e("Diagnostics", "Log export failed", error)
                onShowNotice(context.getString(R.string.log_export_failed), true)
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = context.getString(R.string.back),
                        )
                    }
                },
                title = { Text(context.getString(R.string.settings)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
                .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            SettingsSection(title = context.getString(R.string.change_language)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = language == AppLanguage.SYSTEM,
                        onClick = { onLanguageChange(AppLanguage.SYSTEM) },
                        label = { Text(context.getString(R.string.system_language)) },
                    )
                    FilterChip(
                        selected = language == AppLanguage.ENGLISH,
                        onClick = { onLanguageChange(AppLanguage.ENGLISH) },
                        label = { Text(context.getString(R.string.english)) },
                    )
                    FilterChip(
                        selected = language == AppLanguage.RUSSIAN,
                        onClick = { onLanguageChange(AppLanguage.RUSSIAN) },
                        label = { Text(context.getString(R.string.russian)) },
                    )
                }
            }

            SettingsSection(title = context.getString(R.string.accent_color)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccentPalette.entries.forEach { palette ->
                        Column(
                            modifier = Modifier.clickable { onAccentChange(palette) }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier.size(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (palette == AccentPalette.SYSTEM) MaterialTheme.colorScheme.surface
                                        else paletteColor(palette),
                                    )
                                    .border(
                                        width = if (accentPalette == palette) 3.dp else 1.dp,
                                        color = if (accentPalette == palette) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outline,
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (palette == AccentPalette.SYSTEM) {
                                    Text(
                                        text = "A",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = context.getString(paletteLabel(palette)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            SettingsSection(title = context.getString(R.string.theme)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = themeMode == AppThemeMode.SYSTEM,
                        onClick = { onThemeModeChange(AppThemeMode.SYSTEM) },
                        label = { Text(context.getString(R.string.theme_system)) },
                    )
                    FilterChip(
                        selected = themeMode == AppThemeMode.LIGHT,
                        onClick = { onThemeModeChange(AppThemeMode.LIGHT) },
                        label = { Text(context.getString(R.string.theme_light)) },
                    )
                    FilterChip(
                        selected = themeMode == AppThemeMode.DARK,
                        onClick = { onThemeModeChange(AppThemeMode.DARK) },
                        label = { Text(context.getString(R.string.theme_dark)) },
                    )
                }
            }

            SettingsSection(title = context.getString(R.string.pitch_settings)) {
                val current = pitchSettings.normalized()
                Text(
                    context.getString(R.string.pitch_step),
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val availableSteps = if (current.unit == PitchShiftUnit.TONE) {
                        listOf(PitchShiftStep.WHOLE, PitchShiftStep.HALF, PitchShiftStep.QUARTER)
                    } else {
                        listOf(PitchShiftStep.WHOLE, PitchShiftStep.HALF)
                    }
                    availableSteps.forEach { step ->
                        FilterChip(
                            selected = current.step == step,
                            onClick = { onPitchSettingsChange(current.copy(step = step)) },
                            label = {
                                Text(
                                    context.getString(
                                        when (step) {
                                            PitchShiftStep.WHOLE -> R.string.pitch_step_whole
                                            PitchShiftStep.HALF -> R.string.pitch_step_half
                                            PitchShiftStep.QUARTER -> R.string.pitch_step_quarter
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
                Text(
                    context.getString(R.string.pitch_unit),
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = current.unit == PitchShiftUnit.TONE,
                        onClick = { onPitchSettingsChange(current.copy(unit = PitchShiftUnit.TONE)) },
                        label = { Text(context.getString(R.string.pitch_unit_tone)) },
                    )
                    FilterChip(
                        selected = current.unit == PitchShiftUnit.SEMITONE,
                        onClick = {
                            onPitchSettingsChange(current.copy(unit = PitchShiftUnit.SEMITONE).normalized())
                        },
                        label = { Text(context.getString(R.string.pitch_unit_semitone)) },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            context.getString(R.string.smart_vocal_pitch),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            context.getString(R.string.smart_vocal_pitch_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = current.smartVocalPitch,
                        onCheckedChange = {
                            onPitchSettingsChange(current.copy(smartVocalPitch = it))
                        },
                    )
                }
            }

            SettingsSection(title = context.getString(R.string.export_settings)) {
                val current = exportSettings.normalized(supportsOpusExport)
                Text(
                    context.getString(R.string.export_settings_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(context.getString(R.string.export_format), style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = current.format == AudioExportFormat.AAC_M4A,
                        onClick = {
                            onExportSettingsChange(current.copy(format = AudioExportFormat.AAC_M4A))
                        },
                        label = { Text(context.getString(R.string.export_format_aac)) },
                    )
                    if (supportsOpusExport) {
                        FilterChip(
                            selected = current.format == AudioExportFormat.OPUS_OGG,
                            onClick = {
                                onExportSettingsChange(current.copy(format = AudioExportFormat.OPUS_OGG))
                            },
                            label = { Text(context.getString(R.string.export_format_opus)) },
                        )
                    }
                    FilterChip(
                        selected = current.format == AudioExportFormat.PCM_WAV,
                        onClick = {
                            onExportSettingsChange(current.copy(format = AudioExportFormat.PCM_WAV))
                        },
                        label = { Text(context.getString(R.string.export_format_wav)) },
                    )
                }
                if (current.format == AudioExportFormat.PCM_WAV) {
                    Text(
                        context.getString(R.string.export_wav_uncompressed_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val bitrates = if (current.format == AudioExportFormat.OPUS_OGG) {
                        AudioExportSettings.OPUS_BITRATES_KBPS
                    } else {
                        AudioExportSettings.AAC_BITRATES_KBPS
                    }
                    Text(context.getString(R.string.export_bitrate), style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        bitrates.forEach { bitrate ->
                            FilterChip(
                                selected = current.bitrateKbps == bitrate,
                                onClick = { onExportSettingsChange(current.copy(bitrateKbps = bitrate)) },
                                label = { Text("$bitrate") },
                            )
                        }
                    }
                }
                Text(context.getString(R.string.export_sample_rate), style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val sampleRates = if (current.format == AudioExportFormat.OPUS_OGG) {
                        listOf(48_000)
                    } else {
                        AudioExportSettings.SUPPORTED_SAMPLE_RATES
                    }
                    sampleRates.forEach { rate ->
                        FilterChip(
                            selected = current.sampleRateHz == rate,
                            onClick = { onExportSettingsChange(current.copy(sampleRateHz = rate)) },
                            label = {
                                Text(
                                    when (rate) {
                                        22_050 -> "22.05 kHz"
                                        32_000 -> "32 kHz"
                                        44_100 -> "44.1 kHz"
                                        else -> "48 kHz"
                                    },
                                )
                            },
                        )
                    }
                }
                Text(context.getString(R.string.export_channels), style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = current.channelCount == 1,
                        onClick = { onExportSettingsChange(current.copy(channelCount = 1)) },
                        label = { Text(context.getString(R.string.export_mono)) },
                    )
                    FilterChip(
                        selected = current.channelCount == 2,
                        onClick = { onExportSettingsChange(current.copy(channelCount = 2)) },
                        label = { Text(context.getString(R.string.export_stereo)) },
                    )
                }
                Text(
                    context.getString(R.string.export_mp3_unavailable_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSection(title = context.getString(R.string.external_import)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            context.getString(R.string.accept_shared_audio_files),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            context.getString(R.string.accept_shared_audio_files_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = acceptSharedAudioFiles,
                        onCheckedChange = onAcceptSharedAudioFilesChange,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            context.getString(R.string.accept_direct_audio_links),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            context.getString(R.string.accept_direct_audio_links_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = acceptDirectAudioLinks,
                        onCheckedChange = onAcceptDirectAudioLinksChange,
                    )
                }
            }

            SettingsSection(title = context.getString(R.string.updates)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            context.getString(R.string.check_updates_on_startup),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            context.getString(R.string.check_updates_on_startup_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = checkUpdatesOnStartup,
                        onCheckedChange = onCheckUpdatesOnStartupChange,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onCheckUpdates,
                        enabled = !isCheckingUpdates && !isDownloadingUpdate && !isWaitingForInstallPermission,
                    ) {
                        Text(context.getString(R.string.force_check_for_updates))
                    }
                    if (update != null) {
                        Button(
                            onClick = onReviewUpdate,
                            enabled = !isDownloadingUpdate && !isWaitingForInstallPermission,
                        ) {
                            Text(context.getString(R.string.review_update))
                        }
                    }
                }
                if (isCheckingUpdates) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (isDownloadingUpdate) {
                    val current = downloadProgress
                    val totalBytes = current?.totalBytes?.takeIf { it > 0L } ?: update?.sizeBytes ?: 0L
                    if (totalBytes > 0L && current != null) {
                        val fraction = (current.downloadedBytes.toFloat() / totalBytes.toFloat())
                            .coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            context.getString(
                                R.string.update_download_progress,
                                formatDownloadSize(current.downloadedBytes),
                                formatDownloadSize(totalBytes),
                                (fraction * 100f).toInt(),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        current?.let {
                            Text(
                                context.getString(
                                    R.string.update_downloaded_amount,
                                    formatDownloadSize(it.downloadedBytes),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    current?.let {
                        if (it.bytesPerSecond > 0L) {
                            Text(
                                context.getString(
                                    R.string.update_download_speed,
                                    formatDownloadSpeed(it.bytesPerSecond),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (it.etaSeconds >= 0L) {
                            Text(
                                context.getString(
                                    R.string.estimated_remaining,
                                    formatDownloadEta(it.etaSeconds, context.getString(R.string.seconds_short)),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                if (isWaitingForInstallPermission) {
                    Text(
                        context.getString(R.string.request_install_permission),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (update != null) {
                    Text(
                        context.getString(R.string.update_available, update.version),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                updateStatus?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            SettingsSection(title = context.getString(R.string.diagnostics)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(
                        onClick = {
                            AppLogger.i("Diagnostics", "Diagnostic snapshot opened")
                            diagnosticsText = buildString {
                                appendLine("ReVocal diagnostics")
                                appendLine("App version: $appVersion")
                                appendLine("Build date: $buildDate")
                                appendLine("Git commit: $gitCommit")
                                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                                appendLine()
                                appendLine("Previous process exits:")
                                appendLine(ProcessExitDiagnostics.read(context))
                                appendLine()
                                appendLine("Application logs:")
                                appendLine(AppLogger.readLogs())
                            }
                            showDiagnosticsDialog = true
                        },
                    ) {
                        Text(context.getString(R.string.show_diagnostics))
                    }
                    TextButton(
                        onClick = { showClearLogsConfirmation = true },
                    ) {
                        Text(context.getString(R.string.clear_all_logs))
                    }
                }
            }

            SettingsSection(title = context.getString(R.string.about)) {
                val versionWithCommit = if (gitCommit.isNotBlank()) {
                    "$appVersion (${gitCommit.take(7)})"
                } else {
                    appVersion
                }
                InfoLine(context.getString(R.string.app_version), versionWithCommit)
                InfoLine(context.getString(R.string.build_date), buildDate)
                Text(
                    text = context.getString(R.string.credits_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                modifier = Modifier.align(Alignment.CenterHorizontally),
                onClick = {
                    runCatching {
                        uriHandler.openUri("https://github.com/freetushkan/ReVocal")
                    }.onFailure {
                        AppLogger.w("Settings", "Could not open the project GitHub page", it)
                    }
                },
            ) {
                Text(context.getString(R.string.github_project))
            }
            Spacer(Modifier.height(18.dp))
        }
    }

    if (showClearLogsConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearLogsConfirmation = false },
            title = { Text(context.getString(R.string.clear_logs_title)) },
            text = { Text(context.getString(R.string.clear_logs_confirmation)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLogsConfirmation = false
                        diagnosticsText = ""
                        val cleared = AppLogger.clearLogs(context)
                        onShowNotice(
                            context.getString(
                                if (cleared) R.string.logs_cleared else R.string.logs_clear_failed,
                            ),
                            !cleared,
                        )
                    },
                ) {
                    Text(context.getString(R.string.clear_all_logs))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearLogsConfirmation = false }) {
                    Text(context.getString(R.string.cancel))
                }
            },
        )
    }

    if (showDiagnosticsDialog) {
        AlertDialog(
            onDismissRequest = { showDiagnosticsDialog = false },
            title = { Text(context.getString(R.string.diagnostics)) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        diagnosticsText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            exportLogLauncher.launch("ReVocal-$appVersion-log.txt")
                        },
                    ) {
                        Text(context.getString(R.string.export_log))
                    }
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as ClipboardManager
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText("ReVocal diagnostics", diagnosticsText),
                            )
                            onShowNotice(context.getString(R.string.diagnostics_copied), false)
                        },
                    ) {
                        Text(context.getString(R.string.copy_diagnostics))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiagnosticsDialog = false }) {
                    Text(context.getString(R.string.close))
                }
            },
        )
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

private fun paletteLabel(palette: AccentPalette): Int = when (palette) {
    AccentPalette.SYSTEM -> R.string.accent_system
    AccentPalette.BLUE -> R.string.accent_blue
    AccentPalette.PURPLE -> R.string.accent_purple
    AccentPalette.GREEN -> R.string.accent_green
    AccentPalette.ORANGE -> R.string.accent_orange
    AccentPalette.PINK -> R.string.accent_pink
}

@Composable
private fun paletteColor(palette: AccentPalette): Color = when (palette) {
    AccentPalette.SYSTEM -> MaterialTheme.colorScheme.surface
    AccentPalette.BLUE -> Color(0xFF2878D0)
    AccentPalette.PURPLE -> Color(0xFF8061CA)
    AccentPalette.GREEN -> Color(0xFF388A54)
    AccentPalette.ORANGE -> Color(0xFFD98232)
    AccentPalette.PINK -> Color(0xFFC64F83)
}
 
@Composable
fun UpdateDownloadProgressDialog(
    version: String,
    progress: DownloadProgress?,
    fallbackTotalBytes: Long,
) {
    val context = LocalContext.current
    val totalBytes = progress?.totalBytes?.takeIf { it > 0L } ?: fallbackTotalBytes
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(
                if (version.isBlank()) context.getString(R.string.downloading_update_title)
                else context.getString(R.string.downloading_update_version, version),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (totalBytes > 0L && progress != null) {
                    val fraction = (progress.downloadedBytes.toFloat() / totalBytes.toFloat())
                        .coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        context.getString(
                            R.string.update_download_progress,
                            formatDownloadSize(progress.downloadedBytes),
                            formatDownloadSize(totalBytes),
                            (fraction * 100f).toInt(),
                        ),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    progress?.let {
                        Text(
                            context.getString(
                                R.string.update_downloaded_amount,
                                formatDownloadSize(it.downloadedBytes),
                            ),
                        )
                    }
                }
                progress?.let {
                    if (it.bytesPerSecond > 0L) {
                        Text(
                            context.getString(
                                R.string.update_download_speed,
                                formatDownloadSpeed(it.bytesPerSecond),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (it.etaSeconds >= 0L) {
                        Text(
                            context.getString(
                                R.string.estimated_remaining,
                                formatDownloadEta(it.etaSeconds, context.getString(R.string.seconds_short)),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        },
        confirmButton = {},
    )
}

private fun formatDownloadSpeed(bytesPerSecond: Long): String =
    String.format(
        java.util.Locale.getDefault(),
        "%.2f",
        bytesPerSecond.coerceAtLeast(0L) / (1024.0 * 1024.0),
    )

private fun formatDownloadEta(seconds: Long, secondsSuffix: String): String {
    val safeSeconds = seconds.coerceAtLeast(0L)
    val hours = safeSeconds / 3_600L
    val minutes = (safeSeconds % 3_600L) / 60L
    val remainingSeconds = safeSeconds % 60L
    return when {
        hours > 0L -> "%d:%02d:%02d".format(hours, minutes, remainingSeconds)
        minutes > 0L -> "%d:%02d".format(minutes, remainingSeconds)
        else -> "$remainingSeconds $secondsSuffix"
    }
}

private fun formatDownloadSize(bytes: Long): String =
    String.format(
        java.util.Locale.getDefault(),
        "%.1f",
        bytes.coerceAtLeast(0L) / (1024.0 * 1024.0),
    )

@Composable
fun UpdateConfirmationDialog(
    currentVersion: String,
    currentBuildDate: String,
    update: ReleaseUpdate,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(context.getString(R.string.update_confirmation_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    context.getString(R.string.current_version_info),
                    fontWeight = FontWeight.SemiBold,
                )
                InfoLine(context.getString(R.string.app_version), currentVersion)
                InfoLine(context.getString(R.string.build_date), currentBuildDate)
                androidx.compose.material3.HorizontalDivider()
                Text(
                    context.getString(R.string.update_release_info),
                    fontWeight = FontWeight.SemiBold,
                )
                InfoLine(context.getString(R.string.app_version), update.version)
                InfoLine(
                    context.getString(R.string.update_release_date),
                    update.publishedAt.substringBefore('T').ifBlank { "—" },
                )
                InfoLine(
                    context.getString(R.string.update_download_size),
                    formatApkSize(update.sizeBytes),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(context.getString(R.string.download_and_install_update))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(context.getString(R.string.not_now))
            }
        },
    )
}

private fun formatApkSize(sizeBytes: Long): String {
    val megabytes = sizeBytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
    return String.format(java.util.Locale.getDefault(), "%.1f MB", megabytes)
}
