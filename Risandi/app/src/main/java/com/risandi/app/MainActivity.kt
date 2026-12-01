package com.risandi.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import rikka.shizuku.Shizuku
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

private val BgDark = Color(0xFF0D0B14)
private val CardDark = Color(0xFF181524)
private val AccentPurple = Color(0xFF7C4DFF)
private val AccentCyan = Color(0xFF00E5FF)
private val TextDim = Color(0xFF9B94B0)

class MainActivity : ComponentActivity() {

    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        val msg = if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            "Izin Shizuku Diberikan!"
        } else {
            "Izin Shizuku Ditolak."
        }
        runOnUiThread {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeExecutor.appContext = this.applicationContext
        try {
            Shizuku.addRequestPermissionResultListener(shizukuListener)
        } catch (_: Throwable) {}
        
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = BgDark, surface = CardDark, primary = AccentPurple)) {
                RisandiRootApp()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuListener)
        } catch (_: Throwable) {}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RisandiRootApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loggedIn by remember { mutableStateOf(false) }
    var showMiniBanner by remember { mutableStateOf(PrefsStore.getMiniBanner(context)) }
    var customBgUri by remember { mutableStateOf(PrefsStore.getBgUri(context)?.let { Uri.parse(it) }) }
    var activeFooterTab by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf("Siap eksekusi.") }
    var updateInfo by remember { mutableStateOf("Cek update...") }
    var deviceSpec by remember { mutableStateOf(BridgeExecutor.deviceSpec) }
    var selectedCpu by remember { mutableStateOf(PrefsStore.getCpuProfile(context)) }
    var hudActive by remember { mutableStateOf(false) }
    var showAccountDialog by remember { mutableStateOf(false) }
    var popupTitle by remember { mutableStateOf<String?>(null) }
    var popupBody by remember { mutableStateOf("") }

    val drawerState = rememberDrawerState(DrawerValue.Closed)

    LaunchedEffect(Unit) {
        BridgeExecutor.activeRoute = PrefsStore.getRoute(context)
        BridgeExecutor.wirelessHostPort = PrefsStore.getWirelessIp(context)
        BridgeExecutor.selectedCpuProfile = selectedCpu
        deviceSpec = BridgeExecutor.detectDeviceInfo()
        updateInfo = BridgeExecutor.checkOnlineUpdate()
    }

    val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
            customBgUri = uri
            PrefsStore.setBgUri(context, uri.toString())
        }
    }

    val singlePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        popupTitle = "Status Izin"
        popupBody = if (granted) "Izin aktif penuh tanpa hambatan." else "Izin ditolak."
    }

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            context.startForegroundService(Intent(context, RisandiPcapVpnService::class.java))
            popupTitle = "Izin VPN PCAP"
            popupBody = "VPN PCAP + Forwarder aktif penuh."
        }
    }

    if (popupTitle != null) {
        AlertDialog(
            onDismissRequest = { popupTitle = null },
            title = { Text(popupTitle!!, fontWeight = FontWeight.Bold) },
            text = { Text(popupBody, fontFamily = if (popupTitle!!.contains("Hexdump")) FontFamily.Monospace else FontFamily.Default, fontSize = 12.sp) },
            confirmButton = { TextButton(onClick = { popupTitle = null }) { Text("Oke") } }
        )
    }

    if (showAccountDialog) {
        AccountManagerDialog(onDismiss = { showAccountDialog = false })
    }

    if (!loggedIn) {
        LoginScreen(updateInfo = updateInfo, onSuccess = { loggedIn = true })
        return
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = Color.White,
                drawerContentColor = Color(0xFF1F1F1F),
                modifier = Modifier.width(290.dp)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Box(
                        modifier = Modifier.size(56.dp).clip(CircleShape).background(AccentPurple),
                        contentAlignment = Alignment.Center
                    ) {
                        Text((AuthManager.currentApkUser ?: "R").take(1).uppercase(), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(AuthManager.currentApkUser ?: "Guest", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                    Text("${if (AuthManager.isGuestMode) "Guest" else "Member"} • $updateInfo", fontSize = 12.sp, color = Color.Gray)
                }
                HorizontalDivider(color = Color(0xFFE0E0E0))
                Spacer(Modifier.height(6.dp))

                DrawerRow(Icons.Default.Home, "Utama", activeFooterTab == 0) { activeFooterTab = 0; scope.launch { drawerState.close() } }
                DrawerRow(Icons.Default.Radar, "Sadap PCAP", activeFooterTab == 1) { activeFooterTab = 1; scope.launch { drawerState.close() } }
                DrawerRow(Icons.Default.Usb, "Jalur Izin", activeFooterTab == 2) { activeFooterTab = 2; scope.launch { drawerState.close() } }
                DrawerRow(Icons.Default.MusicNote, "Musik", activeFooterTab == 3) { activeFooterTab = 3; scope.launch { drawerState.close() } }
                DrawerRow(Icons.Default.Public, "Remote Web", activeFooterTab == 4) { activeFooterTab = 4; scope.launch { drawerState.close() } }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = Color(0xFFE0E0E0))

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.ViewCarousel, null, tint = Color.DarkGray)
                        Spacer(Modifier.width(14.dp))
                        Text("Mini Banner", color = Color.Black, fontSize = 14.sp)
                    }
                    Switch(checked = showMiniBanner, onCheckedChange = {
                        showMiniBanner = it; PrefsStore.setMiniBanner(context, it)
                    })
                }

                DrawerRow(Icons.Default.Wallpaper, "Ganti Background", false) {
                    bgPicker.launch(arrayOf("image/*"))
                    scope.launch { drawerState.close() }
                }
                DrawerRow(Icons.Default.ManageAccounts, "Kelola Akun", false) {
                    if (!AuthManager.isGuestMode) showAccountDialog = true
                    else { popupTitle = "Akses Terbatas"; popupBody = "Hanya member terdaftar yang bisa kelola akun." }
                    scope.launch { drawerState.close() }
                }
                DrawerRow(Icons.Default.Sync, "Cek Update", false) {
                    scope.launch {
                        updateInfo = BridgeExecutor.checkOnlineUpdate()
                        popupTitle = "Update Online"; popupBody = updateInfo
                        drawerState.close()
                    }
                }
                DrawerRow(Icons.Default.Logout, "Keluar Akun", false) {
                    loggedIn = false; scope.launch { drawerState.close() }
                }
            }
        }
    ) {
        Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
            if (customBgUri != null) {
                AsyncImage(model = customBgUri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)))
            }

            Scaffold(
                containerColor = Color.Transparent,
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, "Menu", tint = Color.White)
                            }
                        },
                        title = { Text("Risandi", fontWeight = FontWeight.Bold, color = Color.White) },
                        actions = {
                            Text(BridgeExecutor.activeRoute.label, color = AccentCyan, fontSize = 12.sp, modifier = Modifier.padding(end = 14.dp))
                        }
                    )
                },
                bottomBar = {
                    NavigationBar(containerColor = Color(0xFF14111F), tonalElevation = 0.dp) {
                        val navItems = listOf(
                            Triple(Icons.Default.Home, "Home", 0),
                            Triple(Icons.Default.Timeline, "Jitter", 1),
                            Triple(Icons.Default.DeveloperMode, "Izin", 2),
                            Triple(Icons.Default.LibraryMusic, "Musik", 3),
                            Triple(Icons.Default.Language, "Web", 4)
                        )
                        navItems.forEach { (icon, label, idx) ->
                            NavigationBarItem(
                                selected = activeFooterTab == idx,
                                onClick = { activeFooterTab = idx },
                                icon = { Icon(icon, label) },
                                label = { Text(label, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = AccentPurple, selectedTextColor = AccentPurple,
                                    unselectedIconColor = TextDim, unselectedTextColor = TextDim,
                                    indicatorColor = AccentPurple.copy(alpha = 0.16f)
                                )
                            )
                        }
                    }
                }
            ) { pad ->
                Box(modifier = Modifier.fillMaxSize().padding(pad)) {
                    when (activeFooterTab) {
                        0 -> DashboardTab(
                            showMiniBanner = showMiniBanner,
                            deviceSpec = deviceSpec,
                            selectedCpu = selectedCpu,
                            statusText = statusText,
                            onSelectCpu = { prof ->
                                selectedCpu = prof; PrefsStore.setCpuProfile(context, prof)
                                scope.launch { BridgeExecutor.applyCpuProfile(prof) { statusText = it } }
                            },
                            onOptcClick = { scope.launch { BridgeExecutor.runOptcAllInOne(selectedCpu) { statusText = it } } },
                            onRestoreClick = { scope.launch { BridgeExecutor.restoreDefaults { statusText = it } } },
                            onToggleHud = {
                                if (!Settings.canDrawOverlays(context)) {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                                } else if (hudActive) {
                                    context.startService(Intent(context, FloatingJitterService::class.java).apply { action = "STOP_HUD" })
                                    hudActive = false
                                } else {
                                    context.startForegroundService(Intent(context, FloatingJitterService::class.java))
                                    hudActive = true
                                }
                            },
                            onOpenPcap = { activeFooterTab = 1 }
                        )
                        1 -> LivePcapTab(
                            hudActive = hudActive,
                            onToggleHud = {
                                if (!Settings.canDrawOverlays(context)) {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                                } else if (hudActive) {
                                    context.startService(Intent(context, FloatingJitterService::class.java).apply { action = "STOP_HUD" })
                                    hudActive = false
                                } else {
                                    context.startForegroundService(Intent(context, FloatingJitterService::class.java))
                                    hudActive = true
                                }
                            },
                            onStartVpn = {
                                val prep = VpnService.prepare(context)
                                if (prep != null) vpnLauncher.launch(prep)
                                else {
                                    context.startForegroundService(Intent(context, RisandiPcapVpnService::class.java))
                                    popupTitle = "VPN PCAP"; popupBody = "VPN PCAP + Forwarder aktif penuh."
                                }
                            },
                            onStopVpn = {
                                context.startService(Intent(context, RisandiPcapVpnService::class.java).apply { action = "STOP_PCAP" })
                            }
                        )
                        2 -> BridgeAndPermissionsTab(
                            onPopup = { t, b -> popupTitle = t; popupBody = b },
                            onAskPerm = { perm -> singlePermLauncher.launch(perm) },
                            onAskOverlay = {
                                if (!Settings.canDrawOverlays(context)) {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                                } else { popupTitle = "Izin Overlay"; popupBody = "Notifikasi mengambang sudah aktif penuh." }
                            },
                            onAskShizuku = {
                                BridgeExecutor.requestShizukuPermission()
                                popupTitle = "Izin Shizuku"
                                popupBody = if (BridgeExecutor.isShizukuReady()) "Shizuku Persistent aktif penuh."
                                else "Pop-up Shizuku dipanggil. Jika gagal, pakai OTG atau aShell."
                            },
                            onAskVpn = {
                                val prep = VpnService.prepare(context)
                                if (prep != null) vpnLauncher.launch(prep)
                                else { popupTitle = "Izin VPN"; popupBody = "Izin VPN sudah aktif penuh." }
                            }
                        )
                        3 -> MusicAutoScanTab(onBlocked = { msg -> popupTitle = "Akses Terkunci"; popupBody = msg })
                        4 -> WebRemoteTab()
                    }
                }
            }
        }
    }
}

