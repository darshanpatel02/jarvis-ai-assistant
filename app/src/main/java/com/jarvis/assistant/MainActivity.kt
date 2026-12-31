package com.jarvis.assistant

import android.Manifest
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarvis.assistant.ai.AssistantBrain
import com.jarvis.assistant.control.PhoneController
import com.jarvis.assistant.data.*
import com.jarvis.assistant.service.AssistantAccessibilityService
import com.jarvis.assistant.service.AssistantNotificationService
import com.jarvis.assistant.service.AssistantOverlayService
import com.jarvis.assistant.service.WakeWordService
import com.jarvis.assistant.ui.overlay.AssistantCharacterView
import com.jarvis.assistant.voice.VoiceTtsManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var closeReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        closeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                finishAndRemoveTask()
            }
        }
        val filter = IntentFilter(AssistantOverlayService.BROADCAST_CLOSE_APP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(closeReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(closeReceiver, filter)
        }

        // Auto-start background wake listener silently if permissions are already granted!
        val cfg = AssistantConfig(this)
        if (cfg.wakeWordEnabled &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            !WakeWordService.isRunning
        ) {
            runCatching {
                val wake = Intent(this, WakeWordService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(wake)
                else startService(wake)
            }
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF00E5FF),
                    secondary = Color(0xFFF472B6),
                    background = Color(0xFF050814),
                    surface = Color(0xFF0F172A),
                    onPrimary = Color.Black,
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AssistantStudioScreen()
                }
            }
        }
    }

    override fun onDestroy() {
        closeReceiver?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantStudioScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val config = remember { AssistantConfig(context) }
    val phoneController = remember { PhoneController(context) }
    val studioBrain = remember { AssistantBrain(context, config) }
    val coroutineScope = rememberCoroutineScope()
    val installedApps = remember { phoneController.listLaunchableApps() }

    var speakingAnim by remember { mutableStateOf(false) }
    val tts = remember { VoiceTtsManager(context, config) { speakingAnim = it } }
    DisposableEffect(Unit) { onDispose { tts.shutdown() } }

    var selectedTab by remember { mutableIntStateOf(0) }
    var assistantName by remember { mutableStateOf(config.assistantName) }
    var ownerTitle by remember { mutableStateOf(config.ownerTitle) }
    var selectedCharacter by remember { mutableStateOf(config.characterStyle) }
    var customAvatarUri by remember { mutableStateOf(config.customAvatarUri) }
    var selectedTheme by remember { mutableStateOf(config.hudTheme) }
    var edgeGlowEnabled by remember { mutableStateOf(config.edgeGlowEnabled) }
    var continuousFollowUp by remember { mutableStateOf(config.continuousFollowUp) }
    var screenOffWake by remember { mutableStateOf(config.screenOffWakeEnabled) }
    var announceNotifs by remember { mutableStateOf(config.announceNotificationsEnabled) }
    var bubbleSizeDp by remember { mutableIntStateOf(config.bubbleSizeDp) }

    var selectedVoice by remember { mutableStateOf(config.voicePreset) }
    var selectedSysVoice by remember { mutableStateOf(config.selectedSystemVoiceName) }
    var pitch by remember { mutableFloatStateOf(config.customPitch) }
    var speed by remember { mutableFloatStateOf(config.customSpeed) }
    var selectedLanguage by remember { mutableStateOf(config.language) }
    var wakeEnabled by remember { mutableStateOf(config.wakeWordEnabled) }

    var offlineModelInstalled by remember { mutableStateOf(WakeWordService.isOfflineModelInstalled(context)) }
    var offlineModelStatus by remember { mutableStateOf(if (offlineModelInstalled) "Installed (100% Offline Ready)" else "Auto-downloading on Start") }
    var wakeDebugText by remember { mutableStateOf(config.lastWakeDebug) }

    var studioInput by remember { mutableStateOf("") }
    var studioReply by remember { mutableStateOf("") }

    var aiProvider by remember { mutableStateOf(config.aiProvider) }
    var apiKey by remember { mutableStateOf(config.geminiApiKey) }
    var aiBaseUrl by remember { mutableStateOf(config.aiBaseUrl) }
    var aiModelName by remember { mutableStateOf(config.aiModelName) }

    var customCommands by remember { mutableStateOf(config.getCustomCommands()) }
    var recentHistory by remember { mutableStateOf(config.getConversationHistory().reversed().take(10)) }
    var personalFacts by remember { mutableStateOf(config.getPersonalFacts()) }
    var savedLists by remember { mutableStateOf(config.getLists()) }
    var savedNotes by remember { mutableStateOf(config.getNotes()) }
    var appFilter by remember { mutableStateOf("") }

    var newTrigger by remember { mutableStateOf("") }
    var newActionType by remember { mutableStateOf("SPEAK") }
    var newActionTarget by remember { mutableStateOf("") }
    var newReply by remember { mutableStateOf("") }

    var isRunning by remember { mutableStateOf(WakeWordService.isRunning || AssistantOverlayService.isOverlayVisible) }
    var canDrawOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var accessibilityReady by remember { mutableStateOf(AssistantAccessibilityService.isRunning()) }
    var notifReady by remember { mutableStateOf(AssistantNotificationService.isConnected) }
    var canWriteSettings by remember { mutableStateOf(Settings.System.canWrite(context)) }
    var dndPolicyGranted by remember {
        val nm = context.getSystemService(NotificationManager::class.java)
        mutableStateOf(nm?.isNotificationPolicyAccessGranted == true)
    }
    var storageAllAccess by remember {
        mutableStateOf(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true)
    }
    var batteryIgnored by remember {
        val pm = context.getSystemService(PowerManager::class.java)
        mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }
    var guidedSetupActive by remember { mutableStateOf(false) }

    fun refreshStatus() {
        canDrawOverlay = Settings.canDrawOverlays(context)
        accessibilityReady = AssistantAccessibilityService.isRunning()
        notifReady = AssistantNotificationService.isConnected
        canWriteSettings = Settings.System.canWrite(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        dndPolicyGranted = nm?.isNotificationPolicyAccessGranted == true
        storageAllAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true
        val pm = context.getSystemService(PowerManager::class.java)
        batteryIgnored = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        isRunning = WakeWordService.isRunning || AssistantOverlayService.isOverlayVisible
        recentHistory = config.getConversationHistory().reversed().take(10)
        personalFacts = config.getPersonalFacts()
        savedLists = config.getLists()
        savedNotes = config.getNotes()
        offlineModelInstalled = WakeWordService.isOfflineModelInstalled(context)
        if (offlineModelInstalled) offlineModelStatus = "Installed (100% Offline Ready)"
        wakeDebugText = config.lastWakeDebug
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            wakeDebugText = config.lastWakeDebug
            offlineModelInstalled = WakeWordService.isOfflineModelInstalled(context)
            if (offlineModelInstalled) offlineModelStatus = "Installed (100% Offline Ready)"
            isRunning = WakeWordService.isRunning || AssistantOverlayService.isOverlayVisible
        }
    }

    fun startServicesNow() {
        config.wakeWordEnabled = true
        wakeEnabled = true
        val wakeIntent = Intent(context, WakeWordService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(wakeIntent)
        else context.startService(wakeIntent)

        if (Settings.canDrawOverlays(context)) {
            val overlayIntent = Intent(context, AssistantOverlayService::class.java).apply {
                action = AssistantOverlayService.ACTION_SHOW
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(overlayIntent)
            else context.startService(overlayIntent)
        }
        isRunning = true
    }

    fun stopServicesCompletely() {
        context.stopService(Intent(context, WakeWordService::class.java))
        val stopOverlay = Intent(context, AssistantOverlayService::class.java).apply {
            action = AssistantOverlayService.ACTION_STOP_ALL
        }
        runCatching { context.startService(stopOverlay) }
        context.stopService(Intent(context, AssistantOverlayService::class.java))
        isRunning = false
    }

    fun runNextGuidedSetupStep() {
        refreshStatus()
        when {
            !canDrawOverlay -> {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
            }
            !accessibilityReady -> {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            !batteryIgnored -> {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                    )
                }.onFailure {
                    guidedSetupActive = false
                    startServicesNow()
                }
            }
            else -> {
                guidedSetupActive = false
                startServicesNow()
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (guidedSetupActive) runNextGuidedSetupStep()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshStatus()
                if (guidedSetupActive && canDrawOverlay && accessibilityReady && batteryIgnored) {
                    guidedSetupActive = false
                    startServicesNow()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            customAvatarUri = uri.toString()
            config.customAvatarUri = customAvatarUri
            selectedCharacter = CharacterStyle.CUSTOM
            config.characterStyle = CharacterStyle.CUSTOM
        }
    }

    fun refreshOverlayStyle() {
        if (Settings.canDrawOverlays(context) && AssistantOverlayService.isOverlayVisible) {
            val i = Intent(context, AssistantOverlayService::class.java).apply {
                action = AssistantOverlayService.ACTION_REFRESH_STYLE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }
    }

    val primaryAccent = Color(android.graphics.Color.parseColor(selectedTheme.primaryHex))

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("$assistantName AI Studio", fontWeight = FontWeight.Bold, color = primaryAccent)
                        Text(
                            "${selectedCharacter.displayName} • ${selectedLanguage.nativeName}",
                            fontSize = 11.5.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0B1221))
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0B1221)) {
                val tabs = listOf(
                    "Home" to Icons.Default.Home,
                    "Character" to Icons.Default.Face,
                    "Voice & AI" to Icons.Default.RecordVoiceOver,
                    "Apps & Setup" to Icons.Default.Apps
                )
                tabs.forEachIndexed { idx, (label, icon) ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (selectedTab) {
                0 -> {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(26.dp))
                                .background(Brush.verticalGradient(listOf(Color(0xFF141E3A), Color(0xFF080D1B))))
                                .border(
                                    2.dp,
                                    Brush.linearGradient(listOf(Color(0xFFFF2E93), Color(0xFF00E5FF), Color(0xFFA855F7))),
                                    RoundedCornerShape(26.dp)
                                )
                                .padding(18.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                AndroidView(
                                    factory = { ctx ->
                                        AssistantCharacterView(ctx).apply {
                                            style = selectedCharacter
                                            hudTheme = selectedTheme
                                            customAvatarUri = config.customAvatarUri
                                            state = AssistantCharacterView.State.LISTENING
                                            actionProp = AssistantCharacterView.ActionProp.HEADPHONES
                                        }
                                    },
                                    update = { view ->
                                        view.style = selectedCharacter
                                        view.hudTheme = selectedTheme
                                        view.customAvatarUri = customAvatarUri
                                        view.state = if (speakingAnim) AssistantCharacterView.State.SPEAKING else AssistantCharacterView.State.LISTENING
                                        view.actionProp = if (speakingAnim) AssistantCharacterView.ActionProp.DONE else AssistantCharacterView.ActionProp.HEADPHONES
                                    },
                                    modifier = Modifier.size(180.dp)
                                )
                                Text(selectedCharacter.displayName, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                Text(
                                    if (isRunning) "Background & Screen-Off Active • Say \"Hey $assistantName\""
                                    else "Tap START to activate all access & wake listening",
                                    color = if (isRunning) Color(0xFF4ADE80) else primaryAccent,
                                    fontSize = 12.sp
                                )
                                Text(
                                    "Wake Engine: $wakeDebugText",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp
                                )
                                Spacer(Modifier.height(14.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            guidedSetupActive = true
                                            val perms = mutableListOf(
                                                Manifest.permission.RECORD_AUDIO,
                                                Manifest.permission.READ_CONTACTS,
                                                Manifest.permission.CALL_PHONE,
                                                Manifest.permission.READ_PHONE_STATE,
                                                Manifest.permission.ANSWER_PHONE_CALLS,
                                                Manifest.permission.READ_CALENDAR,
                                                Manifest.permission.WRITE_CALENDAR,
                                                Manifest.permission.ACCESS_FINE_LOCATION,
                                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                                Manifest.permission.SEND_SMS,
                                                Manifest.permission.CAMERA
                                            )
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                perms.add(Manifest.permission.POST_NOTIFICATIONS)
                                                perms.add(Manifest.permission.READ_MEDIA_IMAGES)
                                            } else {
                                                perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
                                            }
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                                perms.add(Manifest.permission.BLUETOOTH_CONNECT)
                                            }
                                            val missingRuntime = perms.any {
                                                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
                                            }
                                            if (missingRuntime) {
                                                permLauncher.launch(perms.toTypedArray())
                                            } else {
                                                runNextGuidedSetupStep()
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF22C55E))
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black)
                                        Spacer(Modifier.width(6.dp))
                                        Text("START", fontWeight = FontWeight.Bold, color = Color.Black)
                                    }

                                    Button(
                                        onClick = {
                                            guidedSetupActive = false
                                            stopServicesCompletely()
                                        },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                                    ) {
                                        Icon(Icons.Default.Stop, contentDescription = null, tint = Color.White)
                                        Spacer(Modifier.width(6.dp))
                                        Text("STOP", fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                            }
                        }
                    }

                    if (!accessibilityReady || !canDrawOverlay) {
                        item {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1B2E)),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("One-Time Android Access", fontWeight = FontWeight.Bold, color = Color(0xFFFACC15))
                                    Text(
                                        "Enable Overlay & Accessibility so $assistantName can pop up in background and control Chrome, WhatsApp, YouTube, and all APKs. On Android 13+, tap App Info → ⋮ → Allow restricted settings if Accessibility is greyed out.",
                                        fontSize = 12.sp,
                                        color = Color(0xFFCBD5E1)
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (!canDrawOverlay) {
                                            Button(onClick = {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                                )
                                            }) { Text("Allow Overlay", fontSize = 11.5.sp) }
                                        }
                                        if (!accessibilityReady) {
                                            Button(onClick = {
                                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                            }) { Text("Accessibility", fontSize = 11.5.sp) }
                                        }
                                        OutlinedButton(onClick = {
                                            context.startActivity(
                                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                            )
                                        }) { Text("App Info", fontSize = 11.5.sp) }
                                    }
                                }
                            }
                        }
                    }

                    // Silent Standalone App Chat / Type-to-Siri (Pop-up overlay remains pure voice!)
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Type to $assistantName (Standalone AI Studio)", fontWeight = FontWeight.Bold)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = studioInput,
                                        onValueChange = { studioInput = it },
                                        placeholder = { Text("Ask anything, math, weather, timer, Chrome...") },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    Button(onClick = {
                                        val q = studioInput.trim()
                                        if (q.isNotEmpty()) {
                                            studioInput = ""
                                            config.appendConversation("user", q)
                                            coroutineScope.launch {
                                                studioReply = "Working..."
                                                val res = studioBrain.processCommand(q) { step, _ ->
                                                    studioReply = step
                                                }
                                                studioReply = res.reply
                                                config.appendConversation("assistant", res.reply)
                                                refreshStatus()
                                            }
                                        }
                                    }) {
                                        Text("Run")
                                    }
                                }
                                if (studioReply.isNotBlank()) {
                                    Text(studioReply, fontSize = 12.5.sp, color = primaryAccent)
                                }
                            }
                        }
                    }

                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Complete Siri + Jarvis Android Suite", fontWeight = FontWeight.Bold)
                                Text("• Wake Anywhere: Say \"Hey Chikki\" / \"Hey Chikku\" in any app or screen off", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                                Text("• Calls & Inline Reply: Answer/Hang Up, Speaker, WhatsApp Video/Voice, Reply to sender", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                                Text("• Organization: Named Timers, Reminders (time/contact/place), Calendar, Lists & Notes", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                                Text("• Math, Units, Weather & Ambient: Bill split, conversions, live weather, rain/ocean audio", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                                Text("• Album OCR & Vision Agent: Download Aadhaar from Chrome + paste OTP + WhatsApp PDF", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                                Text("• Hardware & Fun: Show Grid, Brightness/Flashlight %, Parked Car GPS, Lumos/Nox, Dice", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                            }
                        }
                    }

                    if (recentHistory.isNotEmpty()) {
                        item {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Recent Voice Log", fontWeight = FontWeight.Bold)
                                        TextButton(onClick = {
                                            config.clearConversationHistory()
                                            recentHistory = emptyList()
                                        }) { Text("Clear", fontSize = 12.sp) }
                                    }
                                    recentHistory.take(6).forEach { entry ->
                                        Text(
                                            "${if (entry.role == "user") "You" else assistantName}: ${entry.text}",
                                            fontSize = 12.sp,
                                            color = if (entry.role == "user") Color(0xFF38BDF8) else Color(0xFFE2E8F0)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    item {
                        Text("Pick Character (Video Mascot, Anime, Pet, Jarvis, Ultron)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Spacer(Modifier.height(8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(CharacterStyle.entries) { style ->
                                val active = style == selectedCharacter
                                Column(
                                    modifier = Modifier
                                        .width(155.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (active) Color(0xFF172542) else Color(0xFF0F172A))
                                        .border(
                                            width = if (active) 2.dp else 1.dp,
                                            color = if (active) primaryAccent else Color(0xFF1E293B),
                                            shape = RoundedCornerShape(18.dp)
                                        )
                                        .clickable {
                                            if (style == CharacterStyle.CUSTOM && customAvatarUri.isBlank()) {
                                                galleryLauncher.launch(arrayOf("image/*"))
                                            } else {
                                                selectedCharacter = style
                                                config.characterStyle = style
                                                refreshOverlayStyle()
                                            }
                                        }
                                        .padding(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    val thumbRes = when (style) {
                                        CharacterStyle.CHIBI_BUDDY -> R.drawable.char_chibi_buddy
                                        CharacterStyle.ANIME_GIRL -> R.drawable.char_anime_girl
                                        CharacterStyle.ANIME_BOY -> R.drawable.char_anime_boy
                                        CharacterStyle.CYBER_PET -> R.drawable.char_cyber_pet
                                        CharacterStyle.JARVIS -> R.drawable.char_jarvis_core
                                        CharacterStyle.ULTRON -> R.drawable.char_ultron_core
                                        CharacterStyle.CUSTOM -> R.drawable.char_chibi_buddy
                                    }
                                    Image(
                                        painter = painterResource(thumbRes),
                                        contentDescription = style.displayName,
                                        modifier = Modifier.size(84.dp).clip(CircleShape).background(Color(0xFF080E1E))
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text(style.displayName, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text(style.tagline, fontSize = 10.5.sp, color = Color(0xFF94A3B8))
                                }
                            }
                        }
                    }

                    item {
                        OutlinedButton(
                            onClick = { galleryLauncher.launch(arrayOf("image/*")) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Upload Custom Photo / Anime Character")
                        }
                    }

                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Screen Edge Glow & Character Size", fontWeight = FontWeight.Bold)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(HudTheme.entries) { theme ->
                                        FilterChip(
                                            selected = theme == selectedTheme,
                                            onClick = { selectedTheme = theme; config.hudTheme = theme; refreshOverlayStyle() },
                                            label = { Text(theme.displayName) }
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Full-Screen Rainbow Edge Glow")
                                    Switch(
                                        checked = edgeGlowEnabled,
                                        onCheckedChange = { edgeGlowEnabled = it; config.edgeGlowEnabled = it; refreshOverlayStyle() }
                                    )
                                }
                                Text("Character Pop-Up Size: ${bubbleSizeDp}dp", fontSize = 13.sp)
                                Slider(
                                    value = bubbleSizeDp.toFloat(),
                                    onValueChange = { bubbleSizeDp = it.toInt(); config.bubbleSizeDp = bubbleSizeDp },
                                    valueRange = 54f..112f
                                )
                            }
                        }
                    }
                }

                2 -> {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Identity, Background & Screen-Off Wake", fontWeight = FontWeight.Bold)
                                OutlinedTextField(
                                    value = assistantName,
                                    onValueChange = { assistantName = it; config.assistantName = it },
                                    label = { Text("Assistant Name (e.g. Chikki or Chikku — both match automatically)") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = ownerTitle,
                                    onValueChange = { ownerTitle = it; config.ownerTitle = it },
                                    label = { Text("Call Me (Boss, Owner, Sir, Ma'am...)") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Screen-Off Wake Lock (Wake Display)", fontSize = 13.sp)
                                    Switch(
                                        checked = screenOffWake,
                                        onCheckedChange = { screenOffWake = it; config.screenOffWakeEnabled = it }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Announce Incoming Calls & Messages aloud", fontSize = 13.sp)
                                    Switch(
                                        checked = announceNotifs,
                                        onCheckedChange = { announceNotifs = it; config.announceNotificationsEnabled = it }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Follow-Up Listen (\"Say next, or 'bas'\")", fontSize = 13.sp)
                                    Switch(
                                        checked = continuousFollowUp,
                                        onCheckedChange = { continuousFollowUp = it; config.continuousFollowUp = it }
                                    )
                                }
                                HorizontalDivider(color = Color(0xFF1E293B))
                                Text("100% Offline Wake Model (Vosk ~36 MB)", fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                Text(
                                    "Status: $offlineModelStatus — downloads automatically on Start so \"Hey $assistantName\" works in any background app or screen off.",
                                    fontSize = 12.sp,
                                    color = Color(0xFF94A3B8)
                                )
                                Button(
                                    enabled = !WakeWordService.isOfflineModelDownloading,
                                    onClick = {
                                        WakeWordService.downloadOfflineModelAsync(
                                            context = context,
                                            onProgress = { msg -> offlineModelStatus = msg },
                                            onComplete = { ok ->
                                                offlineModelInstalled = ok
                                                offlineModelStatus = if (ok) "Installed (100% Offline Ready)" else "Download failed — check internet"
                                            }
                                        )
                                    }
                                ) {
                                    Text(if (offlineModelInstalled) "Re-download Offline Wake Model" else "Download Offline Wake Model")
                                }
                            }
                        }
                    }

                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Indian Language", fontWeight = FontWeight.Bold)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(AssistantLanguage.entries) { lang ->
                                        FilterChip(
                                            selected = lang == selectedLanguage,
                                            onClick = { selectedLanguage = lang; config.language = lang; tts.applySettings() },
                                            label = { Text("${lang.displayName} (${lang.nativeName})") }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        val systemVoices = remember(selectedLanguage, tts.isReady) {
                            tts.getAvailableVoicesForCurrentLanguage()
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Voice Style (Girl / Boy / Jarvis / Ultron / Pet)", fontWeight = FontWeight.Bold)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(VoicePreset.entries) { preset ->
                                        FilterChip(
                                            selected = preset == selectedVoice,
                                            onClick = {
                                                selectedVoice = preset
                                                config.voicePreset = preset
                                                pitch = preset.pitch
                                                speed = preset.speed
                                                config.customPitch = pitch
                                                config.customSpeed = speed
                                                selectedSysVoice = ""
                                                config.selectedSystemVoiceName = ""
                                            },
                                            label = { Text(preset.displayName) }
                                        )
                                    }
                                }
                                if (systemVoices.isNotEmpty()) {
                                    Text("Device Installed Voices (${systemVoices.size}):", fontSize = 12.sp, color = Color(0xFF94A3B8))
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(systemVoices.take(10)) { v ->
                                            FilterChip(
                                                selected = v.name == selectedSysVoice,
                                                onClick = { selectedSysVoice = v.name; config.selectedSystemVoiceName = v.name; tts.applySettings() },
                                                label = { Text(v.name.substringAfterLast("-").take(14)) }
                                            )
                                        }
                                    }
                                }
                                Text("Pitch: ${"%.2f".format(pitch)}x", fontSize = 13.sp)
                                Slider(value = pitch, onValueChange = { pitch = it; config.customPitch = it }, valueRange = 0.5f..2.0f)
                                Text("Speed: ${"%.2f".format(speed)}x", fontSize = 13.sp)
                                Slider(value = speed, onValueChange = { speed = it; config.customSpeed = it }, valueRange = 0.5f..2.0f)
                                Button(onClick = { tts.speak(config.language.wakeGreeting) }) {
                                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Test Voice")
                                }
                            }
                        }
                    }

                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Autonomous Vision & AI Brain Key (Gemini or Groq/OpenAI)", fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = aiProvider == "GEMINI",
                                        onClick = { aiProvider = "GEMINI"; config.aiProvider = "GEMINI" },
                                        label = { Text("Google Gemini") }
                                    )
                                    FilterChip(
                                        selected = aiProvider == "OPENAI_COMPAT",
                                        onClick = { aiProvider = "OPENAI_COMPAT"; config.aiProvider = "OPENAI_COMPAT" },
                                        label = { Text("Groq / OpenAI") }
                                    )
                                }
                                OutlinedTextField(
                                    value = apiKey,
                                    onValueChange = { apiKey = it; config.geminiApiKey = it },
                                    label = { Text("API Key (auto-detects Gemini / Groq / OpenRouter)") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                if (aiProvider == "OPENAI_COMPAT") {
                                    OutlinedTextField(
                                        value = aiBaseUrl,
                                        onValueChange = { aiBaseUrl = it; config.aiBaseUrl = it },
                                        label = { Text("Endpoint URL") },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = aiModelName,
                                        onValueChange = { aiModelName = it; config.aiModelName = it },
                                        label = { Text("Model Name") },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Full Phone Access Setup", fontWeight = FontWeight.Bold)
                                PermissionRow("Edge Glow & Floating Pop-Up", canDrawOverlay) {
                                    context.startActivity(
                                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    )
                                }
                                PermissionRow("Accessibility (Control All APKs)", accessibilityReady) {
                                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                }
                                PermissionRow("Notification & OTP Reader", notifReady) {
                                    runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                                }
                                PermissionRow("Documents & All Files Access", storageAllAccess) {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                                            )
                                        }
                                    }
                                }
                                PermissionRow("Battery Unrestricted (Screen-Off Wake)", batteryIgnored) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                                        )
                                    }
                                }
                                PermissionRow("Modify System Settings (Brightness %)", canWriteSettings) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                                        )
                                    }
                                }
                                PermissionRow("Do Not Disturb / Focus Access", dndPolicyGranted) {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                                    }
                                }
                                PermissionRow("Set as Default Phone Assistant", false) {
                                    runCatching { context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Background Wake-Word Listening")
                                    Switch(
                                        checked = wakeEnabled,
                                        onCheckedChange = { wakeEnabled = it; config.wakeWordEnabled = it }
                                    )
                                }
                            }
                        }
                    }

                    if (personalFacts.isNotEmpty() || savedLists.isNotEmpty() || savedNotes.isNotEmpty()) {
                        item {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Personal Memory, Lists & Notes (Siri Vault)", fontWeight = FontWeight.Bold)
                                    personalFacts.forEach { (k, v) ->
                                        Text("• Memory [$k]: $v", fontSize = 12.5.sp, color = Color(0xFFCBD5E1))
                                    }
                                    savedLists.forEach { (listName, itemsList) ->
                                        Text("• List [$listName]: ${itemsList.joinToString(", ")}", fontSize = 12.5.sp, color = Color(0xFF38BDF8))
                                    }
                                    savedNotes.forEach { (title, body) ->
                                        Text("• Note [$title]: $body", fontSize = 12.5.sp, color = Color(0xFFF472B6))
                                    }
                                }
                            }
                        }
                    }

                    item {
                        val filteredApps = remember(appFilter, installedApps) {
                            if (appFilter.isBlank()) installedApps.take(24)
                            else installedApps.filter { it.label.contains(appFilter, true) }.take(24)
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("All Installed APKs (${installedApps.size} Apps)", fontWeight = FontWeight.Bold)
                                OutlinedTextField(
                                    value = appFilter,
                                    onValueChange = { appFilter = it },
                                    placeholder = { Text("Search installed apps...") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(filteredApps) { app ->
                                        AssistChip(
                                            onClick = { phoneController.openAppByName(app.label) },
                                            label = { Text(app.label, maxLines = 1) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Custom Voice Commands & Macros", fontWeight = FontWeight.Bold)
                                customCommands.forEachIndexed { idx, cmd ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("\"${cmd.triggerPhrase}\" → ${cmd.actionType}", fontWeight = FontWeight.SemiBold, color = primaryAccent, fontSize = 13.sp)
                                            Text(cmd.replyText, fontSize = 12.sp, color = Color(0xFF94A3B8))
                                        }
                                        IconButton(onClick = {
                                            val updated = customCommands.toMutableList().apply { removeAt(idx) }
                                            customCommands = updated
                                            config.saveCustomCommands(updated)
                                        }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color(0xFFEF4444))
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = newTrigger,
                                    onValueChange = { newTrigger = it },
                                    label = { Text("When I say...") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(listOf("SPEAK", "OPEN_APP", "OPEN_SEARCH", "FLASHLIGHT_ON", "SCROLL_DOWN")) { type ->
                                        FilterChip(
                                            selected = newActionType == type,
                                            onClick = { newActionType = type },
                                            label = { Text(type, fontSize = 11.sp) }
                                        )
                                    }
                                }
                                if (newActionType == "OPEN_APP" || newActionType == "OPEN_SEARCH") {
                                    OutlinedTextField(
                                        value = newActionTarget,
                                        onValueChange = { newActionTarget = it },
                                        label = { Text(if (newActionType == "OPEN_APP") "App Name (e.g. Instagram)" else "Google Search Query") },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                OutlinedTextField(
                                    value = newReply,
                                    onValueChange = { newReply = it },
                                    label = { Text("Assistant replies...") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        if (newTrigger.isNotBlank() && newReply.isNotBlank()) {
                                            val updated = customCommands + CustomCommand(
                                                triggerPhrase = newTrigger.trim(),
                                                actionType = newActionType,
                                                actionTarget = newActionTarget.trim(),
                                                replyText = newReply.trim()
                                            )
                                            customCommands = updated
                                            config.saveCustomCommands(updated)
                                            newTrigger = ""
                                            newActionTarget = ""
                                            newReply = ""
                                        }
                                    }
                                ) {
                                    Text("Save Custom Command")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PermissionRow(title: String, granted: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, modifier = Modifier.weight(1f), fontSize = 13.5.sp)
        TextButton(onClick = onClick) {
            Text(
                if (granted) "Enabled" else "Enable",
                color = if (granted) Color(0xFF22C55E) else Color(0xFFF59E0B),
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
