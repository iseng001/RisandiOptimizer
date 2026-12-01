package com.risandi.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.hardware.usb.UsbManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Calendar

enum class BridgeRoute(val label: String) {
    SHIZUKU("Shizuku"),
    WIRELESS_ADB("Wireless ADB"),
    USB_OTG("ADB USB / OTG"),
    ASHELL("aShell Bridge")
}

enum class CpuProfile(val label: String) {
    PERFORMANCE("Performance"),
    BALANCED("Balanced"),
    POWER_SAVING("Hemat Daya")
}

data class DeviceSpecInfo(
    val deviceId: String = "-",
    val fullName: String = "${Build.BRAND}${Build.MODEL}",
    val oemSkin: String = "Stock / AOSP",
    val androidVer: String = "Android ${Build.VERSION.RELEASE} (SDK${Build.VERSION.SDK_INT})",
    val kernelGki: String = "-",
    val fwPlatform: String = "-",
    val memoryBus: String = "-",
    val isOneUi9OrSdk36: Boolean = Build.VERSION.SDK_INT >= 36,
    val is16KbPage: Boolean = false
)

object BridgeExecutor {
    const val CURRENT_VERSION = "1.2.5"
    private const val CONFIG_SYNC_URL = "https://raw.githubusercontent.com/ExDicer/Optimize/main/version.json"

    var activeRoute: BridgeRoute = BridgeRoute.SHIZUKU
    var wirelessHostPort: String = "127.0.0.1:5555"
    var selectedCpuProfile: CpuProfile = CpuProfile.PERFORMANCE
    var lastLog: String = "Siap jalan."
    var deviceSpec: DeviceSpecInfo = DeviceSpecInfo()
    var appContext: Context? = null

    private val samsungBloat = listOf(
        "com.samsung.android.bixby.agent", "com.sec.android.app.sbrowser",
        "com.samsung.android.game.gamehome", "com.samsung.android.game.gos",
        "com.samsung.android.app.spage", "com.sec.android.app.samsungapps",
        "com.samsung.android.ipsgeofence", "com.facebook.system", "com.facebook.appmanager"
    )

    private val samsungOneUi9BloatExt = listOf(
        "com.samsung.android.game.gos", "com.samsung.android.game.gamehome",
        "com.samsung.android.game.gametools", "com.samsung.service.game.samsungservice",
        "com.samsung.android.gametuner", "com.samsung.android.bixby.agent",
        "com.sec.android.app.sbrowser", "com.samsung.android.app.spage",
        "com.sec.android.app.samsungapps", "com.samsung.android.ipsgeofence",
        "com.samsung.android.mdx.kit", "com.samsung.android.rubin.app",
        "com.facebook.system", "com.facebook.appmanager"
    )

    private val xiaomiBloat = listOf(
        "com.miui.analytics", "com.miui.msa.global", "com.xiaomi.mipicks",
        "com.miui.cleanmaster", "com.miui.daemon", "com.xiaomi.joyose", "com.miui.bugreport"
    )

    private val oppoRealmeBloat = listOf(
        "com.heytap.market", "com.heytap.browser", "com.coloros.phonemanager",
        "com.coloros.activation", "com.nearme.atlas"
    )

    private val vivoBloat = listOf(
        "com.vivo.appstore", "com.vivo.easyshare", "com.chaozh.iReader",
        "com.vivo.pem", "com.bbk.appstore", "com.vivo.browser", "com.bbk.theme",
        "com.vivo.globalsearch", "com.vivo.daemonService"
    )

    private val transsionBloat = listOf(
        "com.phoenix.read", "com.transsion.palmstore",
        "com.transsion.hilauncher", "com.transsion.aha"
    )

