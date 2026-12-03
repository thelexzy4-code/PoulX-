package id.poulx.tools

import android.app.Activity
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Dipanggil dari HTML sebagai window.PoulX.* */
class Bridge(private val a: Activity) {
    private val st = Stats(a)

    @JavascriptInterface fun stats(): String = st.json()

    // ---- Grafik Free Fire (preferensi driver ANGLE) ----
    private val ffPk = listOf("com.dts.freefireth", "com.dts.freefiremax")
    private val kPk = "angle_gl_driver_selection_pkgs"
    private val kVal = "angle_gl_driver_selection_values"
    private fun has(pk: String) = try { a.packageManager.getPackageInfo(pk, 0); true } catch (e: Exception) { false }
    private fun canSecure() = a.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    @JavascriptInterface fun gfxInfo(): String {
        val pm = a.packageManager
        val o = JSONObject()
        val screen = pm.resolveActivity(Intent("android.settings.GRAPHICS_DRIVER_SETTINGS"), 0) != null
        val app = listOf("com.android.angle", "com.google.android.angle").any { has(it) }
        val lib = listOf("/system/lib64/libGLESv2_angle.so", "/vendor/lib64/egl/libGLESv2_angle.so").any { File(it).exists() }
        o.put("angle", screen || app || lib)
        o.put("secure", canSecure())
        o.put("es", (a.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).deviceConfigurationInfo.glEsVersion)
        val vk = pm.systemAvailableFeatures.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version ?: 0
        o.put("vk", if (vk > 0) "${vk shr 22}.${(vk shr 12) and 0x3ff}" else "")
        val inst = JSONArray(); ffPk.filter { has(it) }.forEach { inst.put(it) }
        o.put("ff", inst)
        var mode = "default"
        try {
            val ps = (Settings.Global.getString(a.contentResolver, kPk) ?: "").split(",")
            val vs = (Settings.Global.getString(a.contentResolver, kVal) ?: "").split(",")
            val i = ps.indexOfFirst { it in ffPk }
            if (i >= 0 && i < vs.size && vs[i].isNotBlank()) mode = vs[i]
        } catch (e: Exception) { }
        o.put("mode", mode)
        o.put("mc", mcState())
        return o.toString()
    }

