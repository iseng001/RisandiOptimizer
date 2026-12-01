package com.risandi.app

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.*

data class NetworkEndpoints(
    val ipv4: String,
    val ipv6: String,
    val tailscaleIp: String,
    val usbAdbUrl: String,
    val publicIp: String
)

object RisandiWebServer {
    private var serverSocket: ServerSocket? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    var isRunning = false
    const val PORT = 8080

    fun getLocalEndpoints(publicIpCache: String = "Tap Cek IP"): NetworkEndpoints {
        var v4 = "127.0.0.1"
        var v6 = "::1"
        var ts = "Tailscale belum aktif"
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    val host = a.hostAddress?.substringBefore("%") ?: continue
                    if (a is Inet4Address) {
                        if (host.startsWith("100.") || ni.name.contains("tailscale", true)) {
                            ts = "http://$host:$PORT"
                        } else {
                            v4 = "http://$host:$PORT"
                        }
                    } else if (a is Inet6Address && !a.isLinkLocalAddress) {
                        v6 = "http://[$host]:$PORT"
                    }
                }
            }
        } catch (_: Throwable) {}
        return NetworkEndpoints(v4, v6, ts, "http://127.0.0.1:$PORT (via adb forward)", publicIpCache)
    }

    suspend fun fetchPublicIp(): String = withContext(Dispatchers.IO) {
        try {
            URL("https://api64.ipify.org").readText().trim()
        } catch (_: Throwable) {
            "Offline"
        }
    }

    fun start(context: Context) {
        if (isRunning) return
        isRunning = true
        scope.launch {
            try {
                // Bind dual-stack IPv4 & IPv6
                serverSocket = ServerSocket(PORT, 50, InetAddress.getByName("::"))
                while (isRunning) {
                    val client = serverSocket?.accept() ?: break
                    launch { handleClient(context, client) }
                }
            } catch (_: Throwable) {
                isRunning = false
            }
        }
    }

    fun stop() {
        isRunning = false
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
    }

    private suspend fun handleClient(context: Context, socket: Socket) {
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val out = PrintWriter(socket.getOutputStream(), false)
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val fullPath = parts.getOrNull(1) ?: "/"
            val path = fullPath.substringBefore("?")
            val query = fullPath.substringAfter("?", "")

            var contentLen = 0
            var token: String? = null
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", true)) contentLen = h.substringAfter(":").trim().toIntOrNull() ?: 0
                if (h.startsWith("X-Token:", true)) token = h.substringAfter(":").trim()
            }

            val body = if (contentLen > 0) {
                val chars = CharArray(contentLen)
                reader.read(chars, 0, contentLen)
                String(chars)
            } else ""

            when {
                path == "/" -> sendResp(out, "text/html; charset=utf-8", buildMirroredWebHtml())
                path == "/api/login" && method == "POST" -> {
                    val obj = JSONObject(body.ifEmpty { "{}" })
                    val t = AuthManager.createWebSession(context, obj.optString("user"), obj.optString("pass"))
                    if (t != null) sendResp(out, "application/json", """{"ok":true,"token":"$t","user":"${AuthManager.getWebUser(t)}"}""")
                    else sendResp(out, "application/json", """{"ok":false,"error":"Login salah"}""")
                }
                path == "/api/status" -> {
                    val user = AuthManager.getWebUser(token) ?: return sendResp(out, "application/json", """{"auth":false}""")
                    val json = JSONObject().apply {
                        put("auth", true)
                        put("user", user)
                        put("route", BridgeExecutor.activeRoute.label)
                        put("log", BridgeExecutor.lastLog)
                        put("game", PcapEngineState.selectedGame.value.title)
                        put("gameId", PcapEngineState.selectedGame.value.id)
                        put("edgeIp", PcapEngineState.activeEdgeIp.value)
                        put("ping", PcapEngineState.currentPingMs.value)
                        put("jitter", PcapEngineState.currentJitterMs.value)
                        put("loss", PcapEngineState.packetLossPct.value)
                        put("music", MusicEngine.nowPlaying.value)
                        put("device", JSONObject().apply {
                            put("full", BridgeExecutor.deviceSpec.fullName)
                            put("os", BridgeExecutor.deviceSpec.oemSkin)
                            put("cpu", BridgeExecutor.selectedCpuProfile.name)
                        })
                        put("games", JSONArray().apply {
                            PcapEngineState.games.forEach { g ->
                                put(JSONObject().apply {
                                    put("id", g.id); put("title", g.title)
                                })
                            }
                        })
                        put("packets", JSONArray().apply {
                            PcapEngineState.packets.value.take(10).forEach { p ->
                                put(JSONObject().apply {
                                    put("t", p.time); put("p", p.proto)
                                    put("ip", "${p.destIp}:${p.destPort}"); put("h", p.hostOrUrl)
                                })
                            }
                        })
                    }
                    sendResp(out, "application/json", json.toString())
                }
                path == "/api/action" && method == "POST" -> {
                    AuthManager.getWebUser(token) ?: return sendResp(out, "application/json", """{"auth":false}""")
                    val bodyJson = JSONObject(body.ifEmpty { "{}" })
                    val act = bodyJson.optString("action")
                    val msg = when (act) {
                        "optc" -> BridgeExecutor.runOptcAllInOne {}
                        "restore" -> BridgeExecutor.restoreDefaults {}
                        "music_pause" -> { MusicEngine.togglePause(); "Musik play/pause" }
                        "music_stop" -> { MusicEngine.stop(); "Musik stop" }
                        "cpu" -> {
                            val profStr = bodyJson.optString("profile", "PERFORMANCE")
                            val prof = CpuProfile.entries.find { it.name == profStr } ?: CpuProfile.PERFORMANCE
                            BridgeExecutor.applyCpuProfile(prof) {}
                        }
                        "game" -> {
                            val gid = bodyJson.optString("id", "pubgm")
                            val game = PcapEngineState.games.find { it.id == gid }
                            if (game != null) PcapEngineState.selectedGame.value = game
                            "Game diubah ke ${game?.title}"
                        }
                        else -> "Aksi $act diterima"
                    }
                    sendResp(out, "application/json", """{"ok":true,"msg":"$msg"}""")
                }
                else -> sendResp(out, "text/plain", "Risandi Server Active ($query)")
            }
            out.flush()
        } catch (_: Throwable) {
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    private fun sendResp(out: PrintWriter, mime: String, payload: String) {
        out.print("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: ${payload.toByteArray().size}\r\nConnection: close\r\n\r\n")
        out.print(payload)
    }

    // Frontend Web Identik dengan Desain APK (Login APK/Guest -> Header, Drawer, Body, Footer)
    private fun buildMirroredWebHtml(): String = """
<!DOCTYPE html><html lang="id"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Risandi Remote</title>
<style>
:root{--bg:#0D0B14;--card:#181524;--accent:#7C4DFF;--txt:#F4F2FA;--dim:#9B94B0}
*{box-sizing:border-box;font-family:system-ui,-apple-system,sans-serif}
body{margin:0;background:var(--bg);color:var(--txt);padding-bottom:76px;background-size:cover;background-position:center}
.header{display:flex;align-items:center;justify-content:space-between;padding:14px 16px;background:rgba(24,21,36,.92);backdrop-filter:blur(8px);position:sticky;top:0;z-index:10}
.drawer{position:fixed;top:0;left:-270px;width:260px;height:100%;background:#fff;color:#111;transition:.25s;z-index:20;padding:18px}
.drawer.open{left:0}.d-item{padding:11px 14px;border-radius:10px;margin:4px 0;cursor:pointer;font-weight:500}.d-item.active{background:#EDE7F6;color:#6200EE}
.card{background:rgba(24,21,36,.9);border-radius:18px;padding:16px;margin:12px 14px;border:1px solid rgba(124,77,255,.2)}
.tabs{display:flex;gap:10px;overflow-x:auto;padding:10px 14px}.pill{min-width:92px;background:var(--card);padding:12px;border-radius:16px;text-align:center;cursor:pointer;border:1px solid #2A243F}
.pill.on{background:var(--accent);color:#fff}
.ring{width:130px;height:130px;border-radius:50%;border:10px solid #2A243F;border-top-color:var(--accent);display:flex;flex-direction:column;align-items:center;justify-content:center;margin:10px auto}
.btn{background:var(--accent);color:#fff;border:0;padding:11px 16px;border-radius:12px;font-weight:600;cursor:pointer;width:100%;margin-top:8px}
.btn.alt{background:#28223C}
input{width:100%;padding:11px;border-radius:10px;border:1px solid #352E52;background:#120F1D;color:#fff;margin:6px 0}
.footer{position:fixed;bottom:0;left:0;right:0;background:#14111F;display:flex;justify-content:space-around;padding:12px 6px;border-top:1px solid #26203B}
.f-btn{color:var(--dim);font-size:12px;cursor:pointer}.f-btn.on{color:var(--accent);font-weight:700}
table{width:100%;font-size:12px;border-collapse:collapse}td,th{padding:6px;border-bottom:1px solid #28223C;text-align:left}
</style></head><body>
<div id="loginBox" class="card" style="max-width:360px;margin:70px auto">
  <h2 style="margin:0 0 8px">Risandi Web</h2>
  <small style="color:var(--dim)">Masuk akun APK atau ketik <b>public</b> untuk Guest</small>
  <input id="u" placeholder="Username / public"><input id="p" type="password" placeholder="Password (kosong jika Guest)">
  <button class="btn" onclick="doLogin()">Masuk</button>
  <button class="btn alt" onclick="guestLogin()">Masuk Guest</button>
  <div id="lerr" style="color:#ff6b6b;margin-top:8px;font-size:13px"></div>
</div>
<div id="appBox" style="display:none">
  <div class="header">
    <span style="cursor:pointer;font-size:20px" onclick="toggleDrawer()">☰</span>
    <b>Risandi Live</b>
    <span id="badgeUser" style="font-size:12px;color:var(--accent)"></span>
  </div>
  <div id="drawer" class="drawer">
    <div style="width:48px;height:48px;border-radius:50%;background:#7C4DFF;color:#fff;display:flex;align-items:center;justify-content:center;font-weight:700;font-size:20px">R</div>
    <h3 id="dUser" style="margin:10px 0 2px">User</h3><small style="color:#666">Risandi Remote Panel</small><hr>
    <div class="d-item active" onclick="toggleDrawer()">Dashboard</div>
    <div class="d-item" onclick="act('optc');toggleDrawer()">Boost 1-Klik</div>
    <div class="d-item" onclick="act('restore');toggleDrawer()">Rem Sistem</div>
    <div class="d-item" onclick="setBg()">Kustom Background</div>
    <div class="d-item" onclick="logout()">Keluar</div>
  </div>
  <div class="tabs">
    <div class="pill on" onclick="act('optc')">⚡<br><small>Boost 1x</small></div>
    <div class="pill" onclick="act('restore')">🛑<br><small>Rem</small></div>
    <div class="pill" onclick="act('music_pause')">🎵<br><small>Musik</small></div>
    <div class="pill" onclick="poll()">📡<br><small>Refresh</small></div>
  </div>
  <div class="card">
    <div style="display:flex;justify-content:space-between"><b id="gName">Live Monitor</b><small id="routeTag" style="color:var(--accent)"></small></div>
    <div class="ring"><b id="pingVal" style="font-size:24px">0 ms</b><small id="jitVal" style="color:var(--dim)">Jitter 0 ms</small></div>
    <div style="font-size:13px;color:var(--dim)">Edge: <span id="edgeVal">-</span> | Loss: <span id="lossVal">0%</span></div>
    <div id="logVal" style="margin-top:8px;font-size:12px;color:#9EF0B8"></div>
  </div>
  <div class="card">
    <b>Kontrol Sistem</b>
    <div style="margin-top:8px">
      <select id="gameSel" onchange="changeGame()" style="width:100%;padding:10px;background:#120F1D;color:#fff;border:1px solid #352E52;border-radius:8px;margin-bottom:8px">
      </select>
      <select id="cpuSel" onchange="changeCpu()" style="width:100%;padding:10px;background:#120F1D;color:#fff;border:1px solid #352E52;border-radius:8px">
        <option value="PERFORMANCE">Profile: Performance</option>
        <option value="BALANCED">Profile: Balanced</option>
        <option value="POWER_SAVING">Profile: Hemat Daya</option>
      </select>
    </div>
  </div>
  <div class="card">
    <b>Info Perangkat</b>
    <div style="font-size:12px;color:var(--dim);margin-top:8px">
      Perangkat: <span id="devFull" style="color:#fff"></span><br>
      OS: <span id="devOs" style="color:#fff"></span><br>
    </div>
  </div>
  <div class="card">
    <b>Live PCAP Stream</b>
    <table><thead><tr><th>Jam</th><th>Proto</th><th>Server</th></tr></thead><tbody id="pktBody"></tbody></table>
  </div>
  <div class="footer">
    <div class="f-btn on">Home</div><div class="f-btn" onclick="act('optc')">OPTC</div><div class="f-btn" onclick="act('music_pause')">Musik</div><div class="f-btn" onclick="poll()">Live</div>
  </div>
</div>
<script>
let tok=localStorage.getItem('rtok')||'';
if(tok){showApp();poll();}
function toggleDrawer(){document.getElementById('drawer').classList.toggle('open')}
function guestLogin(){document.getElementById('u').value='public';document.getElementById('p').value='';doLogin();}
async function doLogin(){
  const r=await fetch('/api/login',{method:'POST',body:JSON.stringify({user:u.value,pass:p.value})}).then(x=>x.json());
  if(r.ok){tok=r.token;localStorage.setItem('rtok',tok);showApp();poll();}else lerr.innerText=r.error;
}
function showApp(){loginBox.style.display='none';appBox.style.display='block';setInterval(poll,1500);}
function logout(){localStorage.removeItem('rtok');location.reload();}
function setBg(){const url=prompt('Masukkan URL gambar background:');if(url)document.body.style.backgroundImage='url('+url+')';}
async function act(a, extra={}){
  const r=await fetch('/api/action',{method:'POST',headers:{'X-Token':tok},body:JSON.stringify({action:a, ...extra})}).then(x=>x.json());
  if(r.msg)logVal.innerText=r.msg;
}
function changeGame() { act('game', {id: gameSel.value}); }
function changeCpu() { act('cpu', {profile: cpuSel.value}); }
let _gameInit=false;
async function poll(){
  if(!tok)return;
  const d=await fetch('/api/status',{headers:{'X-Token':tok}}).then(x=>x.json());
  if(!d.auth)return logout();
  badgeUser.innerText=d.user;dUser.innerText=d.user;routeTag.innerText=d.route;
  gName.innerText=d.game;edgeVal.innerText=d.edgeIp;
  pingVal.innerText=d.ping.toFixed(1)+' ms';jitVal.innerText='Jitter '+d.jitter.toFixed(2)+' ms';
  lossVal.innerText=d.loss.toFixed(1)+'%';logVal.innerText=d.log;
  if(d.device) { devFull.innerText=d.device.full; devOs.innerText=d.device.os; if(cpuSel.value !== d.device.cpu && document.activeElement !== cpuSel) cpuSel.value = d.device.cpu; }
  if(!_gameInit && d.games) {
    gameSel.innerHTML = d.games.map(g => `<option value="${"$"}{g.id}">${"$"}{g.title}</option>`).join('');
    _gameInit=true;
  }
  if(_gameInit && document.activeElement !== gameSel) gameSel.value = d.gameId;
  pktBody.innerHTML=d.packets.map(x=>'<tr><td>'+x.t+'</td><td>'+x.p+'</td><td>'+x.ip+'<br><small>'+x.h+'</small></td></tr>').join('');
}
</script></body></html>
""".trimIndent()
}