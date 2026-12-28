package com.example

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.animation.AnticipateInterpolator
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.RoadEyeNexusTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

class MainActivity : ComponentActivity() {

    private val viewModel: RoadEyeViewModel by viewModels()
    private var liveIslandExpanded by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(viewModel)
        val launchedFromLiveIsland =
            intent?.getBooleanExtra(LiveIslandNotificationManager.EXTRA_EXPAND_LIVE_ISLAND, false) == true
        if (launchedFromLiveIsland) {
            liveIslandExpanded = true
        }

        val shouldPlayStorySplash = !launchedFromLiveIsland &&
            !StorySplashSessionGate.hasPlayedInProcess &&
            !isSystemReduceMotionEnabled(this)

        splashScreen.setKeepOnScreenCondition {
            !launchedFromLiveIsland && !shouldPlayStorySplash && !viewModel.isInitialReady.value
        }
        splashScreen.setOnExitAnimationListener { splashScreenView ->
            try {
                if (launchedFromLiveIsland || shouldPlayStorySplash) {
                    splashScreenView.remove()
                    return@setOnExitAnimationListener
                }
                val rootView = splashScreenView.view
                val iconView = runCatching { splashScreenView.iconView }.getOrNull()
                if (iconView == null || rootView.height <= 0) {
                    splashScreenView.remove()
                    return@setOnExitAnimationListener
                }
                val iconScaleX = ObjectAnimator.ofFloat(iconView, View.SCALE_X, 1f, 1.08f)
                val iconScaleY = ObjectAnimator.ofFloat(iconView, View.SCALE_Y, 1f, 1.08f)
                val fadeOut = ObjectAnimator.ofFloat(rootView, View.ALPHA, 1f, 0f)
                val slideUp = ObjectAnimator.ofFloat(
                    rootView,
                    View.TRANSLATION_Y,
                    0f,
                    -rootView.height * 0.06f,
                )
                AnimatorSet().apply {
                    playTogether(iconScaleX, iconScaleY, fadeOut, slideUp)
                    interpolator = AnticipateInterpolator()
                    duration = 280L
                    doOnEnd { runCatching { splashScreenView.remove() } }
                    start()
                }
            } catch (_: Throwable) {
                runCatching { splashScreenView.remove() }
            }
        }

        enableEdgeToEdge()
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val auth = remember { Firebase.auth }
            var currentUser by remember { mutableStateOf(auth.currentUser) }
            val credentialManager = remember(this@MainActivity) {
                CredentialManager.create(this@MainActivity)
            }
            val authScope = rememberCoroutineScope()