@Composable
fun AccountManagerDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var users by remember { mutableStateOf(AuthManager.getUsers(ctx).toMap()) }
    var newU by remember { mutableStateOf("") }
    var newP by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kelola Akun (APK & Web)", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = newU, onValueChange = { newU = it }, label = { Text("Username") }, singleLine = true)
                OutlinedTextField(value = newP, onValueChange = { newP = it }, label = { Text("Password") }, singleLine = true)
                Button(onClick = {
                    if (newU.isNotBlank()) {
                        AuthManager.addOrUpdateUser(ctx, newU, newP)
                        users = AuthManager.getUsers(ctx).toMap()
                        newU = ""; newP = ""
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Simpan / Tambah") }
                HorizontalDivider()
                users.keys.forEach { u ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(u, fontSize = 13.sp)
                        if (!u.equals("public", true)) {
                            TextButton(onClick = {
                                AuthManager.deleteUser(ctx, u)
                                users = AuthManager.getUsers(ctx).toMap()
                            }) { Text("Hapus", color = Color(0xFFFF6B6B), fontSize = 12.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tutup") } }
    )
}

@Composable
private fun DrawerRow(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp)).background(if (selected) Color(0xFFEDE7F6) else Color.Transparent)
            .clickable { onClick() }.padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = if (selected) Color(0xFF6200EE) else Color(0xFF5F6368))
        Spacer(Modifier.width(18.dp))
        Text(label, color = if (selected) Color(0xFF6200EE) else Color(0xFF202124), fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, fontSize = 14.sp)
    }
}

@Composable
fun LoginScreen(updateInfo: String, onSuccess: () -> Unit) {
    val context = LocalContext.current
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().background(BgDark).padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Risandi", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Text(updateInfo, color = TextDim, fontSize = 12.sp)
        Spacer(Modifier.height(22.dp))
        OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Username") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Password") }, modifier = Modifier.fillMaxWidth())
        if (err.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Text(err, color = Color(0xFFFF6B6B), fontSize = 13.sp) }
        Spacer(Modifier.height(18.dp))
        Button(onClick = {
            if (AuthManager.authenticate(context, user, pass)) onSuccess() else err = "Username atau password salah."
        }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Masuk") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { AuthManager.authenticate(context, "public", ""); onSuccess() }, modifier = Modifier.fillMaxWidth().height(46.dp)) { Text("Lanjut Guest") }
    }
}

