package com.freetushkan.revocal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.freetushkan.revocal.R
import com.freetushkan.revocal.audio.AiQueueStatus
import com.freetushkan.revocal.audio.AiQueueTask
import com.freetushkan.revocal.data.AppLanguage
import com.freetushkan.revocal.data.Track
import com.freetushkan.revocal.data.TrackSortOrder
import java.text.SimpleDateFormat
import java.util.Date

/**
 * The history holds original sources only. Tapping an entry opens its player directly.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    language: AppLanguage,
    history: List<Track>,
    historySortOrder: TrackSortOrder,
    aiQueue: List<AiQueueTask>,
    onHistorySortOrderChange: (TrackSortOrder) -> Unit,
    onPickFile: () -> Unit,
    onOpenTrack: (Track) -> Unit,
    onDeleteFromHistory: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var trackPendingDelete by remember { mutableStateOf<Track?>(null) }

    trackPendingDelete?.let { track ->
        AlertDialog(
            onDismissRequest = { trackPendingDelete = null },
            title = { Text(context.getString(R.string.delete_library_track_title)) },
            text = { Text(context.getString(R.string.delete_library_track_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteFromHistory(track.uri)
                        trackPendingDelete = null
                    },
                ) {
                    Text(context.getString(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { trackPendingDelete = null }) {
                    Text(context.getString(R.string.cancel))
                }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "ReVocal",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = context.getString(R.string.settings),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val gradient = Brush.linearGradient(
                listOf(Color(0xFF6A5BFF), Color(0xFFB44BF0), Color(0xFFFF5FA3)),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(gradient)
                    .padding(24.dp),
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.18f),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = Color.White,
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                text = context.getString(R.string.revocal_description),
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = context.getString(R.string.revocal_main_functions),
                                color = Color.White.copy(alpha = 0.75f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = context.getString(R.string.open_track_intro),
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(18.dp))
                    Button(
                        onClick = onPickFile,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            context.getString(R.string.choose_audio_file),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            if (aiQueue.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = context.getString(R.string.ai_processing_queue),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            aiQueue.forEachIndexed { index, task ->
                                val taskTrack = history.firstOrNull { it.uri == task.uri }
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .clickable(enabled = taskTrack != null) {
                                            taskTrack?.let(onOpenTrack)
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.MusicNote,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = task.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        when (task.status) {
                                            AiQueueStatus.PROCESSING -> {
                                                Text(
                                                    text = context.getString(R.string.ai_queue_processing),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                LinearProgressIndicator(
                                                    progress = { task.progress.coerceIn(0f, 1f) },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                            AiQueueStatus.FINALIZING -> {
                                                Text(
                                                    text = context.getString(R.string.ai_queue_finalizing),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            AiQueueStatus.WAITING -> {
                                                val ahead = aiQueue.take(index)
                                                    .count { it.status == AiQueueStatus.WAITING }
                                                Text(
                                                    text = context.getString(R.string.ai_waiting_in_queue, ahead + 1),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = context.getString(R.string.recent_files),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Box {
                    TextButton(onClick = { sortMenuExpanded = true }) {
                        Text(context.getString(R.string.sort_history))
                        Icon(Icons.Default.ExpandMore, contentDescription = null)
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(context.getString(R.string.sort_by_added)) },
                            leadingIcon = {
                                if (historySortOrder == TrackSortOrder.ADDED) {
                                    Icon(Icons.Default.Check, contentDescription = null)
                                }
                            },
                            onClick = {
                                sortMenuExpanded = false
                                onHistorySortOrderChange(TrackSortOrder.ADDED)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(context.getString(R.string.sort_by_last_opened)) },
                            leadingIcon = {
                                if (historySortOrder == TrackSortOrder.LAST_OPENED) {
                                    Icon(Icons.Default.Check, contentDescription = null)
                                }
                            },
                            onClick = {
                                sortMenuExpanded = false
                                onHistorySortOrderChange(TrackSortOrder.LAST_OPENED)
                            },
                        )
                    }
                }
            }

            if (history.isEmpty()) {
                Text(
                    text = context.getString(R.string.no_files_yet),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                history.forEach { track ->
                    HistoryItem(
                        language = language,
                        track = track,
                        historySortOrder = historySortOrder,
                        onClick = { onOpenTrack(track) },
                        onDelete = { trackPendingDelete = track },
                        deleteEnabled = aiQueue.none { it.uri == track.uri },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun HistoryItem(
    language: AppLanguage,
    track: Track,
    historySortOrder: TrackSortOrder,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    deleteEnabled: Boolean,
) {
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                modifier = Modifier.size(40.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val lastOpenedAt = track.lastOpenedAt.takeIf { it > 0L }
                val showLastOpenedAt = historySortOrder == TrackSortOrder.LAST_OPENED &&
                    lastOpenedAt != null
                val date = if (showLastOpenedAt) lastOpenedAt!! else track.addedAt
                Text(
                    text = context.getString(
                        if (showLastOpenedAt) R.string.history_last_opened_at else R.string.history_added_at,
                        formatDate(date, language),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete, enabled = deleteEnabled) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = context.getString(R.string.remove_from_history),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun formatDate(ts: Long, language: AppLanguage): String =
    SimpleDateFormat("d MMMM, HH:mm", language.locale()).format(Date(ts))

