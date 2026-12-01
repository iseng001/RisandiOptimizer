package com.risandi.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class GameProfile(
    val id: String,
    val title: String,
    val packages: List<String>,
    val relayHost: String,
    val relayPort: Int,
    val poolPrefix: List<String>
)

data class CapturedPacket(
    val time: String,
    val proto: String,
    val destIp: String,
    val destPort: Int,
    val hostOrUrl: String,
    val rttMs: Double,
    val jitterMs: Double
)

object PcapEngineState {
    val games = listOf(
        GameProfile("pubgm", "PUBG Mobile", listOf("com.tencent.ig", "com.vng.pubgmobile"), "sgp-ping.awmpubg.com", 443, listOf("43.133.", "49.51.", "119.28.")),
        GameProfile("pubgf", "PUBG Flash", listOf("com.tencent.iglite", "com.pubg.imobile"), "broker.igamecj.com", 443, listOf("49.51.", "101.32.")),
        GameProfile("mlbb", "Mobile Legends", listOf("com.mobile.legends"), "mlbb-sea.akamaized.net", 443, listOf("47.241.", "23.48.", "8.219.")),
        GameProfile("ff", "Free Fire", listOf("com.dts.freefireth", "com.dts.freefiremax"), "sacnetwork.ggblueshark.com", 443, listOf("203.116.", "122.11.")),
        GameProfile("codm", "Call of Duty", listOf("com.garena.game.codm", "com.activision.callofduty.shooter"), "codm.activision.com", 443, listOf("43.134.", "203.116.")),
        GameProfile("genshin", "Genshin Impact", listOf("com.miHoYo.GenshinImpact"), "osasiadispatch.yuanshen.com", 443, listOf("47.245.", "8.219."))
    )

    val selectedGame = MutableStateFlow(games.first())
    val isCapturing = MutableStateFlow(false)
    val packets = MutableStateFlow<List<CapturedPacket>>(emptyList())
    val jitterHistory = MutableStateFlow<List<Float>>(listOf(1.2f, 2.0f, 1.5f, 3.1f, 1.8f))
    val currentPingMs = MutableStateFlow(0.0)
    val currentJitterMs = MutableStateFlow(0.0)
    val packetLossPct = MutableStateFlow(0.0)
    val activeEdgeIp = MutableStateFlow("Menunggu trafik...")
}

class RisandiPcapVpnService : VpnService() {
    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunOut: FileOutputStream? = null
    private val tunLock = Any()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val udpSessions = ConcurrentHashMap<String, DatagramSocket>()
    private val tcpSessions = ConcurrentHashMap<String, TcpSession>()
    private var lastRtt = -1.0
    private var totalProbes = 0
    private var lostProbes = 0

