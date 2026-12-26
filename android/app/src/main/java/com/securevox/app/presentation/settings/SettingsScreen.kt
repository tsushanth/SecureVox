package com.securevox.app.presentation.settings

import com.securevox.app.util.mirrorInRtl
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.core.content.FileProvider
import com.securevox.app.util.CrashLogger
import com.securevox.app.util.FailureReporter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import android.widget.Toast
import com.securevox.app.AppLock
import com.securevox.app.speakers.SpeakerLabels
import com.securevox.app.R
import com.securevox.app.util.MemoryPolicy
import com.securevox.app.util.funnel.FunnelHolder
import com.securevox.app.util.funnel.LedgerSummary
import com.securevox.app.util.funnel.ProblemReportText
import com.securevox.app.util.funnel.Step
import com.securevox.app.util.funnel.funnel
import java.time.ZoneId
import com.securevox.app.whisper.DownloadState
import com.securevox.app.whisper.label
import com.securevox.app.whisper.LanguageAdvice
import com.securevox.app.whisper.LanguageQuality
import com.securevox.app.whisper.ModelInfo
import com.securevox.app.whisper.WhisperLanguage
import com.securevox.app.whisper.WhisperModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToFAQ: () -> Unit = {},
    onNavigateToCustomDictionary: () -> Unit = {},
    onNavigateToOnThisPhone: () -> Unit = {},
    viewModel: SettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val availableModels by viewModel.availableModels.collectAsState()
    val downloadState by viewModel.downloadState.collectAsState()
    val selectedModel by viewModel.selectedModel.collectAsState()
    val selectedLanguage by viewModel.selectedLanguage.collectAsState()
    val storageUsed by viewModel.storageUsed.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()

    val appLockEnabled by viewModel.appLockEnabled.collectAsState()
    val labelSpeakersEnabled by viewModel.labelSpeakersEnabled.collectAsState()
    val speakerModelProgress by viewModel.speakerModelProgress.collectAsState()
    val speakerModelError by viewModel.speakerModelError.collectAsState()
    val settingsContext = LocalContext.current
    var showLicenses by remember { mutableStateOf(false) }
    if (showLicenses) LicensesSheet(onDismiss = { showLicenses = false })

    var showLanguageDialog by remember { mutableStateOf(false) }
    var showBackgroundGuide by remember { mutableStateOf(false) }
    if (showBackgroundGuide) com.securevox.app.background.BackgroundGuideDialog(onDismiss = { showBackgroundGuide = false })
    var showThemeDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.back), modifier = Modifier.mirrorInRtl())
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Transcription Section
            item {
                Text(
                    text = stringResource(R.string.section_transcription_model),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            // The Hindi-only compact model (when the catalogue has it switched on) is listed for Hindi and Auto-detect only.
            items(availableModels.filter { com.securevox.app.whisper.ModelCatalogue.listedFor(it.model, selectedLanguage) }) { modelInfo ->
                ModelCard(
                    modelInfo = modelInfo,
                    isSelected = modelInfo.model == selectedModel,
                    downloadState = downloadState,
                    onSelect = { viewModel.selectModel(modelInfo.model) },
                    onDownload = { viewModel.downloadModel(modelInfo.model) },
                    onDelete = { viewModel.deleteModel(modelInfo.model) },
                    onCancelDownload = { viewModel.cancelDownload() }
                )
            }

            // Language Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.section_language),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                SettingsCard(
                    title = stringResource(R.string.transcription_language),
                    subtitle = selectedLanguage.label(),
                    icon = Icons.Default.Language,
                    onClick = { showLanguageDialog = true }
                )
            }

            val languageAdvice = LanguageQuality.adviceFor(
                selectedLanguage, selectedModel,
                availableModels.filter { it.isDownloaded }.map { it.model }.toSet()
            )
            if (languageAdvice != null) {
                item {
                    LanguageQualityNote(
                        language = selectedLanguage,
                        selectedModel = selectedModel,
                        advice = languageAdvice,
                        onSwitch = { viewModel.selectModel(languageAdvice.recommended) }
                    )
                }
            }

            // Transcription Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.section_transcription),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                SettingsCard(
                    title = stringResource(R.string.custom_dictionary),
                    subtitle = stringResource(R.string.custom_dictionary_subtitle),
                    icon = Icons.Default.Book,
                    onClick = onNavigateToCustomDictionary
                )
            }

            // Speech engines (engines package): self-contained block, kept apart from the language/model cards.
            item { EngineSettingsSection(selectedLanguage.code, selectedLanguage.label()) }

            // How fast this phone is for transcription: instant or background, the speed test, batch-job options.
            item { com.securevox.app.speed.SpeedSettingsSection() }

            // Autostart and battery settings, so the phone does not stop a transcription that runs in the background.
            item {
                val ignoring = com.securevox.app.background.rememberIgnoringBatteryOptimizations()
                SettingsCard(
                    title = stringResource(R.string.bg_guide_settings_title),
                    subtitle = stringResource(if (ignoring) R.string.bg_guide_status_ok else R.string.bg_guide_status_restricted),
                    icon = Icons.Default.BatteryChargingFull,
                    onClick = { showBackgroundGuide = true }
                )
            }

            // Recording Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.section_recording),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            if (SpeakerLabels.AVAILABLE) item {
                SettingsToggleCard(
                    title = stringResource(R.string.label_speakers),
                    subtitle = when {
                        speakerModelProgress != null ->
                            stringResource(R.string.label_speakers_downloading, ((speakerModelProgress ?: 0f) * 100).toInt())
                        speakerModelError != null ->
                            stringResource(R.string.label_speakers_failed, speakerModelError ?: "")
                        else -> stringResource(R.string.label_speakers_subtitle)
                    },
                    icon = Icons.Default.RecordVoiceOver,
                    checked = labelSpeakersEnabled,
                    onCheckedChange = { if (speakerModelProgress == null) viewModel.setLabelSpeakersEnabled(it) }
                )
            }

            item {
                // The one captions switch. Automatic (the default) turns it off on a phone that cannot keep up, and says so here.
                val captions = com.securevox.app.speed.rememberLiveCaptions()
                SettingsToggleCard(
                    title = stringResource(R.string.live_captions),
                    subtitle = stringResource(R.string.live_captions_subtitle),
                    icon = Icons.Default.ClosedCaption,
                    checked = captions.checked,
                    onCheckedChange = captions.set
                )
                if (captions.showSlowNote) {
                    com.securevox.app.speed.SlowPhoneNote(captions, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            }

            item {
                // Off switch for the "Transcript ready" notice (the system's own notification settings still apply too).
                val ctx = androidx.compose.ui.platform.LocalContext.current
                var readyOn by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(com.securevox.app.notify.NotifyCounters.readyEnabled(ctx)) }
                SettingsToggleCard(
                    title = stringResource(R.string.notif_ready_title),
                    subtitle = stringResource(R.string.notif_channel_ready_description),
                    icon = Icons.Default.Notifications,
                    checked = readyOn,
                    onCheckedChange = { on -> readyOn = on; com.securevox.app.notify.NotifyCounters.setReadyEnabled(ctx, on) }
                )
            }

            // Data Management Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.section_data_management),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                SettingsToggleCard(
                    title = stringResource(R.string.app_lock),
                    subtitle = stringResource(R.string.app_lock_subtitle),
                    icon = Icons.Default.Lock,
                    checked = appLockEnabled,
                    onCheckedChange = { wantOn ->
                        if (wantOn && !AppLock.isAvailable(settingsContext)) {
                            Toast.makeText(settingsContext, R.string.app_lock_unavailable, Toast.LENGTH_LONG).show()
                        } else {
                            viewModel.setAppLockEnabled(wantOn)
                        }
                    }
                )
            }

            // Appearance Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.section_appearance),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                SettingsCard(
                    title = stringResource(R.string.theme),
                    subtitle = stringResource(themeMode.labelRes),
                    icon = Icons.Default.Palette,
                    onClick = { showThemeDialog = true }
                )
            }

            // Storage Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.section_storage),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.models_storage),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = Formatter.formatFileSize(context, storageUsed),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // About Section
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.section_about),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            item {
                SettingsCard(
                    title = stringResource(R.string.faq_and_help),
                    subtitle = stringResource(R.string.faq_subtitle),
                    icon = Icons.Default.HelpOutline,
                    onClick = onNavigateToFAQ
                )
            }

            item {
                SettingsCard(
                    title = stringResource(R.string.funnel_settings_title),
                    subtitle = stringResource(R.string.funnel_settings_subtitle),
                    icon = Icons.Default.Insights,
                    onClick = onNavigateToOnThisPhone
                )
            }

            item {
                SettingsCard(
                    title = stringResource(R.string.send_feedback),
                    subtitle = stringResource(R.string.send_feedback_subtitle),
                    icon = Icons.Default.Feedback,
                    onClick = {
                        val intent = Intent(Intent.ACTION_SENDTO).apply {
                            data = Uri.parse("mailto:")
                            putExtra(Intent.EXTRA_EMAIL, arrayOf("support@securevox.app"))
                            putExtra(Intent.EXTRA_SUBJECT, "SecureVox Feedback")
                        }
                        context.startActivity(Intent.createChooser(intent, context.getString(R.string.send_feedback)))
                    }
                )
            }

            item {
                // One quick question (chips and an optional note), sent without any recording, transcript or account data.
                SettingsCard(
                    title = "Tell us what is not working",
                    subtitle = "One quick question, anonymous",
                    icon = Icons.Default.Insights,
                    onClick = { com.securevox.app.feedback.ExitFeedback.onSettingsFeedback(context) }
                )
            }

            item {
                SettingsCard(
                    title = stringResource(R.string.report_a_problem),
                    subtitle = stringResource(R.string.report_a_problem_subtitle),
                    icon = Icons.Default.BugReport,
                    onClick = {
                        val logFile = CrashLogger.logFile(context)
                        val logText = if (logFile.exists()) logFile.readText() else ""
                        // The on-phone usage summary goes into the message the user is about to review and send
                        // themselves: step names, counts and dates only (see LedgerSummary.reportText).
                        funnel().step(Step.REPORT_PROBLEM_OPENED)
                        val summary = FunnelHolder.ledger?.let {
                            LedgerSummary.reportText(it.snapshot(), appVersionName(context), ZoneId.systemDefault())
                        }.orEmpty()
                        val body = ProblemReportText.build(summary, logText)

                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_EMAIL, arrayOf("support@securevox.app"))
                            putExtra(Intent.EXTRA_SUBJECT, "SecureVox Problem Report")

                            // Small logs go straight in the body; larger ones are attached via the
                            // app's existing FileProvider so the intent doesn't hit a TransactionTooLargeException.
                            putExtra(Intent.EXTRA_TEXT, body.text)
                            if (!body.logInline) {
                                if (logFile.exists()) {
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", logFile)
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            }
                        }
                        context.startActivity(Intent.createChooser(intent, context.getString(R.string.report_a_problem)))
                    }
                )
            }

            item {
                // Anonymous crash/failure reports (see FailureReporter): opt-in, off until the user turns it on here
                // or on the one-time card shown after the first finished transcription.
                var reportsOn by remember { mutableStateOf(FailureReporter.isEnabled(context)) }
                SettingsToggleCard(
                    title = stringResource(R.string.diagnostic_reports),
                    subtitle = stringResource(R.string.diagnostic_reports_subtitle),
                    icon = Icons.Default.BugReport,
                    checked = reportsOn,
                    onCheckedChange = {
                        reportsOn = it
                        FailureReporter.setEnabled(context, it)
                    }
                )
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.about_version, appVersionName(settingsContext)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = { showLicenses = true }) {
                            Text(stringResource(R.string.licenses_view))
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.about_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Bottom spacing
            item {
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    // Language selection dialog
    if (showLanguageDialog) {
        LanguagePickerDialog(
            selected = selectedLanguage,
            onSelect = { language ->
                viewModel.selectLanguage(language)
                showLanguageDialog = false
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    // Theme selection dialog
    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            title = { Text(stringResource(R.string.select_theme)) },
            text = {
                Column {
                    ThemeMode.entries.forEach { mode ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = mode == themeMode,
                                onClick = {
                                    viewModel.setThemeMode(mode)
                                    showThemeDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = stringResource(mode.labelRes),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = when (mode) {
                                        ThemeMode.SYSTEM -> stringResource(R.string.theme_follow_system)
                                        ThemeMode.LIGHT -> stringResource(R.string.theme_always_light)
                                        ThemeMode.DARK -> stringResource(R.string.theme_always_dark)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThemeDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelCard(
    modelInfo: ModelInfo,
    isSelected: Boolean,
    downloadState: DownloadState,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onCancelDownload: () -> Unit
) {
    val context = LocalContext.current
    val model = modelInfo.model
    val isDownloading = downloadState is DownloadState.Downloading && downloadState.model == model

    // Memory advice: a model too big for this phone is flagged, and needs an explicit confirm (never blocked).
    val totalRam = remember { MemoryPolicy.read(context).totalBytes }
    val advice = remember(model, totalRam) { MemoryPolicy.modelAdvice(model, totalRam) }
    val ramText = String.format(java.util.Locale.US, "%.1f GB", totalRam / 1e9)
    val adviceText = when {
        advice.advice == MemoryPolicy.ModelAdvice.RECOMMENDED -> null
        model == WhisperModel.BASE -> stringResource(R.string.model_base_not_recommended, ramText)
        advice.advice == MemoryPolicy.ModelAdvice.LIKELY_TO_FAIL -> stringResource(R.string.model_likely_to_fail, ramText)
        else -> stringResource(R.string.model_not_recommended, ramText)
    }
    var pendingConfirm by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingIsDownload by remember { mutableStateOf(false) }
    fun guarded(isDownload: Boolean, action: () -> Unit) {
        if (advice.needsConfirm) {
            pendingIsDownload = isDownload
            pendingConfirm = action
        } else {
            action()
        }
    }
    pendingConfirm?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text(stringResource(R.string.model_confirm_title, model.displayName)) },
            text = { Text(stringResource(R.string.model_confirm_body, adviceText.orEmpty())) },
            confirmButton = {
                TextButton(onClick = { pendingConfirm = null; action() }) {
                    Text(stringResource(if (pendingIsDownload) R.string.model_confirm_download else R.string.model_confirm_select))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    Card(
        onClick = { if (modelInfo.isDownloaded && !isSelected) guarded(false, onSelect) else if (modelInfo.isDownloaded) onSelect() },
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = if (isSelected) {
            CardDefaults.outlinedCardBorder()
        } else null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = model.displayName,
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (isSelected && modelInfo.isDownloaded) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.primary
                            ) {
                                Text(
                                    text = stringResource(R.string.active),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(model.descriptionRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (adviceText != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = adviceText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        ModelStat(label = stringResource(R.string.model_stat_size), value = stringResource(R.string.engine_size_format, model.sizeMB))
                        ModelStat(label = stringResource(R.string.model_stat_accuracy), value = stringResource(model.accuracyRes))
                        ModelStat(label = stringResource(R.string.model_stat_speed), value = stringResource(model.speedRes))
                    }
                }

                // Action button
                when {
                    isDownloading -> {
                        IconButton(onClick = onCancelDownload) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.cancel_download),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    modelInfo.isDownloaded -> {
                        if (model != WhisperModel.TINY) {
                            IconButton(onClick = onDelete) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.delete_model),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        } else {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = stringResource(R.string.downloaded),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    else -> {
                        FilledTonalButton(
                            onClick = { guarded(true, onDownload) },
                            // Red is reserved for recording and destructive actions.
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.download))
                        }
                    }
                }
            }

            // Download progress
            AnimatedVisibility(visible = isDownloading) {
                if (downloadState is DownloadState.Downloading) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = downloadState.progress,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${downloadState.progressPercent}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${Formatter.formatFileSize(context, downloadState.downloadedBytes)} / ${Formatter.formatFileSize(context, downloadState.totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Error message
            if (downloadState is DownloadState.Error && downloadState.model == model) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.download_failed_prefix, downloadState.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun ModelStat(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                modifier = Modifier.mirrorInRtl(),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SettingsToggleCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange
            )
        }
    }
}

private fun appVersionName(context: android.content.Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrNull() ?: ""

/** Calm heads-up under the language row when the selected model is not great for the language. */
@Composable
private fun LanguageQualityNote(
    language: WhisperLanguage,
    selectedModel: WhisperModel,
    advice: LanguageAdvice,
    onSwitch: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        // Advice, not an error: neutral surface and text. (This theme's secondary colours are red.)
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (advice.canSwitch) {
                        stringResource(
                            R.string.language_quality_note,
                            language.label(), selectedModel.displayName, advice.recommended.displayName
                        )
                    } else {
                        stringResource(R.string.language_quality_note_limited, language.label())
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (advice.canSwitch) {
                if (advice.recommendedDownloaded) {
                    TextButton(onClick = onSwitch) {
                        Text(stringResource(R.string.language_quality_switch, advice.recommended.displayName))
                    }
                } else {
                    Text(
                        text = stringResource(
                            R.string.language_quality_download, advice.recommended.displayName, advice.recommended.sizeMB
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