            DisposableEffect(auth) {
                val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
                    currentUser = firebaseAuth.currentUser
                }
                auth.addAuthStateListener(listener)
                onDispose { auth.removeAuthStateListener(listener) }
            }

            LaunchedEffect(viewModel) {
                viewModel.shareJsonEvents.collect { payload ->
                    shareTripStatsJson(payload)
                }
            }

            DisposableEffect(uiState.streamerStatus.isStreaming) {
                if (uiState.streamerStatus.isStreaming) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            RoadEyeNexusTheme(pureOledBlack = uiState.settings.pureOledBlack) {
                var showStorySplash by remember { mutableStateOf(shouldPlayStorySplash) }
                Box(modifier = Modifier.fillMaxSize()) {
                    val signedInUser = currentUser
                    if (signedInUser == null) {
                        RoadEyeAuthScreen(
                            onAuthSuccess = {
                                currentUser = auth.currentUser
                            },
                        )
                    } else {
                        key(signedInUser.uid) {
                            LaunchedEffect(signedInUser.uid) {
                            viewModel.bindCloudUser(signedInUser.uid, signedInUser.email)
                        }
                        RoadEyeCockpitScreen(
                            uiState = uiState,
                            onHudModeSelected = viewModel::setHudMode,
                            onUpdateIp = viewModel::updateTargetIp,
                            onUpdatePort = viewModel::updateTargetPort,
                            onUpdateDeviceId = viewModel::updateDeviceId,
                            onStreamRateSelected = viewModel::setStreamRateHz,
                            onObdPollDelaySelected = viewModel::setObdPollDelayMs,
                            onAutoReconnectChanged = viewModel::setAutoReconnectObd,
                            onPureOledChanged = viewModel::setPureOledBlack,
                            onAcousticSensingChanged = viewModel::setAcousticSensingEnabled,
                            onVoiceAlertsChanged = viewModel::setVoiceAlertsEnabled,
                            onVoicePotholesChanged = viewModel::setVoicePotholesEnabled,
                            onVoiceBrakingChanged = viewModel::setVoiceBrakingEnabled,
                            onVoiceHardwareChanged = viewModel::setVoiceHardwareEnabled,
                            onVoiceCommunityChanged = viewModel::setVoiceCommunityEnabled,
                            onVoiceSpeechRateSelected = viewModel::setVoiceSpeechRate,
                            onCommunityAlertsChanged = viewModel::setCommunityAlertsEnabled,
                            onCommunityAlertRadiusSelected = viewModel::setCommunityAlertRadiusM,
                            onAutoReportMlHazardsChanged = viewModel::setAutoReportMlHazards,
                            onPreviewVoiceAlert = viewModel::previewVoiceAlert,
                            onReportCommunityHazard = viewModel::reportCommunityHazard,
                            onOnDeviceMlChanged = viewModel::setOnDeviceMlEnabled,
                            onResetMlBaseline = viewModel::resetMlBaseline,
                            onRunMlEvaluation = viewModel::runMlEvaluation,
                            onToggleStream = viewModel::toggleStreaming,
                            onRefreshDevices = viewModel::refreshHardwareAndDevices,
                            onSelectObd2Device = viewModel::connectObd2Device,
                            onQuickConnectObd2 = viewModel::quickConnectLastObd2,
                            onDisconnectObd2 = viewModel::disconnectObd2,
                            onScanDtcs = viewModel::scanObd2Dtcs,
                            onToggleRecording = viewModel::toggleRecording,
                            onShareLatestRecording = { shareLatestRecording() },
                            onCalibrateImu = viewModel::calibrateImuZero,
                            onResetCalibration = viewModel::resetImuCalibration,
                            onOpenAppSettings = { openAppSettings() },
                            onPermissionsUpdated = viewModel::onPermissionsUpdated,
                            onDismissTripSummary = viewModel::dismissTripSummary,
                            onViewLastTripSummary = viewModel::viewLastTripSummary,
                            onExportStatsJson = { viewModel.exportAndShareSessionJson(uiState.activeTripSummary) },
                            onExportAllTripsJson = viewModel::exportAllTripHistoryJson,
                            onExportAllTripsCsv = viewModel::exportAllTripHistoryCsv,
                            liveIslandExpanded = liveIslandExpanded,
                            onToggleLiveIslandExpanded = { liveIslandExpanded = !liveIslandExpanded },
                            onLiveIslandEnabledChanged = viewModel::setLiveIslandEnabled,
                            onAcknowledgeLiveIslandAlert = viewModel::acknowledgeLiveIslandAlert,
                            onOpenNotificationSettings = { openNotificationSettings() },
                            onOpenPromotedSettings = { openPromotedNotificationSettings() },
                            onOpenBatterySettings = { openBatteryOptimizationSettings() },
                            onSyncCloudQueue = viewModel::syncCloudQueue,
                            onRefreshCloudRelations = viewModel::refreshCloudRelations,
                            onDeleteCloudTrip = viewModel::deleteCloudTrip,
                            onResetEvents = viewModel::resetSafetyEvents,
                            onSetEventsAutoResetInterval = viewModel::setEventsAutoResetInterval,
                            onSignOut = {
                                signOutFromGoogle(
                                    credentialManager = credentialManager,
                                    scope = authScope,
                                    onBeforeSignOut = { viewModel.onCloudSignOut() },
                                    onSignOutComplete = { currentUser = null },
                                )
                            },
                        )
                        }
                    }

                    if (showStorySplash) {
                        RoadEyeStorySplashOverlay(
                            pureOledBlack = uiState.settings.pureOledBlack,
                            onFinished = {
                                StorySplashSessionGate.hasPlayedInProcess = true
                                showStorySplash = false
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(LiveIslandNotificationManager.EXTRA_EXPAND_LIVE_ISLAND, false)) {
            liveIslandExpanded = true
        }
        viewModel.refreshHardwareAndDevices()
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        startActivity(intent)
    }

    private fun openNotificationSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        }.onFailure { openAppSettings() }
    }

    private fun openPromotedNotificationSettings() {
        runCatching {
            startActivity(viewModel.createPromotedNotificationSettingsIntent())
        }.onFailure { openNotificationSettings() }
    }

    private fun openBatteryOptimizationSettings() {
        runCatching {
            startActivity(viewModel.createBatteryOptimizationSettingsIntent())
        }.onFailure { openAppSettings() }
    }

    private fun shareLatestRecording() {
        val uri = viewModel.getLatestRecordingShareUri() ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/x-ndjson"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "RoadEye Nexus Telemetry Session")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Export Telemetry JSONL"))
    }

    private fun shareTripStatsJson(payload: TripJsonSharePayload) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = payload.mimeType
            putExtra(Intent.EXTRA_STREAM, payload.uri)
            putExtra(Intent.EXTRA_SUBJECT, payload.subject)
            putExtra(Intent.EXTRA_TEXT, payload.summaryText)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooserTitle = if (payload.mimeType == "text/csv") {
            "Share Trip Statistics CSV"
        } else {
            "Share Trip Statistics JSON"
        }
        startActivity(Intent.createChooser(shareIntent, chooserTitle))
    }
}

