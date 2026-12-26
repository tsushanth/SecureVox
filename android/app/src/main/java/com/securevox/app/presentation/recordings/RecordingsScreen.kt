package com.securevox.app.presentation.recordings

import com.securevox.app.util.mirrorInRtl
import com.securevox.app.presentation.theme.FavoriteAmber
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.securevox.app.whisper.DownloadState
import com.securevox.app.whisper.LiveCaption
import com.securevox.app.whisper.WhisperModel
import com.securevox.app.IncomingAction
import com.securevox.app.IncomingActions
import android.content.Context
import android.os.Build
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.securevox.app.util.MicPermission
import com.securevox.app.util.MicStep
import com.securevox.app.util.funnel.FunnelHooks
import com.securevox.app.util.funnel.InputVia
import com.securevox.app.util.funnel.NotifResult
import com.securevox.app.util.funnel.SetupEntry
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.funnel
import com.securevox.app.notify.NotificationPermission
import com.securevox.app.service.TranscriptionEta
import com.securevox.app.service.TranscriptionRun
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.securevox.app.presentation.components.AskEnjoyWhenSettled
import com.securevox.app.presentation.components.AskForRatingWhenSettled
import com.securevox.app.presentation.components.EnjoyMoment
import com.securevox.app.R
import com.securevox.app.data.model.Recording
import com.securevox.app.data.model.TranscriptionStatus
import com.securevox.app.presentation.theme.*
import com.securevox.app.service.MediaImportService
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsScreen(
    onOpenSetup: (SetupEntry) -> Unit,
    onRecordingClick: (String) -> Unit,
    onSettingsClick: () -> Unit,
    viewModel: RecordingsViewModel = viewModel()
) {
    val recordings by viewModel.recordings.collectAsState()
    val isRecording by viewModel.isRecording.collectAsState()
    val isPaused by viewModel.isPaused.collectAsState()
    val audioLevel by viewModel.audioLevel.collectAsState()
    val recordingDuration by viewModel.recordingDuration.collectAsState()
    val liveCaption by viewModel.liveCaption.collectAsState()
    val showModelUpgrade by viewModel.showModelUpgrade.collectAsState()
    val showReportsPrompt by viewModel.showReportsPrompt.collectAsState()
    val modelDownload by viewModel.downloadState.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val filter by viewModel.filter.collectAsState()
    val isImporting by viewModel.isImporting.collectAsState()
    val importError by viewModel.importError.collectAsState()
    val transcriptionProgressMap by viewModel.transcriptionProgress.collectAsState()
    val hasModel by viewModel.hasModel.collectAsState()

    // Recording state lives in AudioRecorderService, independent of this screen's
    // lifecycle — but backing out of the app while recording (this is the start
    // destination, so back = exit) skips the ViewModel-level bookkeeping in
    // stopRecording() (duration/fileSize update + kicking off transcription).
    // Intercept back while actively recording so the user explicitly stops first.
    var showBackDuringRecordingDialog by remember { mutableStateOf(false) }
    BackHandler(enabled = isRecording) {
        showBackDuringRecordingDialog = true
    }

    val context = LocalContext.current

    // Microphone permission is asked for when the user taps Record, with a reason first, and a way to the
    // system Settings page once Android will no longer show its own prompt.
    val prefs = remember { context.getSharedPreferences("securevox_prefs", Context.MODE_PRIVATE) }
    var showMicRationale by remember { mutableStateOf(false) }
    var showMicSettings by remember { mutableStateOf(false) }
    var showNeedModel by remember { mutableStateOf(false) }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        funnel().step(Step.MIC_RESULT, FunnelHooks.micResultFromDialog(granted))
        if (granted) {
            if (!isRecording) viewModel.startRecording()
        } else {
            Toast.makeText(context, R.string.mic_denied_toast, Toast.LENGTH_SHORT).show()
        }
    }

    // Notification permission (Android 13+): offered once, when the first transcription starts, with the reason first.
    // Declining never blocks anything; the transcript is simply not announced.
    var showNotifRationale by remember { mutableStateOf(false) }
    var showBackgroundGuide by remember { mutableStateOf(false) }

    // The rating ask, for a transcription that finished: only on the quiet list, with no question or dialog up. The
    // crash-report question counts only while its card is really on screen (it stays hidden behind the model offer).
    val finishedCount by viewModel.finishedCount.collectAsState()
    AskForRatingWhenSettled(
        successes = finishedCount,
        ready = !isRecording && !isImporting && !(showReportsPrompt && !showModelUpgrade) && !showBackDuringRecordingDialog &&
            !showMicRationale && !showMicSettings && !showNeedModel && !showNotifRationale && !showBackgroundGuide,
    )
    // "Enjoying SecureVox?": same quiet moment, after the rating ask has had its turn, and only in a session where a
    // transcription finished.
    AskEnjoyWhenSettled(
        successes = finishedCount,
        ready = !isRecording && !isImporting && !(showReportsPrompt && !showModelUpgrade) && !showBackDuringRecordingDialog &&
            !showMicRationale && !showMicSettings && !showNeedModel && !showNotifRationale && !showBackgroundGuide,
        placement = EnjoyMoment.PLACEMENT_LIST,
    )
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        funnel().step(Step.NOTIF_PERMISSION, FunnelHooks.notifResultFromDialog(granted))
        com.securevox.app.notify.NotifyCounters.permissionFromDialog(granted)
    }
    fun offerNotifications() {
        val granted = Build.VERSION.SDK_INT < NotificationPermission.FIRST_SDK_WITH_PERMISSION ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (NotificationPermission.shouldOffer(Build.VERSION.SDK_INT, granted, prefs.getBoolean(KEY_NOTIF_ASKED, false))) {
            showNotifRationale = true
        }
    }

    // The first time a transcription is queued (a recording stopped with audio, or a file imported), explain the
    // notification and ask. An accidental empty recording queues nothing, so it never triggers this.
    // Then, once and only on a phone maker that stops background apps (Xiaomi/Redmi/POCO, Huawei, Oppo, Vivo, Samsung),
    // the short guide to Autostart and battery settings, so a long transcription is not killed partway.
    LaunchedEffect(Unit) {
        viewModel.transcriptionQueued.collect {
            offerNotifications()
            if (com.securevox.app.background.BackgroundGuide.takePrompt(context)) showBackgroundGuide = true
        }
    }
    // A note that will run in the background says so, with how long it should take.
    LaunchedEffect(Unit) {
        viewModel.scheduled.collect { s ->
            val text = when (s.start) {
                com.securevox.app.speed.StartExpectation.WAITS_FOR_CHARGER -> context.getString(R.string.speed_queued_charger)
                com.securevox.app.speed.StartExpectation.WAITS_FOR_BATTERY -> context.getString(R.string.speed_queued_battery)
                com.securevox.app.speed.StartExpectation.WAITS_FOR_STORAGE -> context.getString(R.string.speed_queued_storage)
                com.securevox.app.speed.StartExpectation.WAITS_FOR_SAVER_OFF -> context.getString(R.string.speed_queued_saver)
                com.securevox.app.speed.StartExpectation.QUEUED_BEHIND -> context.getString(R.string.speed_queued_behind)
                com.securevox.app.speed.StartExpectation.IMMEDIATE ->
                    if (s.mode == com.securevox.app.speed.TranscriptionMode.BACKGROUND && s.etaMinutes != null) context.getString(R.string.speed_queued_eta, s.etaMinutes) else null
            }
            if (text != null && s.mode == com.securevox.app.speed.TranscriptionMode.BACKGROUND) Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }
    LaunchedEffect(Unit) {
        viewModel.nothingRecorded.collect {
            Toast.makeText(context, R.string.nothing_recorded_toast, Toast.LENGTH_SHORT).show()
        }
    }

    fun beginRecording() {
        if (!hasModel) {
            funnel().step(Step.RECORD_BLOCKED_NO_MODEL, InputVia.RECORD)
            showNeedModel = true
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val rationale = context.findActivity()?.let {
            androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO)
        } ?: false
        val micStep = MicPermission.decide(granted, rationale, prefs.getBoolean(KEY_MIC_ASKED, false))
        FunnelHooks.micResultForTap(micStep)?.let { funnel().step(Step.MIC_RESULT, it) }
        when (micStep) {
            MicStep.PROCEED -> if (!isRecording) viewModel.startRecording()
            MicStep.EXPLAIN_THEN_ASK -> {
                funnel().step(Step.MIC_RATIONALE_SHOWN)
                showMicRationale = true
            }
            MicStep.OPEN_SETTINGS -> showMicSettings = true
        }
    }

    // Files shared into the app and launches from the tile or shortcut. The screen is only
    // composed once the app lock and first-run setup are out of the way, so this is the
    // right place to act on them.
    val incoming by IncomingActions.pending.collectAsState()
    LaunchedEffect(incoming) {
        val action = incoming ?: return@LaunchedEffect
        when (action) {
            // A shared file is always imported; without a model it waits for Retry once one is installed.
            is IncomingAction.ImportMedia -> viewModel.importMedia(action.uri, InputVia.IMPORT_SHARE)
            IncomingAction.StartRecording -> beginRecording()
            // Handled by the navigation host, which can open the recording from any screen.
            is IncomingAction.OpenRecording -> return@LaunchedEffect
        }
        IncomingActions.consume(action)
    }

    if (showMicRationale) {
        AlertDialog(
            onDismissRequest = {
                funnel().step(Step.MIC_RATIONALE_CANCELLED)
                showMicRationale = false
            },
            title = { Text(stringResource(R.string.mic_rationale_title)) },
            text = { Text(stringResource(R.string.mic_rationale_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showMicRationale = false
                    prefs.edit().putBoolean(KEY_MIC_ASKED, true).apply()
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text(stringResource(R.string.mic_rationale_continue)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    funnel().step(Step.MIC_RATIONALE_CANCELLED)
                    showMicRationale = false
                }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (showNotifRationale) {
        // Asked once: whichever button is tapped, we do not raise this again.
        AlertDialog(
            onDismissRequest = {
                funnel().step(Step.NOTIF_PERMISSION, NotifResult.NOT_NOW)
                com.securevox.app.notify.NotifyCounters.permissionNotNow()
                showNotifRationale = false
                prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
            },
            title = { Text(stringResource(R.string.notif_rationale_title)) },
            text = { Text(stringResource(R.string.notif_rationale_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showNotifRationale = false
                    prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }) { Text(stringResource(R.string.mic_rationale_continue)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    funnel().step(Step.NOTIF_PERMISSION, NotifResult.NOT_NOW)
                    com.securevox.app.notify.NotifyCounters.permissionNotNow()
                    showNotifRationale = false
                    prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
                }) { Text(stringResource(R.string.not_now)) }
            }
        )
    }

    // Never stacked on the notification question: it waits until that one is answered.
    if (showBackgroundGuide && !showNotifRationale) {
        com.securevox.app.background.BackgroundGuideDialog(onDismiss = { showBackgroundGuide = false })
    }

    if (showMicSettings) {
        AlertDialog(
            onDismissRequest = { showMicSettings = false },
            title = { Text(stringResource(R.string.mic_denied_title)) },
            text = { Text(stringResource(R.string.mic_denied_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showMicSettings = false
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text(stringResource(R.string.mic_open_settings)) }
            },
            dismissButton = {
                TextButton(onClick = { showMicSettings = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (showNeedModel) {
        AlertDialog(
            onDismissRequest = { showNeedModel = false },
            title = { Text(stringResource(R.string.no_model_dialog_title)) },
            text = { Text(stringResource(R.string.no_model_dialog_body, WhisperModel.TINY.sizeMB)) },
            confirmButton = {
                TextButton(onClick = { showNeedModel = false; onOpenSetup(SetupEntry.RECORD_TAP) }) {
                    Text(stringResource(R.string.no_model_banner_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showNeedModel = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    var showSearch by remember { mutableStateOf(false) }

    // File picker launcher
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.importMedia(it, InputVia.IMPORT_PICKER) }
    }

    Scaffold(
        topBar = {
            if (showSearch) {
                SearchBar(
                    query = searchQuery,
                    onQueryChange = { viewModel.setSearchQuery(it) },
                    onClose = {
                        showSearch = false
                        viewModel.setSearchQuery("")
                    }
                )
            } else {
                TopAppBar(
                    title = {
                        Column {
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                            // The product's promise, stated where it is always visible.
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                                Text(
                                    text = stringResource(R.string.on_device_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (hasModel) filePickerLauncher.launch(MediaImportService.getSupportedMimeTypes())
                                else {
                                    funnel().step(Step.RECORD_BLOCKED_NO_MODEL, InputVia.IMPORT_PICKER)
                                    showNeedModel = true
                                }
                            },
                            enabled = !isImporting
                        ) {
                            Icon(Icons.Default.FileOpen, contentDescription = stringResource(R.string.import_media))
                        }
                        IconButton(onClick = onSettingsClick) {
                            Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
                        }
                    }
                )
            }
        },
        floatingActionButton = {
            if (!isRecording) {
                RecordButton(
                    audioLevel = audioLevel,
                    onClick = { beginRecording() }
                )
            }
        },
        floatingActionButtonPosition = FabPosition.Center
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!showSearch) {
                SearchPill(onClick = { showSearch = true })
            }

            // Recording indicator
            if (isRecording) {
                RecordingIndicator(
                    duration = recordingDuration,
                    audioLevel = audioLevel,
                    isPaused = isPaused,
                    caption = liveCaption,
                    onPause = { viewModel.pauseRecording() },
                    onResume = { viewModel.resumeRecording() },
                    onStop = { viewModel.stopRecording() }
                )
            }

            if (!hasModel) {
                NoModelBanner(
                    downloading = modelDownload as? DownloadState.Downloading,
                    onSetup = { onOpenSetup(SetupEntry.BANNER) }
                )
            }

            if (showModelUpgrade && !isRecording && hasModel) {
                ModelUpgradeCard(
                    downloading = modelDownload as? DownloadState.Downloading,
                    onUpgrade = { viewModel.upgradeToBase() },
                    onDismiss = { viewModel.dismissModelUpgrade() }
                )
            }

            // Speed of this phone for transcription: measured once in the background; one line only if that turned live captions off.
            com.securevox.app.speed.LiveCaptionsNote(enabled = !isRecording && hasModel && !showModelUpgrade)

            // One-time question about anonymous crash reports; not stacked on top of the model upgrade card.
            if (showReportsPrompt && !isRecording && !showModelUpgrade) {
                ReportsPromptCard(
                    onTurnOn = { viewModel.answerReportsPrompt(true) },
                    onNoThanks = { viewModel.answerReportsPrompt(false) }
                )
            }

            // Importing indicator
            if (isImporting) {
                val importProgress by viewModel.importProgress.collectAsState()
                ImportingIndicator(progress = importProgress)
            }

            // Filter tabs
            FilterTabs(
                currentFilter = filter,
                onFilterSelected = { viewModel.setFilter(it) }
            )

            // Recordings list
            if (recordings.isEmpty() && !isRecording) {
                EmptyState(
                    isFavoritesFilter = filter == RecordingsFilter.FAVORITES,
                    hasSearchQuery = searchQuery.isNotBlank()
                )
            } else {
                // A recording added at the top would otherwise stay above the viewport (the list keeps the
                // row that was first, by key, in place), so the one the user just made would be invisible.
                val listState = rememberLazyListState()
                val newestId = recordings.firstOrNull()?.id
                LaunchedEffect(newestId) {
                    if (listState.firstVisibleItemIndex <= 1) listState.scrollToItem(0)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = 100.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    items(recordings, key = { it.id }) { recording ->
                        SwipeableRecordingItem(
                            recording = recording,
                            transcriptionRun = transcriptionProgressMap[recording.id],
                            onClick = { onRecordingClick(recording.id) },
                            onDelete = { viewModel.deleteRecording(recording) },
                            onToggleFavorite = { viewModel.toggleFavorite(recording) },
                            onRetryTranscription = { viewModel.retryTranscription(recording) }
                        )
                    }
                }
            }
        }
    }

    // Import error dialog
    importError?.let { error ->
        AlertDialog(
            onDismissRequest = { viewModel.clearImportError() },
            title = { Text(stringResource(R.string.import_failed_title)) },
            text = { Text(error) },
            confirmButton = {
                TextButton(onClick = { viewModel.clearImportError() }) {
                    Text(stringResource(R.string.ok))
                }
            }
        )
    }

    // Back-while-recording confirmation
    if (showBackDuringRecordingDialog) {
        AlertDialog(
            onDismissRequest = { showBackDuringRecordingDialog = false },
            title = { Text(stringResource(R.string.stop_recording_before_leaving_title)) },
            text = { Text(stringResource(R.string.stop_recording_before_leaving_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.stopRecording()
                        showBackDuringRecordingDialog = false
                    }
                ) {
                    Text(stringResource(R.string.stop_recording))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBackDuringRecordingDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

private const val KEY_MIC_ASKED = "mic_permission_asked"
private const val KEY_NOTIF_ASKED = "notification_permission_asked"

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Shown while no speech model is installed: says why recording is held back and how to fix it. */
@Composable
private fun NoModelBanner(downloading: DownloadState.Downloading?, onSetup: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.no_model_banner_title),
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(Modifier.height(4.dp))
            if (downloading != null) {
                Text(
                    text = stringResource(R.string.no_model_banner_downloading, downloading.progressPercent),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = downloading.progress, modifier = Modifier.fillMaxWidth())
            } else {
                Text(
                    text = stringResource(R.string.no_model_banner_body, WhisperModel.TINY.sizeMB),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = onSetup) { Text(stringResource(R.string.no_model_banner_action)) }
            }
        }
    }
}

@Composable
private fun SearchPill(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.search_recordings),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

@Composable
private fun ModelUpgradeCard(
    downloading: DownloadState.Downloading?,
    onUpgrade: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.upgrade_model_title),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.upgrade_model_body, WhisperModel.BASE.sizeMB),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        if (downloading != null) {
            LinearProgressIndicator(
                progress = downloading.progress,
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onUpgrade) { Text(stringResource(R.string.upgrade_model_action)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.upgrade_model_dismiss)) }
            }
        }
    }
}

@Composable
private fun ReportsPromptCard(onTurnOn: () -> Unit, onNoThanks: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.reports_prompt_title),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.reports_prompt_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        // Equal weight on purpose: same button style and width, neither one preselected or visually favoured.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onTurnOn, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.reports_prompt_accept)) }
            OutlinedButton(onClick = onNoThanks, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.reports_prompt_decline)) }
        }
    }
}

@Composable
private fun ImportingIndicator(progress: Float) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.importing_media),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = if (progress > 0f) "${(progress * 100).toInt()}%" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            if (progress > 0f) {
                LinearProgressIndicator(
                    progress = progress,
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f)
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f)
                )
            }
        }
    }
}

