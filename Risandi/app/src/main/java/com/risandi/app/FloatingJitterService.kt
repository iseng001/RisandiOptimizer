package com.risandi.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

class FloatingJitterService : Service() {
    private var wm: WindowManager? = null
    private var overlayView: View? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP_HUD") {
            stopSelf()
            return START_NOT_STICKY
        }
        startNotif()
        showHud()
        return START_STICKY
    }

    private fun startNotif() {
        val chId = "risandi_hud_ch"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(chId, "Risandi Floating HUD", NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, chId)
            .setContentTitle("Risandi HUD Aktif")
            .setContentText("Pantau Ping & Jitter melayang")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(78, notif)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showHud() {
        if (overlayView != null) return
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 180
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 14, 24, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC14111F"))
                cornerRadius = 28f
                setStroke(2, Color.parseColor("#7C4DFF"))
            }
        }

        val tvMain = TextView(this).apply {
            text = "0.0 ms | J: 0.00"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 12f
        }
        val tvSub = TextView(this).apply {
            text = "Edge: - (Tap 2x tutup)"
            setTextColor(Color.parseColor("#E0DCF0"))
            textSize = 10f
        }
        box.addView(tvMain)
        box.addView(tvSub)

        var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f; var lastTap = 0L
        box.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    val now = System.currentTimeMillis()
                    if (now - lastTap < 300) stopSelf()
                    lastTap = now
                    initX = params.x; initY = params.y
                    touchX = ev.rawX; touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (ev.rawX - touchX).toInt()
                    params.y = initY + (ev.rawY - touchY).toInt()
                    wm?.updateViewLayout(box, params)
                    true
                }
                else -> false
            }
        }

        overlayView = box
        wm?.addView(box, params)

        scope.launch {
            combine(
                PcapEngineState.currentPingMs,
                PcapEngineState.currentJitterMs,
                PcapEngineState.packetLossPct,
                PcapEngineState.activeEdgeIp
            ) { ping, jit, loss, ip ->
                Pair("%.1f ms | J: %.2f | L: %.0f%%".format(ping, jit, loss), "Edge: $ip")
            }.collect { (top, sub) ->
                tvMain.text = top
                tvSub.text = sub
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        overlayView?.let { try { wm?.removeView(it) } catch (_: Throwable) {} }
        overlayView = null
        super.onDestroy()
    }
}