/*
 * Aufgabe: Android-Abhängigkeiten und bestätigte Berechtigungs-, Datei-, Lese-, Autorisierungs- und Ausgabeabsichten koordinieren.
 * Ein-/Ausgabe: Android Context und CalendarControlState -> Oberfläche und bestätigte Koordinationsaufträge.
 * Nebenwirkungen: Liest und speichert private Daten, koordiniert Berechtigungen, Dokumentauswahl und Regeldateien.
 *   Startet angeforderte Abrufe, Autorisierung und bestätigte Kalenderaktionen, plant aktivierte Prüfungen und
 *   stößt die Aktualisierung von Widgets und Live-Hinweisen an.
 * Nicht zuständig: Seitenlayout, Navigationsleiste, Seitenmetadaten, automatische Synchronisierung, Hauptkalender, Google-Tokenspeicherung oder Ersatz der Geräteprüfung.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.widget.ScheduleWidgets
import com.tequila.tumcalendarcontrol.i18n.AppLanguagePreferences

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.tequila.tumcalendarcontrol.sync.WriteTimingLog
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfigurationStore
import com.tequila.tumcalendarcontrol.sync.RuleLedgerPreferences
import com.tequila.tumcalendarcontrol.sync.IcalReadOnlyImportResult
import com.tequila.tumcalendarcontrol.sync.ReadOnlyIcalImportService
import com.tequila.tumcalendarcontrol.sync.SourceReadCoordinator
import com.tequila.tumcalendarcontrol.sync.PlatformManagedSyncRunner
import com.tequila.tumcalendarcontrol.sync.PeriodicSourceCheckScheduler
import com.tequila.tumcalendarcontrol.sync.RuleLedgerBackupCodec
import com.tequila.tumcalendarcontrol.sync.SourceCheckSettingsStore
import com.tequila.tumcalendarcontrol.domain.SampleCourses
private const val SourceReadDeadlineMillis = 35_000L
private const val SourceReadLogTag = "TumSourceRead"

/** entry: Einstiegsziel aus Hinweis oder Widget (nur Navigation); nach Anwendung onEntryHandled. */
@Composable
fun CalendarControlApp(entry: AppEntry? = null, onEntryHandled: () -> Unit = {}) {
    val context = LocalContext.current
    val session = androidx.lifecycle.ViewModelProvider(context as androidx.activity.ComponentActivity)[CalendarSessionModel::class.java]
    val languagePreferences = remember(context) { AppLanguagePreferences(context) }
    var language by remember { mutableStateOf(languagePreferences.load()) }
    val profilePreferences = remember(context) { ProfilePreferences(context) }
    val pageMemoryPreferences = remember(context) { PageMemoryPreferences(context) }
    val appearancePreferences = remember(context) { AppearancePreferences(context) }
    // Glasstufe getrennt gespeichert (eigener Schlüssel); die Darstellungsseite wählt über LocalGlassSelection.
    val glassPreferences = remember(context) { com.tequila.tumcalendarcontrol.ui.design.GlassPreferences(context) }
    var glassLevel by remember { mutableStateOf(glassPreferences.load()) }
    // Haptik getrennt gespeichert (eigene Schlüssel); Darstellungsseite ändert über LocalHapticSelection.
    val hapticPreferences = remember(context) { com.tequila.tumcalendarcontrol.ui.design.HapticPreferences(context) }
    var hapticSettings by remember { mutableStateOf(hapticPreferences.load()) }
    val courseTypeNamesPreferences = remember(context) { CourseTypeNamesPreferences(context) }
    val syncDestinationPreferences = remember(context) { SyncDestinationPreferences(context) }
    val calendarReminderPreferences = remember(context) { com.tequila.tumcalendarcontrol.sync.CalendarReminderPreferences(context) }
    val privateSyncConfigurationStore = remember(context) { PrivateSyncConfigurationStore(context) }
    val ruleLedgerPreferences = remember(context) { RuleLedgerPreferences(context) }
    var readAttempt by remember { mutableIntStateOf(0) }
    val retryRead = {
        session.resetAfterRecovery()
        readAttempt += 1
    }
    val ledgerRead = remember(context, readAttempt) { ruleLedgerPreferences.readForEditing() }
    if (ledgerRead.value == null) {
        StorageRecovery(language, ledgerRead.status, ledger = ruleLedgerPreferences, retry = retryRead)
        return
    }
    val reminderRead = remember(context, readAttempt) { calendarReminderPreferences.read() }
    if (reminderRead.value == null) {
        StorageRecovery(language, reminderRead.status, retry = retryRead)
        return
    }
    val connectionRead = remember(context, readAttempt) { privateSyncConfigurationStore.read() }
    if (connectionRead.value == null) {
        StorageRecovery(language, connectionRead.status, retry = retryRead)
        return
    }
    val courseOverridePreferences = remember(context) { CourseOverridePreferences(context) }
    val displayRead = remember(context, readAttempt) { courseOverridePreferences.read() }
    if (displayRead.value == null) {
        StorageRecovery(language, displayRead.status, retry = retryRead)
        return
    }
    val userDataPersistence = remember(ruleLedgerPreferences, courseOverridePreferences) {
        UserDataPersistence { ledger, courses ->
            ruleLedgerPreferences.saveBusinessState(ledger) { ticket -> courseOverridePreferences.save(courses, ticket) }
        }
    }
    val sourceCheckSettingsStore = remember(context) { SourceCheckSettingsStore(context) }
    val checkRead = remember(context, readAttempt) { sourceCheckSettingsStore.readSettings() }
    // Eine defekte Hintergrundoption sperrt nur die abhängige Planung. Kein automatischer Schreibversuch.
    var lastCheckSettings by remember(checkRead) { mutableStateOf(checkRead.value) }
    val periodicSourceCheckScheduler = remember(context) { PeriodicSourceCheckScheduler(context) }
    val sourceSnapshotPreferences = remember(context) { SourceSnapshotPreferences(context) }
    val snapshotRead = remember(context, readAttempt) { sourceSnapshotPreferences.read() }
    if (snapshotRead.value == null) {
        StorageRecovery(language, snapshotRead.status, snapshots = sourceSnapshotPreferences, retry = retryRead)
        return
    }
    val initialSourceSnapshots = snapshotRead.required()
    val readOnlyIcalImportService = remember { ReadOnlyIcalImportService() }
    val googleAuthorizationCoordinator = remember(context) { GoogleAuthorizationCoordinator(context) }
    val recoveryJournal = remember(context) { com.tequila.tumcalendarcontrol.sync.WriteRecoveryJournal(context) }
    val platformManagedSyncRunner = remember(context) { PlatformManagedSyncRunner(context.applicationContext) }
    val state = remember {
        session.state ?: CalendarControlState(
            initialCourses = if (sourceSnapshotPreferences.hasStoredData) emptyList() else courseOverridePreferences.applyTo(SampleCourses.all()),
            initialProfile = profilePreferences.load(),
            initialAppearance = appearancePreferences.load(),
            initialSyncDestinations = syncDestinationPreferences.load(),
            initialPrivateSyncConfiguration = connectionRead.required(),
            initialRuleLedger = ledgerRead.required(),
            initialSourceCheckSettings = checkRead.value ?: com.tequila.tumcalendarcontrol.sync.SourceCheckSettings(),
            initialSourceCheckStatus = sourceCheckSettingsStore.loadStatus(),
            initialCoursePresentations = displayRead.required(),
            initialSourceSnapshots = initialSourceSnapshots,
            userDataPersistence = userDataPersistence,
        ).also {
            it.courseTypeNames = courseTypeNamesPreferences.load()
            it.calendarReminderMinutes = reminderRead.required().minutes
            it.restorePageMemory(pageMemoryPreferences.load())
            it.readPendingWrite(recoveryJournal)
            session.state = it
        }
    }
    LaunchedEffect(state.outputWorkflow.journalRetry) {
        if (state.outputWorkflow.journalRetry > 0 && !state.managedSyncInProgress) state.readPendingWrite(recoveryJournal)
    }
    var lastConfiguration by remember { mutableStateOf(connectionRead.required()) }
    val localCalendarPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        state.resolveLocalCalendarPermission(
            grants[Manifest.permission.READ_CALENDAR] == true && grants[Manifest.permission.WRITE_CALENDAR] == true,
        )
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        state.resolveNotificationPermission(granted)
    }
    val ruleBackupExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val saved = uri?.let {
            runCatching {
                val encoded = RuleLedgerBackupCodec.encode(ruleLedgerPreferences.load())
                check(RuleLedgerBackupCodec.decode(encoded) != null)
                context.contentResolver.openOutputStream(it, "wt")?.bufferedWriter()?.use { writer ->
                    writer.write(encoded)
                } ?: error(message(215))
            }.isSuccess
        } == true
        state.resolveRuleBackupExport(saved)
    }
    val importScope = rememberCoroutineScope()
    val ruleBackupImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val request = state.ruleImportRequest
        if (uri == null) state.cancelRuleBackupImport() else importScope.launch {
            val draft = withContext(Dispatchers.IO) { context.contentResolver.readRuleBackup(uri) }
            if (session.state === state && request == state.ruleImportRequest) state.previewRuleImport(draft)
        }
    }
    val googleAuthorizationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        googleAuthorizationCoordinator.resolveResult(result.resultCode, result.data, state::resolveGoogleAuthorization)
    }
    LaunchedEffect(state.profile) { profilePreferences.save(state.profile) }
    LaunchedEffect(entry) {
        state.applyEntry(entry ?: return@LaunchedEffect)
        onEntryHandled()
    }
    LaunchedEffect(state.persistedPageMemory) {
        runCatching { pageMemoryPreferences.save(state.persistedPageMemory) }
            .onFailure { state.feedback = message(216) }
    }
    LaunchedEffect(state.appearanceSettings) { appearancePreferences.save(state.appearanceSettings) }
    LaunchedEffect(state.courseTypeNames) { courseTypeNamesPreferences.save(state.courseTypeNames) }
    LaunchedEffect(state.syncDestinations) { syncDestinationPreferences.save(state.syncDestinations) }
    LaunchedEffect(state.calendarReminderMinutes) {
        if (!runCatching { calendarReminderPreferences.save(state.calendarReminderMinutes) }.getOrDefault(false)) {
            state.invalidateWritePreview()
            state.feedback = message(216)
        }
    }
    LaunchedEffect(state.privateSyncConfiguration) {
        val edited = state.privateSyncConfiguration
        if (edited != lastConfiguration) runCatching {
            privateSyncConfigurationStore.save(edited, expected = lastConfiguration)
            lastConfiguration = edited
        }.onFailure {
            state.invalidateWritePreview()
            state.feedback = message(217)
        }
    }
    LaunchedEffect(state.savedSourceSnapshots) {
        if (!sourceSnapshotPreferences.save(state.savedSourceSnapshots)) {
            state.invalidateWritePreview()
            state.feedback = message(957)
        }
    }
    LaunchedEffect(Unit) {
        state.refreshLocalCalendarPermission(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED,
        )
    }
    androidx.compose.runtime.DisposableEffect(state.screen, sourceCheckSettingsStore) {
        val stopObserving = if (state.screen == AppScreen.BACKGROUND_CHECK)
            sourceCheckSettingsStore.observe { status ->
                state.refreshSourceCheckStatus(status)
                if (state.feedback == message(1051)) state.feedback = null
            } else null
        onDispose { stopObserving?.invoke() }
    }
    LaunchedEffect(state.screen) {
        if (state.screen == AppScreen.BACKGROUND_CHECK) {
            state.refreshSourceCheckStatus(sourceCheckSettingsStore.loadStatus())
            if (lastCheckSettings == null) state.feedback = message(955)
        }
    }
    LaunchedEffect(state.localCalendarPermissionRequestPending) {
        if (state.localCalendarPermissionRequestPending) localCalendarPermissionLauncher.launch(
            arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
        )
    }
    LaunchedEffect(state.notificationPermissionRequestPending) {
        if (!state.notificationPermissionRequestPending) return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= 33) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else state.resolveNotificationPermission(true)
    }
    LaunchedEffect(state.sourceCheckSchedulingRequested) {
        if (!state.sourceCheckSchedulingRequested) return@LaunchedEffect
        val requested = state.sourceCheckSettings
        val previous = lastCheckSettings
        state.consumeSourceCheckSchedulingRequest()
        if (previous == null || runCatching { sourceCheckSettingsStore.saveSettings(requested, previous) }.isFailure) {
            state.sourceCheckSettings = previous ?: com.tequila.tumcalendarcontrol.sync.SourceCheckSettings()
            state.feedback = message(955)
            return@LaunchedEffect
        }
        lastCheckSettings = requested
        periodicSourceCheckScheduler.apply(requested)
    }
    LaunchedEffect(state.ruleBackupExportRequested) {
        if (!state.ruleBackupExportRequested) return@LaunchedEffect
        state.consumeRuleBackupExportRequest()
        ruleBackupExportLauncher.launch("tum-calendar-rules-backup.tumrules")
    }
    LaunchedEffect(state.ruleBackupImportRequested) {
        if (!state.ruleBackupImportRequested) return@LaunchedEffect
        state.consumeRuleBackupImportRequest()
        ruleBackupImportLauncher.launch(arrayOf("text/plain", "application/octet-stream"))
    }
    LaunchedEffect(state.sourceReadToken) {
        if (!state.sourceReadInProgress || !state.sourceReadRequested) return@LaunchedEffect
        val privateUrl = state.privateSyncConfiguration.tumSubscriptionUrl
        val requestToken = state.sourceReadToken
        if (!session.claim("source", requestToken)) return@LaunchedEffect
        val window = state.privateSyncConfiguration.sourceOutputWindow ?: return@LaunchedEffect
        val sourceReadCoordinator = SourceReadCoordinator({ url -> readOnlyIcalImportService.preview(url, window) }, SourceReadDeadlineMillis)
        val mainHandler = Handler(Looper.getMainLooper())
        Log.i(SourceReadLogTag, "stage=started token=$requestToken")
        sourceReadCoordinator.start(privateUrl) { completion ->
            Log.i(SourceReadLogTag, "stage=${completion.stage} token=$requestToken elapsedMs=${completion.elapsedMillis}")
            mainHandler.post {
                if (session.state === state && requestToken == state.sourceReadToken) {
                    // Eine Antwort für eine inzwischen gewechselte Quelle oder Zeitspanne ist kein Bindungsnachweis.
                    val current = state.privateSyncConfiguration
                    val result = if (current.tumSubscriptionUrl == privateUrl && current.sourceOutputWindow == window) {
                        completion.result
                    } else IcalReadOnlyImportResult.Failure(message(1028))
                    state.resolveSourcePreview(requestToken, result)
                }
            }
            sourceReadCoordinator.close()
        }
    }
    LaunchedEffect(state.googleAuthorizationRequested) {
        if (!state.googleAuthorizationRequested) return@LaunchedEffect
        googleAuthorizationCoordinator.authorize { outcome ->
            state.resolveGoogleAuthorization(outcome)
            if (outcome is GoogleAuthorizationOutcome.LaunchConsent) {
                googleAuthorizationLauncher.launch(IntentSenderRequest.Builder(outcome.pendingIntent.intentSender).build())
            }
        }
    }
    LaunchedEffect(state.googleConnectionCheckRequested) {
        if (!state.googleConnectionCheckRequested) return@LaunchedEffect
        val configuration = state.privateSyncConfiguration
        val googleToken = state.currentGoogleAccessToken()
        val connectionCheckToken = state.googleConnectionCheckToken
        if (!session.claim("connection", connectionCheckToken)) return@LaunchedEffect
        Thread {
            val result = platformManagedSyncRunner.checkGoogleConnection(configuration, googleToken)
            Handler(Looper.getMainLooper()).post { state.resolveGoogleConnectionCheck(connectionCheckToken, result) }
        }.start()
    }
    LaunchedEffect(state.managedSyncRequested, state.managedRollbackRequested) {
        if (!state.managedSyncRequested && !state.managedRollbackRequested) return@LaunchedEffect
        val token = state.currentManagedOperationToken()
        if (!session.claim("write", token)) return@LaunchedEffect
        val rollback = state.managedRollbackRequested
        val write = state.outputWorkflow.confirmed
        val cleanup = state.confirmedCleanup
        val inputs = if (rollback) cleanup?.takeIf { it.matches(state) }?.inputs else write?.takeIf { it.matches(state) }?.inputs
        if (inputs == null) {
            state.failManagedOperation(token, message(978))
            return@LaunchedEffect
        }
        val configuration = inputs.configuration
        val targets = state.currentManagedTargets()
        val expectedLedger = inputs.ledger
        val expectedSnapshots = inputs.snapshots
        val mappings = expectedLedger.mappings
        val googleToken = state.currentGoogleAccessToken()
        // Nur Schreiben meldet Fortschritt und lässt sich anhalten; Rückmeldungen gedrosselt in den UI-Faden.
        val mainHandler = Handler(Looper.getMainLooper())
        val control = if (rollback) null else state.writeProgress.begin { update -> mainHandler.post(update) }
        Thread {
            val startedAt = SystemClock.elapsedRealtime()
            val outcome = runCatching {
                // Keine Ausgabe aus einem nicht gespeicherten oder fremden Stand.
                sourceSnapshotPreferences.requireUnchanged(expectedSnapshots)
                ruleLedgerPreferences.requireUnchanged(expectedLedger)
                val savedDisplay = courseOverridePreferences.read().required()
                if (rollback) {
                    checkNotNull(cleanup)
                    platformManagedSyncRunner.rollback(mappings, targets, configuration, googleToken, cleanup.scope, checkNotNull(cleanup.inventory))
                } else {
                    val preview = checkNotNull(write).preview
                    check(inputs.overrides.all { (key, value) -> (savedDisplay[key] ?: CoursePresentation()).localOverride == value })
                    check(calendarReminderPreferences.load() == inputs.reminder && syncDestinationPreferences.load() == inputs.destinations)
                    platformManagedSyncRunner.execute(preview.candidates, mappings, targets, configuration, googleToken, checkNotNull(control), preview)
                }
            }
            // Nur Dauer und Zähler (keine Inhalte), um die Schreibgeschwindigkeit auf dem Gerät zu messen.
            outcome.onSuccess { Log.i(WriteTimingLog.TAG, WriteTimingLog.line(it.result, SystemClock.elapsedRealtime() - startedAt, rollback)) }
            Handler(Looper.getMainLooper()).post {
                if (session.state !== state || !state.managedSyncInProgress || token != state.currentManagedOperationToken()) return@post
                state.readPendingWrite(recoveryJournal)
                outcome.onSuccess {
                    lastConfiguration = it.configuration
                    state.resolveManagedOperation(token, it.result, it.configuration)
                    if (!it.result.reviewOnly && !ruleLedgerPreferences.saveOutput(mappings, state.ruleLedger)) {
                        state.invalidateWritePreview()
                        state.feedback = message(218)
                    }
                    // Widgets zeigen geschriebene Termine: nach gespeicherter Ausgabe/Bereinigung neu zeichnen.
                    if (!it.result.reviewOnly) {
                        com.tequila.tumcalendarcontrol.notify.ClassLiveScheduler.requestRefresh(context)
                        ScheduleWidgets.refreshAll(context)
                    }
                    if (it.requiresGoogleReauthorization && !googleToken.isNullOrBlank()) {
                        state.invalidateGoogleAuthorizationAfterUnauthorized()
                        googleAuthorizationCoordinator.clearRejectedAccessToken(googleToken) { cleared ->
                            Handler(Looper.getMainLooper()).post {
                                state.resolveRejectedGoogleTokenCacheClear(cleared)
                            }
                        }
                    }
                }
                    .onFailure {
                        state.failManagedOperation(token, message(220))
                        com.tequila.tumcalendarcontrol.notify.ClassLiveScheduler.requestRefresh(context)
                        ScheduleWidgets.refreshAll(context)
                    }
            }
        }.start()
    }
    // Der Dialog erscheint erst nach vollständiger Inventur. Ein alter Rückruf darf ihn nicht erneut öffnen.
    LaunchedEffect(state.outputWorkflow.cleanupRequest?.token) {
        val request = state.outputWorkflow.cleanupRequest ?: return@LaunchedEffect
        if (request.inventory != null || !session.claim("cleanup-inventory", request.token)) return@LaunchedEffect
        val googleToken = state.currentGoogleAccessToken()
        Thread {
            val result = runCatching {
                val inputs = request.inputs
                ruleLedgerPreferences.requireUnchanged(inputs.ledger)
                sourceSnapshotPreferences.requireUnchanged(inputs.snapshots)
                platformManagedSyncRunner.inspectCleanup(inputs.ledger.mappings, request.targets, inputs.configuration, googleToken, request.scope)
            }.getOrNull()
            Handler(Looper.getMainLooper()).post {
                if (session.state === state) state.finishCleanupInspection(request.token, result)
            }
        }.start()
    }
    LaunchedEffect(state.cleanupCatalogReadToken) {
        if (state.cleanupCatalogReadTargets.isEmpty()) return@LaunchedEffect
        val token = state.cleanupCatalogReadToken
        if (!session.claim("cleanup-read", token)) return@LaunchedEffect
        val targets = state.cleanupCatalogReadTargets
        val mappings = state.ruleLedger.mappings
        val configuration = state.privateSyncConfiguration
        val accessToken = state.currentGoogleAccessToken()
        Thread {
            val result = runCatching { platformManagedSyncRunner.readCleanupCatalog(mappings, targets, configuration, accessToken) }.getOrNull()
            Handler(Looper.getMainLooper()).post {
                if (session.state !== state || token != state.cleanupCatalogReadToken || state.cleanupCatalogReadTargets.isEmpty()) return@post
                val saved = result == null || ruleLedgerPreferences.saveOutput(mappings, state.ruleLedger.copy(mappings = result.mappings))
                state.resolveCleanupCatalogRead(token, result.takeIf { saved })
                if (!saved) state.feedback = message(221)
            }
        }.start()
    }
    BackHandler(enabled = state.canHandleBack()) { state.handleBack() }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalAppLanguage provides LanguageSelection(language) { chosen ->
            languagePreferences.save(chosen)
            language = chosen
        },
        com.tequila.tumcalendarcontrol.ui.design.LocalGlassLevel provides glassLevel,
        com.tequila.tumcalendarcontrol.ui.design.LocalDesignHaptics provides com.tequila.tumcalendarcontrol.ui.design.rememberViewHaptics(hapticSettings),
        com.tequila.tumcalendarcontrol.ui.design.LocalHapticSelection provides com.tequila.tumcalendarcontrol.ui.design.HapticSelection(hapticSettings) { chosen ->
            hapticPreferences.save(chosen)
            hapticSettings = chosen
        },
        com.tequila.tumcalendarcontrol.ui.design.LocalGlassSelection provides com.tequila.tumcalendarcontrol.ui.design.GlassSelection(glassLevel) { chosen ->
            glassPreferences.save(chosen)
            glassLevel = chosen
        },
    ) { CalendarControlSurface(state) }
}

/** Reinen Compose-Rahmen für App und synthetische Bildtests kombinieren; keine Präferenzen oder externen Aktionen initialisieren. */
@Composable
internal fun CalendarControlSurface(state: CalendarControlState) {
    TumCalendarTheme(mode = state.themeMode, lightStyle = state.lightPaletteStyle, darkStyle = state.darkPaletteStyle) {
        androidx.compose.runtime.CompositionLocalProvider(LocalCourseTypeNames provides CourseTypeNames(state.courseTypeNames) { key, value ->
            if (value == null) state.courseTypeNames = state.courseTypeNames - key
            else if (validCourseTypeName(value)) state.courseTypeNames = state.courseTypeNames + (key to value.trim())
        }) {
            CalendarControlChrome(state)
            IdentityReviewDialog(state)
        }
    }
}