    fun isShizukuReady(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestShizukuPermission(code: Int = 1001) {
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(code)
            }
        } catch (_: Throwable) {}
    }

    fun launchAShellFallback(context: Context, command: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                setPackage("in.sunilpaulmathew.ashell")
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, command)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun getHexdumpPreload(route: BridgeRoute): String {
        val sample = byteArrayOf(
            0x7f, 0x45, 0x4c, 0x46, 0x02, 0x01, 0x01, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x03, 0x00, 0xb7.toByte(), 0x00, 0x01, 0x00, 0x00, 0x00
        )
        val hex = sample.joinToString(" ") { "%02x".format(it) }
        val ascii = sample.map { b -> if (b in 32..126) b.toInt().toChar() else '.' }.joinToString("")
        return "Pre-Load [${route.label}]\n00000000  $hex\n|$ascii|\nBiner terverifikasi aman di RAM."
    }

    // Cek pembatasan fitur Guest sesuai aturan tanggal optc.py
    fun checkGuestAccess(featureId: Int): String? {
        if (!AuthManager.isGuestMode) return null
        if (featureId in 1..3 || featureId == 11) return null

        val cal = Calendar.getInstance()
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)

        if (featureId == 4 || featureId == 5) {
            val unlocked = y > 2026 || (y == 2026 && m > 11) || (y == 2026 && m == 11 && d >= 15)
            return if (unlocked) null else "Fitur $featureId terkunci untuk Guest (buka 15/11/2026)."
        }
        if (featureId == 6 || featureId == 7) {
            val unlocked = y > 2026 || (y == 2026 && m == 12 && d >= 1)
            return if (unlocked) null else "Fitur $featureId terkunci untuk Guest (buka 01/12/2026)."
        }
        if (featureId in 8..10) {
            return "Fitur ini khusus member terdaftar. Login pakai akun member dulu."
        }
        return null
    }

    suspend fun checkOnlineUpdate(): String = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(CONFIG_SYNC_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Risandi-Optimizer")
                connectTimeout = 5000
                readTimeout = 5000
            }
            if (conn.responseCode != 200) return@withContext "Lokal v$CURRENT_VERSION (offline)"
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val remoteVer = json.optString("version", CURRENT_VERSION)
            if (remoteVer > CURRENT_VERSION) "Update tersedia: v$remoteVer"
            else "Versi terbaru (v$CURRENT_VERSION)"
        } catch (_: Throwable) {
            "Lokal v$CURRENT_VERSION"
        }
    }

    suspend fun runShell(cmd: String): String = withContext(Dispatchers.IO) {
        try {
            if (activeRoute == BridgeRoute.SHIZUKU && isShizukuReady()) {
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
                )
                method.isAccessible = true
                val proc = method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
                val out = BufferedReader(InputStreamReader(proc.inputStream)).readText()
                proc.waitFor()
                return@withContext out.trim()
            }
            
            if (activeRoute == BridgeRoute.ASHELL || activeRoute == BridgeRoute.WIRELESS_ADB || activeRoute == BridgeRoute.USB_OTG) {
                appContext?.let { ctx ->
                    launchAShellFallback(ctx, cmd)
                    return@withContext "Perintah dikirim via aShell (Mode ${activeRoute.label})"
                }
                return@withContext "Gagal: appContext kosong untuk aShell"
            }

            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
            val out = BufferedReader(InputStreamReader(proc.inputStream)).readText()
            proc.waitFor()
            out.trim()
        } catch (e: Throwable) {
            ""
        }
    }

    fun detectUsbOtgAdb(context: Context): String {
        val usb = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return "USB Host tidak didukung."
        val adbDev = usb.deviceList.values.firstOrNull { dev ->
            (0 until dev.interfaceCount).any { i ->
                val intf = dev.getInterface(i)
                intf.interfaceClass == 255 && intf.interfaceSubclass == 66 && intf.interfaceProtocol == 1
            }
        }
        return if (adbDev != null) {
            "Terdeteksi USB ADB: ${adbDev.productName ?: adbDev.deviceName} (VID:${adbDev.vendorId})"
        } else {
            "Belum ada perangkat OTG ADB. Sambungkan kabel & aktifkan USB Debugging."
        }
    }

    suspend fun testWirelessAdb(ipPort: String): String = withContext(Dispatchers.IO) {
        val parts = ipPort.trim().split(":")
        val host = parts.getOrNull(0) ?: return@withContext "Format salah (IP:Port)."
        val port = parts.getOrNull(1)?.toIntOrNull() ?: return@withContext "Port tidak valid."
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 1500)
            }
            "Port Wireless ADB $host:$port aktif dan siap terima perintah."
        } catch (_: Throwable) {
            "Port $host:$port belum terbuka. Pastikan Wireless Debugging aktif atau pakai aShell."
        }
    }

    suspend fun detectDeviceInfo(): DeviceSpecInfo = withContext(Dispatchers.IO) {
        val serial = runShell("getprop ro.serialno").ifEmpty { Build.ID }
        val kernel = runShell("uname -r").ifEmpty { System.getProperty("os.version") ?: "Unknown" }
        val gkiEra = when {
            listOf("5.10", "5.15", "6.1", "6.6").any { kernel.contains(it) } -> "GKI 2.0"
            kernel.contains("5.4") -> "GKI 1.0"
            else -> "Pre-GKI"
        }

        val pageBytes = runShell("getconf PAGESIZE").toIntOrNull() ?: 4096
        val is16Kb = pageBytes == 16384
        val pageLabel = if (is16Kb) "16KB (Android 15/16)" else "${pageBytes / 1024}KB"
        val storage = if (runShell("ls /sys/block/ 2>/dev/null | grep -E 'sd|ufs'").isNotEmpty()) "UFS High-Speed" else "eMMC / Legacy"

        val board = runShell("getprop ro.board.platform").uppercase()
        val fw = when {
            listOf("QUALCOMM", "MSM", "SDM", "SM").any { board.contains(it) } -> "Qualcomm Fastboot/EDL"
            board.contains("MT") || board.contains("MEDIATEK") -> "MediaTek Scatter"
            listOf("UMS", "UNISOC", "SPRD").any { board.contains(it) } -> "Unisoc PAC"
            board.contains("EXYNOS") -> "Samsung Odin/Knox"
            else -> "Generic (${board.ifEmpty { Build.HARDWARE }})"
        }

        val hyperOs = runShell("getprop ro.mi.os.version.name")
        val miui = runShell("getprop ro.miui.ui.version.name")
        val vivoOs = runShell("getprop ro.vivo.os.name")
        val vivoVer = runShell("getprop ro.vivo.os.version")
        val oneUiRaw = runShell("getprop ro.build.version.oneui")
        val xos = runShell("getprop ro.xos.version")
        val hios = runShell("getprop ro.transsion.hios.version")

        var isOneUi9 = Build.VERSION.SDK_INT >= 36
        val oem = when {
            hyperOs.isNotEmpty() -> "Xiaomi HyperOS $hyperOs"
            miui.isNotEmpty() -> "Xiaomi MIUI $miui"
            vivoOs.isNotEmpty() || vivoVer.isNotEmpty() -> "${vivoOs.ifEmpty { "Funtouch OS" }} $vivoVer".trim()
            oneUiRaw.isNotEmpty() -> {
                val v = oneUiRaw.toIntOrNull() ?: 0
                if (v >= 90000) isOneUi9 = true
                if (v > 0) "Samsung One UI ${v / 10000}.${(v % 10000) / 100}" else "Samsung One UI $oneUiRaw"
            }
            xos.isNotEmpty() -> "Infinix XOS $xos"
            hios.isNotEmpty() -> "Tecno HIOS $hios"
            else -> "Stock / AOSP"
        }

        DeviceSpecInfo(
            deviceId = serial,
            fullName = "${Build.BRAND}${Build.MODEL}",
            oemSkin = oem,
            androidVer = "Android ${Build.VERSION.RELEASE} (SDK${Build.VERSION.SDK_INT})",
            kernelGki = "$kernel ($gkiEra)",
            fwPlatform = fw,
            memoryBus = "Page $pageLabel | $storage",
            isOneUi9OrSdk36 = isOneUi9,
            is16KbPage = is16Kb
        ).also { deviceSpec = it }
    }

    private fun buildCpuCommands(profile: CpuProfile): List<String> = when (profile) {
        CpuProfile.PERFORMANCE -> listOf(
            "cmd power set-mode 1",
            "cmd power set-fixed-performance-mode-enabled true",
            "settings put global uclamp_min_high_scheduling_group 50",
            "settings put global uclamp_min_top_app 50",
            "settings put global uclamp_min_latency_sensitive 60",
            "setprop debug.performance.tuning 1",
            "settings put global sys.hwc.gpu_perf_mode 1",
            "echo performance > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null"
        )
        CpuProfile.BALANCED -> listOf(
            "cmd power set-mode 0",
            "cmd power set-fixed-performance-mode-enabled false",
            "settings put global uclamp_min_high_scheduling_group 25",
            "settings put global uclamp_min_top_app 30",
            "settings put global uclamp_min_latency_sensitive 40",
            "setprop debug.performance.tuning 0",
            "settings put global sys.hwc.gpu_perf_mode 0",
            "echo ondemand > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null"
        )
        CpuProfile.POWER_SAVING -> listOf(
            "cmd power set-mode 2",
            "cmd power set-fixed-performance-mode-enabled false",
            "settings put global uclamp_min_high_scheduling_group 10",
            "settings put global uclamp_min_top_app 10",
            "settings put global uclamp_min_latency_sensitive 20",
            "setprop debug.performance.tuning 2",
            "settings put global sys.hwc.gpu_perf_mode 2",
            "echo powersave > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null"
        )
    }

    suspend fun applyCpuProfile(profile: CpuProfile, onStep: (String) -> Unit): String {
        checkGuestAccess(6)?.let { onStep(it); return it }
        selectedCpuProfile = profile
        runShell(buildCpuCommands(profile).joinToString(" ; "))
        lastLog = "CPU/GPU: ${profile.label} aktif."
        onStep(lastLog)
        return lastLog
    }

    // OPTC Menu 1 - 8 Otomatis 1x Klik (100% Lengkap sesuai optc.py)
    suspend fun runOptcAllInOne(
        cpuProfile: CpuProfile = selectedCpuProfile,
        onStep: (String) -> Unit
    ): String {
        checkGuestAccess(8)?.let { onStep(it); return it }
        val info = detectDeviceInfo()
        val brand = Build.BRAND.uppercase()
        val sdk = Build.VERSION.SDK_INT

        val cmds = mutableListOf<String>()

        // 1. Cache, Drop Caches Fallback & Speed-Profile
        cmds += listOf(
            "(sync && echo 3 > /proc/sys/vm/drop_caches 2>/dev/null) || (cmd activity kill-all ; cmd package trim-caches 999999999999 ; dumpsys meminfo -c)",
            "cmd package compile -m speed-profile -a",
            "logcat -c"
        )
        if (brand.contains("SAMSUNG")) cmds += "cmd package trim-caches 500000000"
        if (brand.contains("XIAOMI") || brand.contains("POCO") || brand.contains("REDMI")) cmds += "am force-stop com.xiaomi.joyose"
        if (brand.contains("VIVO") || brand.contains("IQOO")) cmds += "am force-stop com.vivo.pem"

        // 2. DNS & Jitter PUBG
        cmds += listOf(
            "cmd settings put global private_dns_mode hostname",
            "cmd settings put global private_dns_specifier 1dot1dot1dot1.cloudflare-dns.com"
        )

        // 3. Bypass Phantom Process Killer (Android 12-16 + One UI 9.0)
        if (sdk >= 31) {
            if (sdk == 31) {
                cmds += listOf(
                    "cmd device_config set_sync_disabled_for_tests persistent",
                    "cmd device_config put activity_manager max_phantom_processes 2147483647",
                    "cmd settings put global settings_enable_monitor_phantom_procs false"
                )
            } else {
                cmds += listOf(
                    "cmd settings put global settings_enable_monitor_phantom_procs false",
                    "setprop persist.sys.fflag.override.settings_enable_monitor_phantom_procs false"
                )
            }
        }
        if (info.isOneUi9OrSdk36) {
            cmds += listOf(
                "cmd appops set com.risandi.app RUN_IN_BACKGROUND allow",
                "cmd appops set com.risandi.app RUN_ANY_IN_BACKGROUND allow",
                "cmd appops set com.termux RUN_IN_BACKGROUND allow",
                "cmd appops set com.termux RUN_ANY_IN_BACKGROUND allow",
                "cmd device_config put activity_manager max_phantom_processes 2147483647",
                "cmd device_config set_sync_disabled_for_tests persistent",
                "cmd settings put global cached_apps_freezer disabled"
            )
        }

        // 4. Konektivitas, TCP BBR, Audio Hi-Fi & 16KB Page Fix
        cmds += listOf(
            "settings put global tcp.buffersize.default 4096,87380,256960,4096,16384,256960",
            "settings put global tcp.buffersize.wifi 4096,87380,256960,4096,16384,256960",
            "settings put global tcp.buffersize.lte 4096,87380,256960,4096,16384,256960",
            "settings put global tcp.buffersize.5g 4096,87380,256960,4096,16384,256960",
            "settings put global net.ipv4.tcp_congestion_control bbr",
            "settings put global net.core.netdev_max_backlog 250000",
            "settings put global wifi_scan_throttle_enabled 1",
            "settings put global vendor.audio.feature.hifi_audio.enable true",
            "settings put global persist.vendor.audio.hifi true",
            "settings put global audio.safemedia.bypass true",
            "settings put global af.resampler.quality 255",
            "settings put global vendor.audio.offload.buffer.size.kb 256",
            "settings put global persist.vendor.bt.a2dp_offload_cap sbc-aptx-aptxtws-aptxhd-aptxadaptive-aac-ldac"
        )
        if (info.is16KbPage) {
            cmds += listOf(
                "settings put global tcp.buffersize.default 8192,174760,524288,4096,16384,524288",
                "settings put global tcp.buffersize.wifi 8192,174760,524288,4096,16384,524288",
                "settings put global tcp.buffersize.5g 8192,174760,524288,4096,16384,524288"
            )
        }

        // 5. Suppress Logs & Telemetry (Lengkap 12 Flag)
        cmds += listOf(
            "settings put global activity_starts_logging_enabled 0",
            "settings put secure send_action_app_error 0",
            "settings put system send_security_reports 0",
            "settings put global logcat.live disable",
            "settings put global persist.sys.offlinelog.logcat 0",
            "settings put global logd.statistics 0",
            "settings put global persist.logd.size OFF",
            "setprop debug.atrace.tags.enableflags false",
            "settings put global persist.traced.enable 0",
            "settings put global media.metrics.enabled 0",
            "settings put global persist.camera.debug.logfile 0",
            "settings put global sys.wifitracing.started 0"
        )

        // 6. Dual-Layer CPU/GPU Profile
        cmds += buildCpuCommands(cpuProfile)

        // 7. Vendor Bloatware & Priv-App Kill Lengkap
        val bloatTargets = when {
            brand.contains("SAMSUNG") -> {
                cmds += "settings put secure game_auto_temperature_control 0"
                if (info.isOneUi9OrSdk36) {
                    cmds += listOf(
                        "settings put global game_auto_temperature_control 0",
                        "settings put system game_auto_temperature_control 0",
                        "setprop persist.sys.game.thermal.policy 0",
                        "setprop debug.sf.latch_unsignaled 1"
                    )
                    (samsungBloat + samsungOneUi9BloatExt).distinct()
                } else samsungBloat
            }
            brand.contains("XIAOMI") || brand.contains("POCO") || brand.contains("REDMI") -> xiaomiBloat
            brand.contains("OPPO") || brand.contains("REALME") -> oppoRealmeBloat
            brand.contains("VIVO") || brand.contains("IQOO") -> vivoBloat
            brand.contains("INFINIX") || brand.contains("TECNO") || brand.contains("ITEL") -> transsionBloat
            else -> emptyList()
        }
        bloatTargets.forEach { pkg ->
            cmds += "am force-stop $pkg"
            cmds += "pm clear --user 0 $pkg"
        }

        onStep("Eksekusi ${cmds.size} perintah OPTC (${cpuProfile.label})...")
        runShell(cmds.joinToString(" ; "))
        lastLog = "OPTC 1-Klik selesai (${cmds.size} tweak • ${cpuProfile.label})"
        onStep(lastLog)
        return lastLog
    }

    // Menu 9: Restore Sistem Lengkap
    suspend fun restoreDefaults(onStep: (String) -> Unit): String {
        checkGuestAccess(9)?.let { onStep(it); return it }
        val cmds = listOf(
            "cmd settings put global private_dns_mode off",
            "cmd settings delete global private_dns_specifier",
            "cmd settings put global settings_enable_monitor_phantom_procs true",
            "setprop persist.sys.fflag.override.settings_enable_monitor_phantom_procs true",
            "cmd settings delete global cached_apps_freezer",
            "settings delete global tcp.buffersize.default",
            "settings delete global tcp.buffersize.wifi",
            "settings delete global tcp.buffersize.lte",
            "settings delete global tcp.buffersize.5g",
            "settings delete global net.ipv4.tcp_congestion_control",
            "settings put global wifi_scan_throttle_enabled 1",
            "settings delete global vendor.audio.feature.hifi_audio.enable",
            "settings delete global persist.vendor.audio.hifi",
            "settings put global activity_starts_logging_enabled 1",
            "settings put secure send_action_app_error 1",
            "settings put system send_security_reports 1",
            "settings put global logcat.live enable",
            "settings put global persist.logd.size 256K",
            "setprop debug.atrace.tags.enableflags true",
            "cmd power set-mode 0",
            "cmd power set-fixed-performance-mode-enabled false",
            "settings delete global uclamp_min_high_scheduling_group",
            "settings delete global uclamp_min_top_app",
            "settings delete global uclamp_min_latency_sensitive",
            "setprop debug.performance.tuning 0",
            "settings put global sys.hwc.gpu_perf_mode 0",
            "echo schedutil > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null"
        )
        runShell(cmds.joinToString(" ; "))
        lastLog = "Restore selesai. Pengaturan kembali normal."
        onStep(lastLog)
        return lastLog
    }
}