@Composable
private fun RecordButton(
    audioLevel: Float,
    onClick: () -> Unit
) {
    // Coral, not lavender: coral is reserved for "recording is live" throughout
    // this screen, lavender for playback/resume. Matches Recorder's own record
    // button, which is never the same color as its Play/Resume controls.
    LargeFloatingActionButton(
        onClick = onClick,
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.secondary,
        contentColor = MaterialTheme.colorScheme.onSecondary
    ) {
        Icon(
            imageVector = Icons.Default.Mic,
            contentDescription = stringResource(R.string.start_recording),
            modifier = Modifier.size(32.dp)
        )
    }
}

/** The last few lines of live text: settled words in full colour, the phrase still forming dimmer. */
@Composable
private fun LiveCaptionText(caption: LiveCaption) {
    val settled = MaterialTheme.colorScheme.onSurface
    val forming = MaterialTheme.colorScheme.onSurfaceVariant
    // Clip from the front, at a word boundary, so the newest words are always the ones shown.
    val full = listOf(caption.committed, caption.partial).filter { it.isNotEmpty() }.joinToString(" ")
    val dropped = (full.length - 150).coerceAtLeast(0)
    val start = if (dropped == 0) 0 else full.indexOf(' ', dropped).let { if (it < 0) dropped else it + 1 }
    val committedEnd = caption.committed.length
    Text(
        text = buildAnnotatedString {
            val visible = full.substring(start)
            val settledLen = (committedEnd - start).coerceIn(0, visible.length)
            withStyle(SpanStyle(color = settled)) { append(visible.substring(0, settledLen)) }
            withStyle(SpanStyle(color = forming)) { append(visible.substring(settledLen)) }
        },
        style = TranscriptStyle.copy(fontSize = 17.sp, lineHeight = 26.sp),
        maxLines = 4,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun RecordingIndicator(
    duration: Long,
    audioLevel: Float,
    isPaused: Boolean,
    caption: LiveCaption,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isPaused) {
                    val alpha by rememberInfiniteTransition(label = "dot").animateFloat(
                        initialValue = 1f,
                        targetValue = 0.3f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(500),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "dot"
                    )
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondary.copy(alpha = alpha))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                    )
                }
                Text(
                    text = if (isPaused) "Paused" else stringResource(R.string.recording_label),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatDuration(duration),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Real live amplitude, not decorative: this is the same audioLevel
            // stream driving the record button's pulse, rendered the way
            // Recorder renders its own live waveform during active recording.
            LiveWaveform(audioLevel = audioLevel, isPaused = isPaused)

            if (!caption.isEmpty) {
                Spacer(modifier = Modifier.height(16.dp))
                LiveCaptionText(caption)
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    onClick = if (isPaused) onResume else onPause,
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (isPaused) "Resume" else "Pause",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
                Surface(
                    onClick = onStop,
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.stop_recording),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
            }
        }
    }
}

