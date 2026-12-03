package id.poulx.tools

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.roundToInt

object Overlay {
    @Volatile var appVisible = true
    private var asked = false
    fun apply(c: Context, json: String) {
        val o = JSONObject(json)
        c.getSharedPreferences("px", 0).edit().putString("cfg", json).apply()
        val i = Intent(c, OverlayService::class.java)
        if (o.optBoolean("mon") || o.optBoolean("cross")) {
            if (Settings.canDrawOverlays(c)) c.startForegroundService(i)
            else if (!asked) {
                asked = true
                c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } else c.stopService(i)
    }
}

class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        try {
            val o = JSONObject(c.getSharedPreferences("px", 0).getString("cfg", "{}")!!)
            if (o.optInt("boot") == 1 && Settings.canDrawOverlays(c) && (o.optBoolean("mon") || o.optBoolean("cross")))
                c.startForegroundService(Intent(c, OverlayService::class.java))
        } catch (e: Exception) { }
    }
}

class Cross(c: Context, private val st: Int, private val col: Int, private val r: Float) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    override fun onDraw(cv: Canvas) {
        val m = width / 2f
        val g = r * .32f
        for (pass in 0..1) {
            p.color = if (pass == 1) col else Color.argb(170, 0, 0, 0)
            p.strokeWidth = maxOf(2f, r / 8f) + (if (pass == 1) 0f else 3f)
            p.style = Paint.Style.STROKE
            fun ln(a: Float, b: Float, c2: Float, d: Float) = cv.drawLine(a, b, c2, d, p)
            fun dot(q: Float) { p.style = Paint.Style.FILL; cv.drawCircle(m, m, q, p); p.style = Paint.Style.STROKE }
            when (st) {
                0 -> dot(r * .16f + (if (pass == 1) 0f else 1.5f))
                1 -> { ln(m - r, m, m + r, m); ln(m, m - r, m, m + r) }
                2 -> { ln(m - r, m, m - g, m); ln(m + g, m, m + r, m); ln(m, m - r, m, m - g); ln(m, m + g, m, m + r); dot(r * .12f) }
                3 -> { cv.drawCircle(m, m, r * .7f, p); dot(r * .12f) }
                else -> { val d = r * .7f; val k = g * .7f
                    ln(m - d, m - d, m - k, m - k); ln(m + k, m + k, m + d, m + d)
                    ln(m + d, m - d, m + k, m - k); ln(m - k, m + k, m - d, m + d) }
            }
        }
    }
}

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private lateinit var st: Stats
    private val h = Handler(Looper.getMainLooper())
    private var cfg = JSONObject()
    private var hud: TextView? = null
    private var xh: View? = null
    private var wl: PowerManager.WakeLock? = null
    private var prevDnd = -1
    private val t0 = System.currentTimeMillis()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        st = Stats(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("px", "Monitor PoulXTools", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "px").setContentTitle("PoulXTools aktif")
            .setContentText("Monitor game berjalan").setSmallIcon(R.drawable.ic_stat).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rebuild() {
        hud?.let { wm.removeView(it) }; xh?.let { wm.removeView(it) }; hud = null; xh = null
        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val fl = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (cfg.optBoolean("mon")) {
            val tv = TextView(this)
            tv.setTextColor(Color.WHITE); tv.typeface = Typeface.DEFAULT_BOLD
            tv.textSize = 9f * cfg.optDouble("size", 1.0).toFloat()
            tv.setPadding(dp(10), dp(5), dp(10), dp(5)); tv.isSingleLine = true; tv.maxLines = 1
            tv.background = GradientDrawable().apply { setColor(Color.parseColor("#F21B1F2E")); setStroke(dp(1), Color.parseColor("#565C70")); cornerRadius = dp(12).toFloat() }
            tv.alpha = cfg.optInt("alpha", 95) / 100f
            val lp = WindowManager.LayoutParams(-2, -2, type, fl, PixelFormat.TRANSLUCENT)
            when (cfg.optString("pos", "top")) {
                "bottom" -> { lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; lp.y = dp(12) }
                "left" -> { lp.gravity = Gravity.START or Gravity.CENTER_VERTICAL; lp.x = dp(12) }
                "right" -> { lp.gravity = Gravity.END or Gravity.CENTER_VERTICAL; lp.x = dp(12) }
                else -> { lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; lp.y = dp(6) }
            }
            tv.setOnTouchListener(object : View.OnTouchListener {
                var dx = 0f; var dy = 0f; var sx = 0; var sy = 0
                override fun onTouch(v: View, e: MotionEvent): Boolean {
                    if (e.action == MotionEvent.ACTION_DOWN) {
                        if (lp.gravity != (Gravity.TOP or Gravity.START)) {
                            val loc = IntArray(2); v.getLocationOnScreen(loc)
                            lp.gravity = Gravity.TOP or Gravity.START; lp.x = loc[0]; lp.y = loc[1]; wm.updateViewLayout(v, lp)
                        }
                        sx = lp.x; sy = lp.y; dx = e.rawX; dy = e.rawY
                    } else if (e.action == MotionEvent.ACTION_MOVE) {
                        lp.x = sx + (e.rawX - dx).toInt(); lp.y = sy + (e.rawY - dy).toInt(); wm.updateViewLayout(v, lp)
                    }
                    return true
                }
            })
            wm.addView(tv, lp); hud = tv
        }
        if (cfg.optBoolean("cross")) {
            val r = (cfg.optDouble("xz", 24.0) * 0.5 * resources.displayMetrics.density).toFloat()
            val side = (r * 2 + dp(12)).toInt()
            val col = try { Color.parseColor(cfg.optString("xc", "#00ff66")) } catch (e: Exception) { Color.GREEN }
            val v = Cross(this, cfg.optInt("xt", 2), col, r)
            wm.addView(v, WindowManager.LayoutParams(side, side, type, fl or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.CENTER })
            xh = v
        }
    }

    @Suppress("DEPRECATION")
    private fun policy() {
        if (cfg.optInt("awake") == 1) {
            if (wl == null) wl = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "px:awake").also { it.acquire() }
        } else { wl?.release(); wl = null }
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.isNotificationPolicyAccessGranted) {
            if (cfg.optInt("dnd") == 1) {
                if (prevDnd < 0) prevDnd = nm.currentInterruptionFilter
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            } else if (prevDnd >= 0) { nm.setInterruptionFilter(prevDnd); prevDnd = -1 }
        }
    }

    private fun f(d: Double) = String.format(Locale("id", "ID"), "%.2f", d)

    private fun text(): String {
        val o = cfg.optJSONObject("items") ?: JSONObject()
        val p = ArrayList<String>()
        fun on(k: String) = o.optInt(k, 1) == 1
        if (on("clk")) p.add(SimpleDateFormat("HH.mm", Locale.getDefault()).format(Date()))
        if (on("fps")) p.add("${st.hz()}Hz")
        if (on("cpu")) { val c = st.cpu(); p.add(if (c >= 0) "CPU $c%" else "CPU --") }
        if (on("tmp")) { val t = st.temp(); p.add(if (cfg.optInt("f") == 1) "${(t * 1.8 + 32).roundToInt()}°F" else "${t.roundToInt()}°C") }
        if (on("net")) { val k = st.netKB(); p.add(if (k >= 1000) "${f(k / 1000)} MB/S" else "${f(k)} KB/S") }
        if (on("bat")) p.add("${st.level()}%")
        if (on("tm")) p.add(String.format(Locale("id", "ID"), "%.1fh", (System.currentTimeMillis() - t0) / 3600000.0))
        return p.joinToString("  |  ")
    }

    private val tick = object : Runnable {
        override fun run() {
            val vis = if (Overlay.appVisible) View.GONE else View.VISIBLE  // sembunyi saat PoulXTools sedang dibuka
            hud?.let { it.visibility = vis; if (vis == View.VISIBLE) it.text = text() }
            xh?.visibility = vis
            h.postDelayed(this, cfg.optLong("iv", 1000))
        }
    }

    override fun onStartCommand(i: Intent?, fl: Int, id: Int): Int {
        cfg = JSONObject(getSharedPreferences("px", 0).getString("cfg", "{}")!!)
        rebuild(); policy()
        h.removeCallbacks(tick); h.post(tick)
        return START_STICKY
    }

    override fun onDestroy() {
        h.removeCallbacks(tick)
        hud?.let { wm.removeView(it) }; xh?.let { wm.removeView(it) }
        cfg = JSONObject(); policy()
        super.onDestroy()
    }
}