    private class TcpSession(
        val socket: Socket,
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        @Volatile var mySeq: Long,
        @Volatile var peerAck: Long
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP_PCAP") {
            stopPcap()
            return START_NOT_STICKY
        }
        startForegroundNotif()
        startPcapTunnel()
        return START_STICKY
    }

    private fun startForegroundNotif() {
        val chId = "risandi_pcap_channel"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(chId, "Risandi Live PCAP", NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, chId)
            .setContentTitle("Risandi Live PCAP + Forwarder")
            .setContentText("Filter: ${PcapEngineState.selectedGame.value.title}")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .build()
        startForeground(77, notif)
    }

    private fun startPcapTunnel() {
        stopPcap(keepService = true)
        val game = PcapEngineState.selectedGame.value
        val builder = Builder()
            .setSession("Risandi-PCAP-${game.id}")
            .addAddress("10.88.0.2", 32)
            .addDnsServer("1.1.1.1")
            .setMtu(1500)

        var addedAny = false
        for (pkg in game.packages) {
            try { builder.addAllowedApplication(pkg); addedAny = true } catch (_: Throwable) {}
        }
        if (addedAny) builder.addRoute("0.0.0.0", 0) else builder.addRoute("10.88.0.0", 24)

        vpnInterface = builder.establish() ?: return
        tunOut = FileOutputStream(vpnInterface!!.fileDescriptor)
        PcapEngineState.isCapturing.value = true

        // 1. Reader TUN + Forwarder UDP & TCP agar game tetap online normal
        scope.launch {
            val input = FileInputStream(vpnInterface!!.fileDescriptor)
            val buf = ByteArray(32767)
            while (isActive && PcapEngineState.isCapturing.value) {
                val len = try { input.read(buf) } catch (_: Throwable) { -1 }
                if (len > 20) handleOutboundPacket(buf.copyOf(len)) else delay(20)
            }
        }

        // 2. Realtime Probe RTT & Jitter tiap 1 detik
        scope.launch {
            while (isActive && PcapEngineState.isCapturing.value) {
                val g = PcapEngineState.selectedGame.value
                val liveIp = PcapEngineState.activeEdgeIp.value
                val targetHost = if (liveIp.contains(".") && !liveIp.startsWith("Menunggu")) liveIp else g.relayHost
                val rtt = measureSocketRtt(targetHost, g.relayPort)
                totalProbes++
                if (rtt < 0) {
                    lostProbes++
                } else {
                    val jit = if (lastRtt >= 0) abs(rtt - lastRtt) else 0.0
                    lastRtt = rtt
                    PcapEngineState.currentPingMs.value = rtt
                    PcapEngineState.currentJitterMs.value = jit
                    PcapEngineState.jitterHistory.value = (PcapEngineState.jitterHistory.value + jit.toFloat()).takeLast(24)

                    val resolved = try { InetAddress.getByName(targetHost).hostAddress ?: targetHost } catch (_: Throwable) { targetHost }
                    if (PcapEngineState.activeEdgeIp.value.startsWith("Menunggu")) PcapEngineState.activeEdgeIp.value = resolved
                    pushPacket(CapturedPacket(nowTime(), "WSS/EDGE", resolved, g.relayPort, g.relayHost, rtt, jit))
                }
                PcapEngineState.packetLossPct.value = (lostProbes * 100.0) / totalProbes.coerceAtLeast(1)
                delay(1000)
            }
        }
    }

    private fun handleOutboundPacket(pkt: ByteArray) {
        val ver = (pkt[0].toInt() shr 4) and 0xF
        if (ver != 4 || pkt.size < 28) return
        val ihl = (pkt[0].toInt() and 0x0F) * 4
        val proto = pkt[9].toInt() and 0xFF
        val srcIp = pkt.copyOfRange(12, 16)
        val dstIp = pkt.copyOfRange(16, 20)
        val srcPort = ((pkt[ihl].toInt() and 0xFF) shl 8) or (pkt[ihl + 1].toInt() and 0xFF)
        val dstPort = ((pkt[ihl + 2].toInt() and 0xFF) shl 8) or (pkt[ihl + 3].toInt() and 0xFF)
        val dstIpStr = ipStr(dstIp)

        if (dstPort != 53) PcapEngineState.activeEdgeIp.value = dstIpStr
        val hostHint = extractAsciiHost(pkt, ihl + 8, pkt.size) ?: PcapEngineState.selectedGame.value.relayHost

        when (proto) {
            17 -> { // UDP Forwarder
                pushPacket(CapturedPacket(nowTime(), "UDP", dstIpStr, dstPort, hostHint, PcapEngineState.currentPingMs.value, PcapEngineState.currentJitterMs.value))
                forwardUdp(srcIp, dstIp, srcPort, dstPort, pkt.copyOfRange(ihl + 8, pkt.size))
            }
            6 -> { // TCP Forwarder
                pushPacket(CapturedPacket(nowTime(), "TCP/WS", dstIpStr, dstPort, hostHint, PcapEngineState.currentPingMs.value, PcapEngineState.currentJitterMs.value))
                forwardTcp(pkt, ihl, srcIp, dstIp, srcPort, dstPort)
            }
        }
    }

    private fun forwardUdp(srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray) {
        val key = "$srcPort->${ipStr(dstIp)}:$dstPort"
        val sock = udpSessions.computeIfAbsent(key) {
            DatagramSocket().also { s ->
                protect(s)
                s.soTimeout = 15000
                scope.launch {
                    val rBuf = ByteArray(4096)
                    val dp = DatagramPacket(rBuf, rBuf.size)
                    try {
                        while (isActive && PcapEngineState.isCapturing.value) {
                            s.receive(dp)
                            val resp = buildUdpIpv4Packet(dstIp, srcIp, dstPort, srcPort, dp.data.copyOf(dp.length))
                            writeTun(resp)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        udpSessions.remove(key)
                        try { s.close() } catch (_: Throwable) {}
                    }
                }
            }
        }
        scope.launch {
            try {
                sock.send(DatagramPacket(payload, payload.size, InetAddress.getByAddress(dstIp), dstPort))
            } catch (_: Throwable) {}
        }
    }

    private fun forwardTcp(pkt: ByteArray, ihl: Int, srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int) {
        if (pkt.size < ihl + 20) return
        val dataOffset = ((pkt[ihl + 12].toInt() ushr 4) and 0xF) * 4
        val flags = pkt[ihl + 13].toInt() and 0xFF
        val seq = ByteBuffer.wrap(pkt, ihl + 4, 4).int.toLong() and 0xFFFFFFFFL
        val key = "$srcPort->${ipStr(dstIp)}:$dstPort"

        val isSyn = (flags and 0x02) != 0
        val isFin = (flags and 0x01) != 0
        val isRst = (flags and 0x04) != 0

        if (isSyn && !tcpSessions.containsKey(key)) {
            scope.launch {
                try {
                    val s = Socket()
                    protect(s)
                    s.connect(InetSocketAddress(InetAddress.getByAddress(dstIp), dstPort), 4000)
                    val sess = TcpSession(s, srcIp, dstIp, srcPort, dstPort, 1000L, seq + 1)
                    tcpSessions[key] = sess
                    writeTun(buildTcpIpv4Packet(dstIp, srcIp, dstPort, srcPort, sess.mySeq, sess.peerAck, 0x12, ByteArray(0)))
                    sess.mySeq += 1

                    val inp = s.getInputStream()
                    val rBuf = ByteArray(1400)
                    while (isActive && PcapEngineState.isCapturing.value) {
                        val n = inp.read(rBuf)
                        if (n <= 0) break
                        val chunk = rBuf.copyOf(n)
                        writeTun(buildTcpIpv4Packet(dstIp, srcIp, dstPort, srcPort, sess.mySeq, sess.peerAck, 0x18, chunk))
                        sess.mySeq += n
                    }
                    writeTun(buildTcpIpv4Packet(dstIp, srcIp, dstPort, srcPort, sess.mySeq, sess.peerAck, 0x11, ByteArray(0)))
                } catch (_: Throwable) {
                } finally {
                    tcpSessions.remove(key)?.let { try { it.socket.close() } catch (_: Throwable) {} }
                }
            }
            return
        }

        val sess = tcpSessions[key] ?: return
        val payloadLen = pkt.size - (ihl + dataOffset)
        if (payloadLen > 0) {
            val payload = pkt.copyOfRange(ihl + dataOffset, pkt.size)
            sess.peerAck = seq + payloadLen
            scope.launch {
                try {
                    sess.socket.getOutputStream().write(payload)
                    writeTun(buildTcpIpv4Packet(dstIp, srcIp, dstPort, srcPort, sess.mySeq, sess.peerAck, 0x10, ByteArray(0)))
                } catch (_: Throwable) {}
            }
        }
        if (isFin || isRst) {
            tcpSessions.remove(key)?.let { try { it.socket.close() } catch (_: Throwable) {} }
        }
    }

    private fun buildUdpIpv4Packet(srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val totalLen = 28 + payload.size
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x45.toByte()); buf.put(0); buf.putShort(totalLen.toShort())
        buf.putShort(0); buf.putShort(0x4000.toShort()); buf.put(64); buf.put(17)
        buf.putShort(0); buf.put(srcIp); buf.put(dstIp)
        buf.putShort(srcPort.toShort()); buf.putShort(dstPort.toShort())
        buf.putShort((8 + payload.size).toShort()); buf.putShort(0)
        buf.put(payload)
        val arr = buf.array()
        val ipSum = checksum(arr, 0, 20)
        arr[10] = (ipSum shr 8).toByte(); arr[11] = (ipSum and 0xFF).toByte()
        return arr
    }

    private fun buildTcpIpv4Packet(srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int, seq: Long, ack: Long, flags: Int, payload: ByteArray): ByteArray {
        val tcpLen = 20 + payload.size
        val totalLen = 20 + tcpLen
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x45.toByte()); buf.put(0); buf.putShort(totalLen.toShort())
        buf.putShort(0); buf.putShort(0x4000.toShort()); buf.put(64); buf.put(6)
        buf.putShort(0); buf.put(srcIp); buf.put(dstIp)
        buf.putShort(srcPort.toShort()); buf.putShort(dstPort.toShort())
        buf.putInt(seq.toInt()); buf.putInt(ack.toInt())
        buf.put(0x50.toByte()); buf.put(flags.toByte()); buf.putShort(65535.toShort())
        buf.putShort(0); buf.putShort(0)
        buf.put(payload)
        val arr = buf.array()
        val ipSum = checksum(arr, 0, 20)
        arr[10] = (ipSum shr 8).toByte(); arr[11] = (ipSum and 0xFF).toByte()
        val tcpSum = tcpChecksum(arr, srcIp, dstIp, tcpLen)
        arr[36] = (tcpSum shr 8).toByte(); arr[37] = (tcpSum and 0xFF).toByte()
        return arr
    }

    private fun checksum(data: ByteArray, offset: Int, len: Int): Int {
        var sum = 0
        var i = offset
        while (i < offset + len - 1) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (len % 2 != 0) sum += (data[offset + len - 1].toInt() and 0xFF) shl 8
        while (sum ushr 16 != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.inv() and 0xFFFF
    }

    private fun tcpChecksum(pkt: ByteArray, srcIp: ByteArray, dstIp: ByteArray, tcpLen: Int): Int {
        val pseudo = ByteBuffer.allocate(12 + tcpLen)
        pseudo.put(srcIp); pseudo.put(dstIp); pseudo.put(0); pseudo.put(6); pseudo.putShort(tcpLen.toShort())
        pseudo.put(pkt, 20, tcpLen)
        return checksum(pseudo.array(), 0, pseudo.capacity())
    }

    private fun writeTun(pkt: ByteArray) {
        synchronized(tunLock) { try { tunOut?.write(pkt) } catch (_: Throwable) {} }
    }

    private fun ipStr(b: ByteArray) = "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}.${b[3].toInt() and 0xFF}"
    private fun nowTime() = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())

    private fun extractAsciiHost(data: ByteArray, start: Int, end: Int): String? {
        if (start >= end) return null
        val text = String(data, start, (end - start).coerceAtMost(256), Charsets.ISO_8859_1)
        return Regex("([a-zA-Z0-9-]+\\.)+(com|net|gg|io|org|sg|id)").find(text)?.value
    }

    private fun measureSocketRtt(host: String, port: Int): Double = try {
        val socket = Socket()
        protect(socket)
        val start = System.nanoTime()
        socket.connect(InetSocketAddress(host, port), 1200)
        val ms = (System.nanoTime() - start) / 1_000_000.0
        socket.close()
        ms
    } catch (_: Throwable) { -1.0 }

    private fun pushPacket(pkt: CapturedPacket) {
        PcapEngineState.packets.value = (listOf(pkt) + PcapEngineState.packets.value).take(40)
    }

    private fun stopPcap(keepService: Boolean = false) {
        PcapEngineState.isCapturing.value = false
        udpSessions.values.forEach { try { it.close() } catch (_: Throwable) {} }; udpSessions.clear()
        tcpSessions.values.forEach { try { it.socket.close() } catch (_: Throwable) {} }; tcpSessions.clear()
        try { tunOut?.close() } catch (_: Throwable) {}
        try { vpnInterface?.close() } catch (_: Throwable) {}
        vpnInterface = null
        if (!keepService) {
            scope.coroutineContext.cancelChildren()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() { stopPcap(); scope.cancel(); super.onDestroy() }
}