/**
 * Live amplitude bars, one new bar appended per composition tick while
 * recording. Heights come directly from [audioLevel] — the same value already
 * driving the record button — not a decorative placeholder.
 */
@Composable
private fun LiveWaveform(audioLevel: Float, isPaused: Boolean) {
    val barCount = 40
    val levels = remember { mutableStateListOf<Float>().apply { repeat(barCount) { add(0f) } } }

    LaunchedEffect(audioLevel, isPaused) {
        if (!isPaused) {
            levels.removeAt(0)
            levels.add(audioLevel.coerceIn(0f, 1f))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        levels.forEach { level ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 3.dp)
                    .fillMaxHeight(fraction = (0.08f + level * 0.92f).coerceIn(0.08f, 1f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (isPaused) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.secondary)
            )
        }
    }
}

@Composable
private fun TranscriptionStatusChip(status: TranscriptionStatus) {
    // PENDING is neutral, not coral — coral means "live/destructive" everywhere
    // else in this app, and a queued transcription is neither.
    val (text, color) = when (status) {
        TranscriptionStatus.PENDING -> stringResource(R.string.status_pending) to MaterialTheme.colorScheme.onSurfaceVariant
        TranscriptionStatus.IN_PROGRESS -> stringResource(R.string.status_processing) to MaterialTheme.colorScheme.primary
        TranscriptionStatus.COMPLETED -> stringResource(R.string.status_done) to MaterialTheme.colorScheme.primary
        TranscriptionStatus.FAILED -> stringResource(R.string.status_failed) to MaterialTheme.colorScheme.error
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.16f)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit
) {
    TopAppBar(
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.search_recordings)) },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                modifier = Modifier.fillMaxWidth()
            )
        },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.close_search), modifier = Modifier.mirrorInRtl())
            }
        },
        actions = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.clear))
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterTabs(
    currentFilter: RecordingsFilter,
    onFilterSelected: (RecordingsFilter) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Selection uses lavender explicitly rather than the default FilterChip
        // color (which reads colorScheme.secondary — coral here) — coral is
        // reserved for record/live/destructive, and "this filter is active" is
        // neither.
        val selectedChipColors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
            selectedLabelColor = MaterialTheme.colorScheme.primary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary
        )
        FilterChip(
            selected = currentFilter == RecordingsFilter.ALL,
            onClick = { onFilterSelected(RecordingsFilter.ALL) },
            label = { Text(stringResource(R.string.filter_all)) },
            shape = RoundedCornerShape(50),
            colors = selectedChipColors,
            leadingIcon = if (currentFilter == RecordingsFilter.ALL) {
                { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
            } else null
        )
        FilterChip(
            selected = currentFilter == RecordingsFilter.FAVORITES,
            onClick = { onFilterSelected(RecordingsFilter.FAVORITES) },
            label = { Text(stringResource(R.string.filter_favorites)) },
            shape = RoundedCornerShape(50),
            colors = selectedChipColors,
            leadingIcon = {
                Icon(
                    if (currentFilter == RecordingsFilter.FAVORITES) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
        )
    }
}

@Composable
private fun SwipeableRecordingItem(
    recording: Recording,
    transcriptionRun: TranscriptionRun?,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRetryTranscription: () -> Unit = {}
) {
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }

    val rule = MaterialTheme.colorScheme.outlineVariant
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .drawBehind {
                drawLine(
                    color = rule,
                    start = Offset(0f, size.height),
                    end = Offset(size.width, size.height),
                    strokeWidth = 1.dp.toPx()
                )
            },
        shape = RectangleShape,
        color = Color.Transparent
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = recording.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (recording.isFavorite) {
                            Icon(
                                Icons.Default.Star,
                                contentDescription = stringResource(R.string.favorite),
                                tint = FavoriteAmber,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatDuration(recording.duration),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = formatDate(recording.createdAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TranscriptionStatusChip(recording.transcriptionStatus)

                    // Retry button for failed or stuck-in-progress transcriptions
                    val canRetry = recording.transcriptionStatus == TranscriptionStatus.FAILED ||
                        (recording.transcriptionStatus == TranscriptionStatus.IN_PROGRESS && transcriptionRun == null)
                    if (canRetry) {
                        IconButton(onClick = onRetryTranscription) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.retry_transcription),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    // Favorite button
                    IconButton(onClick = onToggleFavorite) {
                        Icon(
                            if (recording.isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = if (recording.isFavorite) stringResource(R.string.remove_from_favorites) else stringResource(R.string.add_to_favorites),
                            tint = if (recording.isFavorite) FavoriteAmber else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Delete button
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = stringResource(R.string.delete),
                            tint = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }

            // Transcription progress bar
            if (recording.transcriptionStatus == TranscriptionStatus.IN_PROGRESS) {
                val progress = transcriptionRun?.progress

                // Re-evaluated every 15 s so "min left" keeps moving; the start time comes from the worker, so
                // it does not reset when this row is recomposed or scrolled back into view.
                var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
                LaunchedEffect(recording.id) {
                    while (true) {
                        kotlinx.coroutines.delay(15_000)
                        nowMs = System.currentTimeMillis()
                    }
                }

                val statusText = when (val estimate = TranscriptionEta.estimate(transcriptionRun, nowMs, recording.duration)) {
                    is TranscriptionEta.Estimate.Left ->
                        stringResource(R.string.transcribing_progress_left, progress ?: 0, estimate.minutes)
                    is TranscriptionEta.Estimate.Total ->
                        stringResource(R.string.transcribing_estimate_total, estimate.minutes)
                    TranscriptionEta.Estimate.Unknown ->
                        if (progress != null && progress > 0) stringResource(R.string.transcribing_progress, progress)
                        else stringResource(R.string.transcribing)
                }

                if (progress != null && progress > 0) {
                    LinearProgressIndicator(
                        progress = progress / 100f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                        color = MaterialTheme.colorScheme.tertiary
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, bottom = 12.dp)
                )
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.delete_recording_title)) },
            text = { Text(stringResource(R.string.delete_recording_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete()
                        showDeleteDialog = false
                    }
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun EmptyState(
    isFavoritesFilter: Boolean = false,
    hasSearchQuery: Boolean = false
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                when {
                    hasSearchQuery -> Icons.Default.SearchOff
                    isFavoritesFilter -> Icons.Default.StarBorder
                    else -> Icons.Default.Mic
                },
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
            Text(
                text = when {
                    hasSearchQuery -> stringResource(R.string.no_recordings_found)
                    isFavoritesFilter -> stringResource(R.string.no_favorites_yet)
                    else -> stringResource(R.string.no_recordings_yet)
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = when {
                    hasSearchQuery -> stringResource(R.string.try_different_search)
                    isFavoritesFilter -> stringResource(R.string.tap_star_to_favorite)
                    else -> stringResource(R.string.tap_mic_to_start)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
    }
}

private fun formatDuration(millis: Long): String {
    val seconds = (millis / 1000) % 60
    val minutes = (millis / (1000 * 60)) % 60
    val hours = millis / (1000 * 60 * 60)

    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%d:%02d", minutes, seconds)
    }
}

private fun formatDate(timestamp: Long): String {
    val locale = Locale.getDefault()
    val sdf = SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd"), locale)
    return sdf.format(Date(timestamp))
}