@Composable
fun DashboardTab(
    showMiniBanner: Boolean,
    deviceSpec: DeviceSpecInfo,
    selectedCpu: CpuProfile,
    statusText: String,
    onSelectCpu: (CpuProfile) -> Unit,
    onOptcClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onToggleHud: () -> Unit,
    onOpenPcap: () -> Unit
) {
    val ping by PcapEngineState.currentPingMs.collectAsState()
    val jitter by PcapEngineState.currentJitterMs.collectAsState()
    val history by PcapEngineState.jitterHistory.collectAsState()
    val edgeIp by PcapEngineState.activeEdgeIp.collectAsState()
    val pagerState = rememberPagerState(pageCount = { 3 })

    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showMiniBanner) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(20.dp))
                        .background(Brush.horizontalGradient(listOf(AccentPurple, Color(0xFF311B92)))).padding(18.dp),
                    contentAlignment = Alignment.BottomStart
                ) {
                    Column {
                        Text("Risandi OPTC", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("${deviceSpec.fullName} • ${deviceSpec.oemSkin}", color = Color.White.copy(0.85f), fontSize = 12.sp)
                    }
                }
            }
        }

        item {
            val quickTabs = listOf(
                Triple(Icons.Default.Bolt, "Boost 1-Klik", onOptcClick),
                Triple(Icons.Default.StopCircle, "Rem Sistem", onRestoreClick),
                Triple(Icons.Default.PictureInPictureAlt, "HUD Jitter", onToggleHud),
                Triple(Icons.Default.Radar, "Sadap Live", onOpenPcap)
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(quickTabs) { (icon, label, action) ->
                    Column(
                        modifier = Modifier.width(86.dp).clip(RoundedCornerShape(18.dp)).background(CardDark)
                            .border(1.dp, AccentPurple.copy(0.3f), RoundedCornerShape(18.dp))
                            .clickable { action() }.padding(vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(icon, null, tint = AccentPurple, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(label, fontSize = 11.sp, color = Color.White)
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                CpuProfile.entries.forEach { prof ->
                    FilterChip(selected = selectedCpu == prof, onClick = { onSelectCpu(prof) }, label = { Text(prof.label, fontSize = 11.sp) }, modifier = Modifier.weight(1f))
                }
            }
        }

        item {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth()) { page ->
                when (page) {
                    0 -> Column(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(CardDark).padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Ringkasan Live", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text("1/3 Geser ->", color = TextDim, fontSize = 11.sp)
                        }
                        Spacer(Modifier.height(14.dp))
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(146.dp)) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawArc(Color(0xFF2A243F), 0f, 360f, false, style = Stroke(24f))
                                val sweep = ((100.0 - jitter.coerceAtMost(50.0) * 2).toFloat() / 100f) * 360f
                                drawArc(Brush.sweepGradient(listOf(AccentPurple, AccentCyan, AccentPurple)), -90f, sweep.coerceIn(30f, 360f), false, style = Stroke(24f, cap = StrokeCap.Round))
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("%.1f ms".format(ping), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                Text("Jitter %.2f".format(jitter), color = TextDim, fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(statusText, color = AccentCyan, fontSize = 12.sp)
                    }
                    1 -> Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(CardDark).padding(18.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Grafik Jitter Live", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text("2/3 Geser ->", color = TextDim, fontSize = 11.sp)
                        }
                        Spacer(Modifier.height(14.dp))
                        Canvas(modifier = Modifier.fillMaxWidth().height(140.dp)) {
                            if (history.size > 1) {
                                val maxVal = (history.maxOrNull() ?: 10f).coerceAtLeast(5f)
                                val stepX = size.width / (history.size - 1)
                                val path = Path()
                                history.forEachIndexed { i, v ->
                                    val x = i * stepX; val y = size.height - (v / maxVal) * size.height
                                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                    drawCircle(AccentCyan, 5f, Offset(x, y))
                                }
                                drawPath(path, AccentPurple, style = Stroke(6f, cap = StrokeCap.Round))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("Edge: $edgeIp", color = TextDim, fontSize = 12.sp)
                    }
                    else -> Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(CardDark).padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Info Perangkat", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text("3/3", color = TextDim, fontSize = 11.sp)
                        }
                        SpecLine("Perangkat", deviceSpec.fullName)
                        SpecLine("Device ID", deviceSpec.deviceId)
                        SpecLine("OS Skin", deviceSpec.oemSkin)
                        SpecLine("Android", deviceSpec.androidVer)
                        SpecLine("Kernel", deviceSpec.kernelGki)
                        SpecLine("Firmware", deviceSpec.fwPlatform)
                        SpecLine("Memori", deviceSpec.memoryBus)
                        if (deviceSpec.isOneUi9OrSdk36) Text("Mode Khusus: One UI 9 / Android 16 Aktif", color = Color(0xFF69F0AE), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SpecLine(k: String, v: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(k, color = TextDim, fontSize = 12.sp)
        Text(v, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun LivePcapTab(hudActive: Boolean, onToggleHud: () -> Unit, onStartVpn: () -> Unit, onStopVpn: () -> Unit) {
    val selectedGame by PcapEngineState.selectedGame.collectAsState()
    val capturing by PcapEngineState.isCapturing.collectAsState()
    val packets by PcapEngineState.packets.collectAsState()
    val ping by PcapEngineState.currentPingMs.collectAsState()
    val jitter by PcapEngineState.currentJitterMs.collectAsState()
    val loss by PcapEngineState.packetLossPct.collectAsState()

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text("Pilih Game (PCAP + Forwarder)", color = Color.White, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(PcapEngineState.games) { g ->
                FilterChip(selected = selectedGame.id == g.id, onClick = { PcapEngineState.selectedGame.value = g }, label = { Text(g.title, fontSize = 12.sp) })
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = if (capturing) onStopVpn else onStartVpn, modifier = Modifier.weight(1f)) {
                Text(if (capturing) "Stop" else "Start")
            }
            OutlinedButton(onClick = onToggleHud, modifier = Modifier.weight(1f)) {
                Text(if (hudActive) "Tutup HUD" else "HUD Melayang")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Ping %.1f ms • Jitter %.2f ms • Loss %.1f%%".format(ping, jitter, loss), color = AccentCyan, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(packets) { p ->
                Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardDark).padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("${p.proto} • ${p.destIp}:${p.destPort}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(p.hostOrUrl, color = TextDim, fontSize = 11.sp)
                    }
                    Text("%.1f ms".format(p.rttMs), color = AccentPurple, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun BridgeAndPermissionsTab(
    onPopup: (String, String) -> Unit,
    onAskPerm: (String) -> Unit,
    onAskOverlay: () -> Unit,
    onAskShizuku: () -> Unit,
    onAskVpn: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var route by remember { mutableStateOf(BridgeExecutor.activeRoute) }
    var ipPort by remember { mutableStateOf(BridgeExecutor.wirelessHostPort) }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Jalur Koneksi", color = Color.White, fontWeight = FontWeight.Bold) }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                BridgeCard("Shizuku", if (BridgeExecutor.isShizukuReady()) "Aktif" else "Minta Izin", route == BridgeRoute.SHIZUKU, Modifier.weight(1f)) {
                    route = BridgeRoute.SHIZUKU; BridgeExecutor.activeRoute = route; PrefsStore.setRoute(context, route); onAskShizuku()
                }
                BridgeCard("ADB via OTG", "Scan Kabel USB", route == BridgeRoute.USB_OTG, Modifier.weight(1f)) {
                    route = BridgeRoute.USB_OTG; BridgeExecutor.activeRoute = route; PrefsStore.setRoute(context, route)
                    val usbMsg = BridgeExecutor.detectUsbOtgAdb(context)
                    onPopup("Hexdump & USB OTG", "$usbMsg\n\n${BridgeExecutor.getHexdumpPreload(route)}")
                }
            }
        }

        item {
            Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CardDark).padding(14.dp)) {
                Text("Wireless ADB & aShell", color = Color.White, fontWeight = FontWeight.SemiBold)
                Text("Debugging nirkabel rasa USB (Android 11-16)", color = TextDim, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = ipPort, onValueChange = {
                    ipPort = it; BridgeExecutor.wirelessHostPort = it; PrefsStore.setWirelessIp(context, it)
                }, label = { Text("IP:Port Wireless") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        route = BridgeRoute.WIRELESS_ADB; BridgeExecutor.activeRoute = route; PrefsStore.setRoute(context, route)
                        scope.launch {
                            val res = BridgeExecutor.testWirelessAdb(ipPort)
                            onPopup("Hexdump & Wireless ADB", "$res\n\n${BridgeExecutor.getHexdumpPreload(route)}")
                        }
                    }, modifier = Modifier.weight(1f)) { Text("Tes Wireless") }
                    OutlinedButton(onClick = {
                        route = BridgeRoute.ASHELL; BridgeExecutor.activeRoute = route; PrefsStore.setRoute(context, route)
                        BridgeExecutor.launchAShellFallback(context, "id")
                        onPopup("Hexdump Pre-Load", BridgeExecutor.getHexdumpPreload(route))
                    }, modifier = Modifier.weight(1f)) { Text("aShell") }
                }
            }
        }

        item { Text("Izin Manual", color = Color.White, fontWeight = FontWeight.Bold) }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PermButton("Shizuku Persistent") { onAskShizuku() }
                PermButton("VPN (PCAP & Jitter)") { onAskVpn() }
                PermButton("Notifikasi Mengambang (HUD)") { onAskOverlay() }
                if (Build.VERSION.SDK_INT >= 33) {
                    PermButton("Notifikasi Sistem") { onAskPerm(Manifest.permission.POST_NOTIFICATIONS) }
                    PermButton("File & Audio Media") { onAskPerm(Manifest.permission.READ_MEDIA_AUDIO) }
                } else {
                    PermButton("File & Penyimpanan") { onAskPerm(Manifest.permission.READ_EXTERNAL_STORAGE) }
                }
                PermButton("Mikrofon") { onAskPerm(Manifest.permission.RECORD_AUDIO) }
                PermButton("Lokasi") { onAskPerm(Manifest.permission.ACCESS_FINE_LOCATION) }
            }
        }
        item { Spacer(Modifier.height(14.dp)) }
    }
}

@Composable
private fun BridgeCard(title: String, sub: String, active: Boolean, mod: Modifier, onClick: () -> Unit) {
    Column(
        modifier = mod.clip(RoundedCornerShape(18.dp)).background(if (active) AccentPurple.copy(0.22f) else CardDark)
            .border(1.dp, if (active) AccentPurple else Color.Transparent, RoundedCornerShape(18.dp))
            .clickable { onClick() }.padding(14.dp)
    ) {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(sub, color = TextDim, fontSize = 12.sp)
    }
}

@Composable
private fun PermButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(label, color = Color.White) }
}

@Composable
fun MusicAutoScanTab(onBlocked: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tracks by MusicEngine.tracks.collectAsState()
    val nowPlaying by MusicEngine.nowPlaying.collectAsState()
    var gdriveUrl by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("Scan lokal atau tempel link GDrive") }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text("Musik: $nowPlaying", color = AccentCyan, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                BridgeExecutor.checkGuestAccess(10)?.let { onBlocked(it); return@Button }
                MusicEngine.togglePause()
            }, modifier = Modifier.weight(1f)) { Text("Play/Pause") }
            OutlinedButton(onClick = { MusicEngine.seekDelta(-10_000) }) { Text("-10d") }
            OutlinedButton(onClick = { MusicEngine.seekDelta(10_000) }) { Text("+10d") }
            OutlinedButton(onClick = { MusicEngine.stop() }) { Text("Stop") }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = gdriveUrl, onValueChange = { gdriveUrl = it }, label = { Text("Link File / Folder GDrive") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                BridgeExecutor.checkGuestAccess(10)?.let { onBlocked(it); return@Button }
                scope.launch { info = "Ketemu ${MusicEngine.scanLocalAudio(context)} audio lokal." }
            }, modifier = Modifier.weight(1f)) { Text("Scan Lokal") }
            Button(onClick = {
                BridgeExecutor.checkGuestAccess(10)?.let { onBlocked(it); return@Button }
                scope.launch { info = "Ditambah ${MusicEngine.scanGDriveLink(gdriveUrl)} audio GDrive." }
            }, modifier = Modifier.weight(1f)) { Text("Scan GDrive") }
        }
        Text(info, color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(tracks) { t ->
                Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardDark).clickable {
                    BridgeExecutor.checkGuestAccess(10)?.let { onBlocked(it); return@clickable }
                    MusicEngine.play(context, t)
                }.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(t.title, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(t.source, color = AccentPurple, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun WebRemoteTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(RisandiWebServer.isRunning) }
    var pubIp by remember { mutableStateOf("Tap tombol cek") }
    val ep = remember(running, pubIp) { RisandiWebServer.getLocalEndpoints(pubIp) }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Web Remote & Tailscale", color = Color.White, fontWeight = FontWeight.Bold)
        Button(onClick = {
            if (running) { RisandiWebServer.stop(); running = false }
            else { RisandiWebServer.start(context); running = true }
        }, modifier = Modifier.fillMaxWidth()) { Text(if (running) "Matikan Server Web" else "Nyalakan Server Web (:8080)") }
        OutlinedButton(onClick = { scope.launch { pubIp = RisandiWebServer.fetchPublicIp() } }, modifier = Modifier.fillMaxWidth()) { Text("Cek IP Public") }

        Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardDark).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("IPv4 Lokal : ${ep.ipv4}", color = Color.White, fontSize = 13.sp)
            Text("IPv6 Lokal : ${ep.ipv6}", color = Color.White, fontSize = 13.sp)
            Text("Tailscale  : ${ep.tailscaleIp}", color = AccentCyan, fontSize = 13.sp)
            Text("USB ADB    : ${ep.usbAdbUrl}", color = TextDim, fontSize = 12.sp)
            Text("IP Public  : http://${ep.publicIp}:8080", color = AccentPurple, fontSize = 13.sp)
        }
    }
}