    private fun openGfx() {
        a.runOnUiThread {
            for (i in listOf(Intent("android.settings.GRAPHICS_DRIVER_SETTINGS"), Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))) {
                try { a.startActivity(i); break } catch (e: Exception) { }
            }
        }
    }

    @JavascriptInterface fun gfxOpen() { openGfx() }

    // ---- Grafik MC: tekstur kotak lewat fitur ANGLE (butuh izin WRITE_SECURE_SETTINGS) ----
    private val kFeat = "angle_egl_features"
    private fun lst(k: String, keep: Boolean = false): MutableList<String> {
        val s = Settings.Global.getString(a.contentResolver, k) ?: ""
        if (s.isEmpty()) return mutableListOf()
        val l = s.split(",")
        return (if (keep) l else l.filter { it.isNotBlank() }).toMutableList()
    }

    private fun mcState(): JSONObject {
        val o = JSONObject().put("lod", 0).put("nearest", false).put("mip", false)
            .put("aniso", false).put("tex4k", false).put("msaa", false).put("prec", false)
        val pk = JSONArray()
        try {
            val ps = lst(kPk); val fs = lst(kFeat, true)
            for (p in ffPk) {
                val i = ps.indexOf(p)
                if (i < 0) continue
                pk.put(p)
                val f = (fs.getOrNull(i) ?: "").lowercase()
                if (f.isNotEmpty()) {
                    o.put("nearest", f.contains("nearest_filtering") || f.contains("nearestfiltering"))
                    o.put("mip", f.contains("mip"))
                    o.put("aniso", f.contains("anisotropic")).put("tex4k", f.contains("4096"))
                    o.put("msaa", f.contains("msaa")).put("prec", f.contains("mediump"))
                    for (n in 1..4) if (f.contains("lod_offset_$n") || f.contains("lodoffset$n")) o.put("lod", n)
                }
            }
        } catch (e: Exception) { }
        return o.put("pk", pk)
    }

    @JavascriptInterface fun mcApply(json: String): String {
        if (!canSecure()) return "Aktivasi belum dilakukan"
        return try {
            val o = JSONObject(json)
            val arr = o.optJSONArray("pk")
            val sel = if (arr == null) emptyList() else (0 until arr.length()).map { arr.getString(it) }
            val lod = o.optInt("lod", 0)
            val feats = ArrayList<String>()
            // nama fitur ditulis dua gaya (camelCase & snake_case) karena beda versi ANGLE memakai gaya berbeda
            if (lod in 1..4) { feats.add("forceTextureLodOffset$lod"); feats.add("force_texture_lod_offset_$lod") }
            if (o.optBoolean("nearest")) { feats.add("forceNearestFiltering"); feats.add("force_nearest_filtering") }
            if (o.optBoolean("mip")) { feats.add("forceNearestMipFiltering"); feats.add("force_nearest_mip_filtering") }
            if (o.optBoolean("aniso")) { feats.add("disableAnisotropicFiltering"); feats.add("disable_anisotropic_filtering") }
            if (o.optBoolean("tex4k")) { feats.add("limitMaxTextureSizeTo4096"); feats.add("limit_max_texture_size_to_4096") }
            if (o.optBoolean("msaa")) { feats.add("limitMaxMSAASamplesTo4"); feats.add("limit_max_msaa_samples_to_4") }
            if (o.optBoolean("prec")) { feats.add("forceFragmentShaderPrecisionHighpToMediump"); feats.add("force_fragment_shader_precision_highp_to_mediump") }
            val ps = lst(kPk); val vs = lst(kVal); val fs = lst(kFeat, true)
            while (vs.size < ps.size) vs.add("default")
            while (fs.size < ps.size) fs.add("")
            for (p in ffPk) {
                val i = ps.indexOf(p)
                if (p in sel && has(p)) {
                    val idx = if (i >= 0) i else { ps.add(p); vs.add("angle"); fs.add(""); ps.size - 1 }
                    vs[idx] = "angle"; fs[idx] = feats.joinToString(":")
                } else if (i >= 0) fs[i] = ""
            }
            val cr = a.contentResolver
            Settings.Global.putString(cr, kPk, ps.joinToString(","))
            Settings.Global.putString(cr, kVal, vs.joinToString(","))
            Settings.Global.putString(cr, kFeat, if (fs.all { it.isEmpty() }) "" else fs.joinToString(","))
            "Tersimpan. Tutup Free Fire lalu buka lagi agar grafis berubah."
        } catch (e: Exception) { "Gagal menerapkan: " + e.javaClass.simpleName }
    }

    @JavascriptInterface fun mcReset(): String {
        if (!canSecure()) return "Aktivasi belum dilakukan"
        return try {
            val ps = lst(kPk); val vs = lst(kVal); val fs = lst(kFeat, true)
            for (p in ffPk) {
                val i = ps.indexOf(p)
                if (i >= 0) { ps.removeAt(i); if (i < vs.size) vs.removeAt(i); if (i < fs.size) fs.removeAt(i) }
            }
            val cr = a.contentResolver
            Settings.Global.putString(cr, kPk, ps.joinToString(","))
            Settings.Global.putString(cr, kVal, vs.joinToString(","))
            Settings.Global.putString(cr, kFeat, if (fs.all { it.isEmpty() }) "" else fs.joinToString(","))
            "Dikembalikan ke grafis asli. Buka ulang Free Fire."
        } catch (e: Exception) { "Gagal mengembalikan: " + e.javaClass.simpleName }
    }

    /** Saturasi lewat mode warna bawaan HP (0 Natural, 1 Cerah, 2 Jenuh). Tidak semua HP mendukung. */
    @JavascriptInterface fun satSet(pct: Int): String {
        val mode = if (pct < 110) 0 else if (pct < 150) 1 else 2
        val names = listOf("Natural", "Cerah", "Jenuh")
        var ok = false
        if (canSecure()) try { Settings.Secure.putInt(a.contentResolver, "display_color_mode", mode); ok = true } catch (e: Exception) { }
        if (Settings.System.canWrite(a)) try { Settings.System.putInt(a.contentResolver, "display_color_mode", mode); ok = true } catch (e: Exception) { }
        if (!ok) {
            a.runOnUiThread { try { a.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + a.packageName))) } catch (e: Exception) { } }
            return "Beri izin ubah pengaturan sistem, lalu tekan Terapkan lagi"
        }
        return "Mode warna: ${names[mode]}. Jika layar tidak berubah, HP-mu tidak mendukung; pakai perintah presisi."
    }

    @JavascriptInterface fun copy(t: String) {
        a.runOnUiThread { (a.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("px", t)) }
    }

    @JavascriptInterface fun gfxSet(mode: String): String {
        val pk = ffPk.filter { has(it) }
        if (pk.isEmpty()) return "Free Fire belum terpasang"
        if (!canSecure()) { openGfx(); return "Di layar yang terbuka: pilih Free Fire lalu pilih driver" }
        return try {
            val cr = a.contentResolver
            val ps = (Settings.Global.getString(cr, kPk) ?: "").split(",").filter { it.isNotBlank() }.toMutableList()
            val vs = (Settings.Global.getString(cr, kVal) ?: "").split(",").filter { it.isNotBlank() }.toMutableList()
            while (vs.size < ps.size) vs.add("default")
            for (p in pk) { val i = ps.indexOf(p); if (i >= 0) vs[i] = mode else { ps.add(p); vs.add(mode) } }
            Settings.Global.putString(cr, kPk, ps.joinToString(","))
            Settings.Global.putString(cr, kVal, vs.joinToString(","))
            "Grafik diatur ke $mode. Tutup lalu buka ulang Free Fire."
        } catch (e: Exception) { "Gagal menerapkan: " + e.javaClass.simpleName }
    }

    @JavascriptInterface fun apps(): String {
        val pm = a.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val arr = JSONArray()
        pm.queryIntentActivities(i, 0).map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }.filter { it.packageName != a.packageName }
            .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }
            .forEach { ai ->
                @Suppress("DEPRECATION")
                val game = ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
                arr.put(JSONObject().put("n", pm.getApplicationLabel(ai).toString()).put("p", ai.packageName)
                    .put("s", "APK " + File(ai.sourceDir).length() / 1048576 + " MB").put("g", game)
                    .put("i", icon(pm.getApplicationIcon(ai))))
            }
        return arr.toString()
    }

    private fun icon(d: Drawable): String {
        val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 64, 64); d.draw(Canvas(b))
        val o = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, o)
        return "data:image/png;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }

    @JavascriptInterface fun launch(p: String) {
        a.runOnUiThread { a.packageManager.getLaunchIntentForPackage(p)?.let { a.startActivity(it) } }
    }

    @JavascriptInterface fun boostPlay(p: String) {
        Thread {
            killBg()
            try {
                val o = JSONObject(a.getSharedPreferences("px", 0).getString("cfg", "{}")!!)
                if (o.optInt("auto", 1) == 1) { o.put("mon", true); a.runOnUiThread { Overlay.apply(a, o.toString()) } }
            } catch (e: Exception) { }
            launch(p)
        }.start()
    }

    /** Menutup proses latar semua aplikasi non-sistem; mengembalikan RAM yang dibebaskan (MB). */
    private fun killBg(): Long {
        val before = st.availMb()
        val am = a.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        @Suppress("DEPRECATION")
        a.packageManager.getInstalledApplications(0).forEach {
            if (it.packageName != a.packageName && (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0)
                am.killBackgroundProcesses(it.packageName)
        }
        Thread.sleep(600)
        return (st.availMb() - before).coerceAtLeast(0)
    }

    private fun size(f: File): Long = if (f.isDirectory) (f.listFiles()?.sumOf { size(it) } ?: 0L) else f.length()
    private fun clearOwnCache(): Long {
        var n = 0L
        listOfNotNull(a.cacheDir, a.externalCacheDir).forEach { d ->
            d.listFiles()?.forEach { n += size(it); it.deleteRecursively() }
        }
        return n
    }

    @JavascriptInterface fun clean(k: String): String = when (k) {
        "ram", "cool", "net", "power" -> killBg().let { if (it > 0) "$it MB dibebaskan" else "Sudah bersih, tidak ada app latar" }
        "game" -> { killBg(); "App latar ditutup, siap main" }
        "cache" -> "${clearOwnCache() / 1048576} MB cache dibuang. Cache app lain: Setelan HP > Aplikasi"
        "junk" -> {
            clearOwnCache()
            a.runOnUiThread { try { a.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) } catch (e: Exception) { } }
            "Membuka pengaturan penyimpanan HP"
        }
        "dim" -> dim()
        "sync" -> {
            val on = ContentResolver.getMasterSyncAutomatically()
            ContentResolver.setMasterSyncAutomatically(!on)
            if (on) "Sinkron otomatis dimatikan" else "Sinkron otomatis dinyalakan lagi"
        }
        "saver" -> {
            a.runOnUiThread { try { a.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) } catch (e: Exception) { } }
            "Membuka pengaturan Hemat Baterai"
        }
        else -> "Selesai"
    }

    /** Redupkan layar (hemat daya & panas); ketuk lagi untuk mengembalikan. Butuh izin "ubah pengaturan sistem". */
    private fun dim(): String {
        if (!Settings.System.canWrite(a)) {
            a.runOnUiThread { a.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + a.packageName))) }
            return "Beri izin ubah pengaturan sistem, lalu ketuk lagi"
        }
        val sp = a.getSharedPreferences("px", 0)
        val old = sp.getInt("bright", -1)
        return if (old >= 0) {
            Settings.System.putInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS, old)
            sp.edit().remove("bright").apply()
            "Kecerahan dikembalikan"
        } else {
            val cur = Settings.System.getInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            sp.edit().putInt("bright", cur).apply()
            Settings.System.putInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 60)
            "Layar diredupkan (hemat daya, HP lebih dingin)"
        }
    }

    @JavascriptInterface fun stabilize(on: Boolean) {
        Thread { if (on) killBg() }.start()
        val nm = a.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.isNotificationPolicyAccessGranted)
            nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        else if (on) a.runOnUiThread { a.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
    }

    @JavascriptInterface fun xmode(on: Boolean) { if (on) Thread { killBg() }.start() }

    @JavascriptInterface fun overlay(json: String) { a.runOnUiThread { Overlay.apply(a, json) } }

    @JavascriptInterface fun openUrl(u: String) {
        a.runOnUiThread { try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (e: Exception) { } }
    }

    @JavascriptInterface fun share(t: String) {
        a.runOnUiThread { a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), null)) }
    }
}