@Composable
fun RoadEyeCockpitScreen(
    uiState: CockpitUiState,
    onHudModeSelected: (HudMode) -> Unit,
    onUpdateIp: (String) -> Unit,
    onUpdatePort: (String) -> Unit,
    onUpdateDeviceId: (String) -> Unit,
    onStreamRateSelected: (Int) -> Unit,
    onObdPollDelaySelected: (Long) -> Unit,
    onAutoReconnectChanged: (Boolean) -> Unit,
    onPureOledChanged: (Boolean) -> Unit,
    onAcousticSensingChanged: (Boolean) -> Unit,
    onVoiceAlertsChanged: (Boolean) -> Unit = {},
    onVoicePotholesChanged: (Boolean) -> Unit = {},
    onVoiceBrakingChanged: (Boolean) -> Unit = {},
    onVoiceHardwareChanged: (Boolean) -> Unit = {},
    onVoiceCommunityChanged: (Boolean) -> Unit = {},
    onVoiceSpeechRateSelected: (Float) -> Unit = {},
    onCommunityAlertsChanged: (Boolean) -> Unit = {},
    onCommunityAlertRadiusSelected: (Int) -> Unit = {},
    onAutoReportMlHazardsChanged: (Boolean) -> Unit = {},
    onPreviewVoiceAlert: () -> Unit = {},
    onReportCommunityHazard: (String) -> Unit = {},
    onOnDeviceMlChanged: (Boolean) -> Unit = {},
    onResetMlBaseline: () -> Unit = {},
    onRunMlEvaluation: () -> Unit = {},
    onToggleStream: () -> Unit,
    onRefreshDevices: () -> Unit,
    onSelectObd2Device: (PairedBluetoothDevice) -> Unit,
    onQuickConnectObd2: () -> Unit,
    onDisconnectObd2: () -> Unit,
    onScanDtcs: () -> Unit,
    onToggleRecording: () -> Unit,
    onShareLatestRecording: () -> Unit,
    onCalibrateImu: () -> Unit,
    onResetCalibration: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onPermissionsUpdated: () -> Unit,
    onDismissTripSummary: () -> Unit = {},
    onViewLastTripSummary: () -> Unit = {},
    onExportStatsJson: () -> Unit = {},
    onExportAllTripsJson: () -> Unit = {},
    onExportAllTripsCsv: () -> Unit = {},
    liveIslandExpanded: Boolean = false,
    onToggleLiveIslandExpanded: () -> Unit = {},
    onLiveIslandEnabledChanged: (Boolean) -> Unit = {},
    onAcknowledgeLiveIslandAlert: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    onOpenPromotedSettings: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onSyncCloudQueue: () -> Unit = {},
    onRefreshCloudRelations: () -> Unit = {},
    onDeleteCloudTrip: (String) -> Unit = {},
    onResetEvents: () -> Unit = {},
    onSetEventsAutoResetInterval: (EventAutoResetInterval) -> Unit = {},
    onSignOut: () -> Unit = {},
) {
    val context = LocalContext.current
    var showDevicePicker by remember { mutableStateOf(false) }

    BackHandler(enabled = liveIslandExpanded) {
        onToggleLiveIslandExpanded()
    }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        onPermissionsUpdated()
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        onPermissionsUpdated()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        onPermissionsUpdated()
    }

    val requestNotificationPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !uiState.hardware.hasNotificationPermission
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onOpenNotificationSettings()
        }
    }

    LaunchedEffect(Unit) {
        val missing = requiredPermissions.any { permission ->
            ContextCompat.checkSelfPermission(context, permission) !=
                PackageManager.PERMISSION_GRANTED
        }
        if (missing) {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    val needsPermissions = !uiState.hardware.hasLocationPermission ||
        !uiState.hardware.hasBluetoothPermission

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            val isWideLayout = maxWidth >= 700.dp

            Column(
                modifier = Modifier
                    .widthIn(max = 980.dp)
                    .fillMaxSize(),
            ) {
                if (uiState.settings.liveIslandEnabled) {
                    RoadEyeLiveIsland(
                        state = uiState.liveIslandState,
                        capabilities = uiState.liveIslandCapabilities,
                        expanded = liveIslandExpanded,
                        onToggleExpanded = onToggleLiveIslandExpanded,
                        onAcknowledgeAlert = onAcknowledgeLiveIslandAlert,
                        onToggleRecording = onToggleRecording,
                        onStopStream = {
                            if (uiState.streamerStatus.isStreaming) {
                                onToggleStream()
                            }
                        },
                        onRequestNotificationPermission = requestNotificationPermission,
                        onOpenPromotedSettings = onOpenPromotedSettings,
                        onOpenBatterySettings = onOpenBatterySettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = if (uiState.settings.liveIslandEnabled) 8.dp else 16.dp,
                        bottom = 16.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                item(key = "header") {
                    CockpitHeaderBanner(
                        streamerStatus = uiState.streamerStatus,
                        recordingStatus = uiState.recordingStatus,
                        deviceId = uiState.settings.deviceId,
                        hudMode = uiState.hudMode,
                        onHudModeSelected = onHudModeSelected,
                        configuredHz = uiState.settings.streamRateHz,
                    )
                }

                if (needsPermissions) {
                    item(key = "permissions") {
                        PermissionBannerCard(
                            onGrantClick = { permissionLauncher.launch(requiredPermissions) },
                            onOpenSettingsClick = onOpenAppSettings,
                        )
                    }
                }

                item(key = "master_toggle") {
                    MasterStreamToggleButton(
                        isStreaming = uiState.streamerStatus.isStreaming,
                        rateHz = uiState.settings.streamRateHz,
                        enabled = uiState.ipError == null && uiState.portError == null,
                        onToggle = onToggleStream,
                    )
                }

                item(key = "hud_mode_content") {
                    AnimatedContent(
                        targetState = uiState.hudMode,
                        transitionSpec = {
                            val forward = targetState.ordinal >= initialState.ordinal
                            val enter = slideInHorizontally(animationSpec = tween(240)) { width ->
                                if (forward) width / 4 else -width / 4
                            } + fadeIn(animationSpec = tween(220))
                            val exit = slideOutHorizontally(animationSpec = tween(200)) { width ->
                                if (forward) -width / 4 else width / 4
                            } + fadeOut(animationSpec = tween(180))
                            enter togetherWith exit
                        },
                        label = "hud_tab_transition",
                    ) { activeMode ->
                        when (activeMode) {
                            HudMode.COCKPIT -> {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    StreamHealthSummaryCard(
                                        uiState = uiState,
                                        onViewLastTripSummary = onViewLastTripSummary,
                                    )

                                    if (isWideLayout) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                NetworkConfigCard(
                                                    targetIp = uiState.targetIpInput,
                                                    targetPort = uiState.targetPortInput,
                                                    ipError = uiState.ipError,
                                                    portError = uiState.portError,
                                                    isStreaming = uiState.streamerStatus.isStreaming,
                                                    onIpChange = onUpdateIp,
                                                    onPortChange = onUpdatePort,
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Obd2SelectorCard(
                                                    obd2 = uiState.telemetry.obd2,
                                                    lastDeviceName = uiState.settings.lastObdDeviceName,
                                                    lastDeviceAddress = uiState.settings.lastObdDeviceAddress,
                                                    isBluetoothSupported = uiState.hardware.isBluetoothSupported,
                                                    isBluetoothEnabled = uiState.hardware.isBluetoothEnabled,
                                                    hasBluetoothPermission = uiState.hardware.hasBluetoothPermission,
                                                    onSelectClick = {
                                                        onRefreshDevices()
                                                        showDevicePicker = true
                                                    },
                                                    onQuickConnectClick = onQuickConnectObd2,
                                                    onDisconnectClick = onDisconnectObd2,
                                                )
                                            }
                                        }
                                    } else {
                                        NetworkConfigCard(
                                            targetIp = uiState.targetIpInput,
                                            targetPort = uiState.targetPortInput,
                                            ipError = uiState.ipError,
                                            portError = uiState.portError,
                                            isStreaming = uiState.streamerStatus.isStreaming,
                                            onIpChange = onUpdateIp,
                                            onPortChange = onUpdatePort,
                                        )
                                        Obd2SelectorCard(
                                            obd2 = uiState.telemetry.obd2,
                                            lastDeviceName = uiState.settings.lastObdDeviceName,
                                            lastDeviceAddress = uiState.settings.lastObdDeviceAddress,
                                            isBluetoothSupported = uiState.hardware.isBluetoothSupported,
                                            isBluetoothEnabled = uiState.hardware.isBluetoothEnabled,
                                            hasBluetoothPermission = uiState.hardware.hasBluetoothPermission,
                                            onSelectClick = {
                                                onRefreshDevices()
                                                showDevicePicker = true
                                            },
                                            onQuickConnectClick = onQuickConnectObd2,
                                            onDisconnectClick = onDisconnectObd2,
                                        )
                                    }

                                    if (isWideLayout) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Obd2TelemetryCard(
                                                obd2 = uiState.telemetry.obd2,
                                                modifier = Modifier.weight(1f),
                                            )
                                            ImuTelemetryCard(
                                                sensors = uiState.telemetry.sensors,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    } else {
                                        Obd2TelemetryCard(obd2 = uiState.telemetry.obd2)
                                        ImuTelemetryCard(sensors = uiState.telemetry.sensors)
                                    }

                                    if (isWideLayout) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            GpsTelemetryCard(
                                                gps = uiState.telemetry.sensors.gps,
                                                hasLocationPermission = uiState.hardware.hasLocationPermission,
                                                modifier = Modifier.weight(1f),
                                            )
                                            UdpDiagnosticsCard(
                                                streamerStatus = uiState.streamerStatus,
                                                snapshot = uiState.telemetry,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    } else {
                                        GpsTelemetryCard(
                                            gps = uiState.telemetry.sensors.gps,
                                            hasLocationPermission = uiState.hardware.hasLocationPermission,
                                        )
                                        UdpDiagnosticsCard(
                                            streamerStatus = uiState.streamerStatus,
                                            snapshot = uiState.telemetry,
                                        )
                                    }

                                    if (isWideLayout) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            RoadIntelligenceCard(
                                                road = uiState.telemetry.roadIntelligence,
                                                modifier = Modifier.weight(1f),
                                            )
                                            EnvironmentAndHealthCard(
                                                sensors = uiState.telemetry.sensors,
                                                health = uiState.telemetry.deviceHealth,
                                                hasAudioPermission = uiState.hardware.hasAudioPermission,
                                                acousticEnabled = uiState.settings.acousticSensingEnabled,
                                                onRequestAudioPermission = {
                                                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    } else {
                                        RoadIntelligenceCard(
                                            road = uiState.telemetry.roadIntelligence,
                                        )
                                        EnvironmentAndHealthCard(
                                            sensors = uiState.telemetry.sensors,
                                            health = uiState.telemetry.deviceHealth,
                                            hasAudioPermission = uiState.hardware.hasAudioPermission,
                                            acousticEnabled = uiState.settings.acousticSensingEnabled,
                                            onRequestAudioPermission = {
                                                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            },
                                        )
                                    }

                                    CommunityHazardCard(
                                        hazardState = uiState.communityHazardState,
                                        hasValidGpsFix = CommunityHazardSpatial.isValidCoordinate(
                                            uiState.telemetry.sensors.gps.lat,
                                            uiState.telemetry.sensors.gps.lng,
                                        ),
                                        isSignedIn = !uiState.cloudState.userId.isNullOrBlank(),
                                        voiceAlertsEnabled = uiState.settings.voiceAlertsEnabled,
                                        onReportPothole = {
                                            onReportCommunityHazard(CommunityHazardRecord.HAZARD_POTHOLE)
                                        },
                                        onReportBraking = {
                                            onReportCommunityHazard(CommunityHazardRecord.HAZARD_COLLISION)
                                        },
                                        onPreviewVoice = onPreviewVoiceAlert,
                                    )

                                    OnDeviceMlCard(
                                        mlState = uiState.onDeviceMlState,
                                        onResetBaseline = onResetMlBaseline,
                                        onRunEvaluation = onRunMlEvaluation,
                                    )
                                }
                            }

                            HudMode.RACE -> {
                                RaceHudPanel(
                                    telemetry = uiState.telemetry,
                                    streamerStatus = uiState.streamerStatus,
                                )
                            }

                            HudMode.TRIPS -> {
                                TripsAndCloudPanel(
                                    uiState = uiState,
                                    onViewLastTripSummary = onViewLastTripSummary,
                                    onExportStatsJson = onExportStatsJson,
                                    onExportAllTripsJson = onExportAllTripsJson,
                                    onExportAllTripsCsv = onExportAllTripsCsv,
                                    onSyncCloudQueue = onSyncCloudQueue,
                                    onRefreshCloudRelations = onRefreshCloudRelations,
                                    onDeleteCloudTrip = onDeleteCloudTrip,
                                    onResetEvents = onResetEvents,
                                    onSetEventsAutoResetInterval = onSetEventsAutoResetInterval,
                                    onSignOut = onSignOut,
                                )
                            }

                            HudMode.SETTINGS -> {
                                SettingsAndCalibrationPanel(
                                    uiState = uiState,
                                    onDeviceIdChange = onUpdateDeviceId,
                                    onStreamRateSelected = onStreamRateSelected,
                                    onObdPollDelaySelected = onObdPollDelaySelected,
                                    onAutoReconnectChanged = onAutoReconnectChanged,
                                    onPureOledChanged = onPureOledChanged,
                                    onAcousticSensingChanged = onAcousticSensingChanged,
                                    onVoiceAlertsChanged = onVoiceAlertsChanged,
                                    onVoicePotholesChanged = onVoicePotholesChanged,
                                    onVoiceBrakingChanged = onVoiceBrakingChanged,
                                    onVoiceHardwareChanged = onVoiceHardwareChanged,
                                    onVoiceCommunityChanged = onVoiceCommunityChanged,
                                    onVoiceSpeechRateSelected = onVoiceSpeechRateSelected,
                                    onCommunityAlertsChanged = onCommunityAlertsChanged,
                                    onCommunityAlertRadiusSelected = onCommunityAlertRadiusSelected,
                                    onAutoReportMlHazardsChanged = onAutoReportMlHazardsChanged,
                                    onPreviewVoiceAlert = onPreviewVoiceAlert,
                                    onOnDeviceMlChanged = onOnDeviceMlChanged,
                                    onCalibrateImu = onCalibrateImu,
                                    onResetCalibration = onResetCalibration,
                                    onScanDtcs = onScanDtcs,
                                    onToggleRecording = onToggleRecording,
                                    onShareLatestRecording = onShareLatestRecording,
                                    onExportStatsJson = onExportStatsJson,
                                    onExportAllTripsJson = onExportAllTripsJson,
                                    onLiveIslandEnabledChanged = onLiveIslandEnabledChanged,
                                    onRequestNotificationPermission = requestNotificationPermission,
                                    onOpenPromotedSettings = onOpenPromotedSettings,
                                    onOpenBatterySettings = onOpenBatterySettings,
                                )
                            }
                        }
                    }
                }
            }
            }
        }
        }

        TripSummaryOverlay(
            summary = uiState.activeTripSummary,
            canExportRecording = !uiState.recordingStatus.isRecording &&
                uiState.recordingStatus.lastSavedFileName != null,
            lastExportedFileName = uiState.tripExportState.lastExportedFileName,
            isExportingJson = uiState.isExportingTripJson,
            onDismiss = onDismissTripSummary,
            onExportRecording = onShareLatestRecording,
            onExportStatsJson = onExportStatsJson,
        )
    }

    if (showDevicePicker) {
        BluetoothDevicePickerDialog(
            devices = uiState.hardware.pairedDevices,
            hasPermission = uiState.hardware.hasBluetoothPermission,
            isBluetoothEnabled = uiState.hardware.isBluetoothEnabled,
            onDismiss = { showDevicePicker = false },
            onRefresh = onRefreshDevices,
            onDeviceSelected = { device ->
                showDevicePicker = false
                onSelectObd2Device(device)
            },
        )
    }
}
