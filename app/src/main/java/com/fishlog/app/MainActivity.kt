package com.fishlog.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : Activity() {

    private lateinit var web: WebView
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null
    private var openTrip: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        openTrip = intent?.getStringExtra("tripId") ?: ""

        // /assets/ = 화면 파일, /photos/ = 앱 안에 저장된 사진
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/photos/", WebViewAssetLoader.InternalStoragePathHandler(this, Store.photosDir(this)))
            .build()

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == APP_HOST) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (_: Exception) {
                }
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                val intent = if (params.isCaptureEnabled) {
                    // 카메라로 찍은 원본은 갤러리 "Pictures/낚시일기" 에도 남아요.
                    cameraUri = newCameraUri()
                    val uri = cameraUri
                    if (uri == null) null else Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    cameraUri = null
                    Intent(Intent.ACTION_GET_CONTENT)
                        .setType("image/*")
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                try {
                    if (intent == null) throw IllegalStateException()
                    startActivityForResult(intent, REQ_FILE)
                } catch (_: Exception) {
                    dropCameraUri()
                    fileCb = null
                    cb.onReceiveValue(null)
                    return false
                }
                return true
            }
        }

        web.addJavascriptInterface(Bridge(), "Android")

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState)
        } else {
            web.loadUrl("https://$APP_HOST/assets/index.html")
        }

        if (TripEngine.active(this) == null) Geo.registerAll(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val id = intent.getStringExtra("tripId") ?: return
        js("window.onNativeOpenTrip&&window.onNativeOpenTrip(${JSONObject.quote(id)})")
    }

    override fun onResume() {
        super.onResume()
        TripEngine.listener = { js("window.onNativeChange&&window.onNativeChange()") }
        js("window.onNativeChange&&window.onNativeChange()")
        Geo.registerAll(this)
    }

    override fun onPause() {
        super.onPause()
        TripEngine.listener = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Geo.registerAll(this, force = true)
        js("window.onNativeChange&&window.onNativeChange()")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_FILE -> {
                val cb = fileCb ?: return
                fileCb = null
                val cam = cameraUri
                cameraUri = null
                var result: Array<Uri>? = null
                if (resultCode == RESULT_OK) {
                    if (cam != null) {
                        result = arrayOf(cam)
                    } else {
                        val clip = data?.clipData
                        val single = data?.data
                        if (clip != null && clip.itemCount > 0) {
                            result = Array(clip.itemCount) { clip.getItemAt(it).uri }
                        } else if (single != null) {
                            result = arrayOf(single)
                        }
                    }
                } else if (cam != null) {
                    try {
                        contentResolver.delete(cam, null, null)
                    } catch (_: Exception) {
                    }
                }
                cb.onReceiveValue(result)
            }
            REQ_IMPORT -> {
                val uri = data?.data
                if (resultCode != RESULT_OK || uri == null) {
                    js("window.onNativeImport&&window.onNativeImport(-1)")
                    return
                }
                Thread {
                    val n = try {
                        importZip(uri)
                    } catch (_: Exception) {
                        -1
                    }
                    Geo.registerAll(this, force = true)
                    js("window.onNativeImport&&window.onNativeImport($n)")
                }.start()
            }
        }
    }

    private fun dropCameraUri() {
        cameraUri?.let {
            try {
                contentResolver.delete(it, null, null)
            } catch (_: Exception) {
            }
        }
        cameraUri = null
    }

    private fun newCameraUri(): Uri? = try {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "fish_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/낚시일기")
        }
        contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
    } catch (_: Exception) {
        null
    }

    private fun js(code: String) {
        runOnUiThread {
            if (::web.isInitialized) web.evaluateJavascript(code, null)
        }
    }

    private fun safeName(name: String) = File(name).name.replace(Regex("[^A-Za-z0-9_.-]"), "")

    // ---------- 백업 (사진 포함 zip, 다운로드/낚시일기 폴더) ----------

    private fun exportZip(): String {
        val name = "fishlog-backup-${LocalDate.now()}-${System.currentTimeMillis() % 100000}.zip"
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/낚시일기")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return ""
        val os = contentResolver.openOutputStream(uri) ?: return ""
        ZipOutputStream(os).use { z ->
            val data = JSONObject()
                .put("version", 1)
                .put("trips", Store.trips(this))
                .put("spots", Store.spots(this))
                .put("settings", Store.settings(this))
            z.putNextEntry(ZipEntry("data.json"))
            z.write(data.toString().toByteArray())
            z.closeEntry()
            Store.photosDir(this).listFiles()?.forEach { f ->
                z.putNextEntry(ZipEntry("photos/" + f.name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        return "다운로드/낚시일기/$name"
    }

    /** 같은 id가 이미 있으면 건너뛰고, 없는 기록·포인트·사진만 더해요. */
    private fun importZip(uri: Uri): Int {
        var added = 0
        val dir = Store.photosDir(this)
        val input = contentResolver.openInputStream(uri) ?: return -1
        ZipInputStream(input).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (!e.isDirectory) {
                    if (e.name == "data.json") {
                        val data = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                        val trips = data.optJSONArray("trips") ?: JSONArray()
                        val spots = data.optJSONArray("spots") ?: JSONArray()
                        Store.editTrips(this) { arr ->
                            for (i in 0 until trips.length()) {
                                val t = trips.optJSONObject(i) ?: continue
                                if (Store.indexOf(arr, t.optString("id")) < 0) {
                                    if (t.optString("status") == "active") t.put("status", "done").put("end", t.optLong("start") + 3_600_000)
                                    arr.put(t)
                                    added++
                                }
                            }
                        }
                        Store.editSpots(this) { arr ->
                            for (i in 0 until spots.length()) {
                                val s = spots.optJSONObject(i) ?: continue
                                if (Store.indexOf(arr, s.optString("id")) < 0) arr.put(s)
                            }
                        }
                    } else if (e.name.startsWith("photos/")) {
                        val n = safeName(e.name)
                        val f = File(dir, n)
                        if (n.isNotEmpty() && !f.exists()) f.outputStream().use { z.copyTo(it) }
                    }
                }
                z.closeEntry()
                e = z.nextEntry
            }
        }
        TripEngine.changed()
        return added
    }

    /** 화면(JavaScript)에서 window.Android 로 부르는 기능들 */
    inner class Bridge {
        private val ctx get() = this@MainActivity

        @JavascriptInterface
        fun isApp(): Boolean = true

        @JavascriptInterface
        fun getData(): String = JSONObject()
            .put("trips", Store.trips(ctx))
            .put("spots", Store.spots(ctx))
            .put("settings", Store.settings(ctx))
            .toString()

        @JavascriptInterface
        fun consumeOpenTrip(): String {
            val id = openTrip
            openTrip = ""
            return id
        }

        // ----- 낚시 기록 -----

        @JavascriptInterface
        fun startTrip(lat: String, lon: String, spotId: String): String {
            val spot = Store.spot(ctx, spotId)
            return TripEngine.start(
                ctx, lat.toDoubleOrNull() ?: 0.0, lon.toDoubleOrNull() ?: 0.0,
                spot, System.currentTimeMillis(), false
            )
        }

        @JavascriptInterface
        fun endTrip(id: String) {
            TripEngine.end(ctx, id, System.currentTimeMillis())
        }

        @JavascriptInterface
        fun deleteTrip(id: String) {
            TripEngine.delete(ctx, id)
        }

        /** 지난 낚시를 직접 추가 */
        @JavascriptInterface
        fun addPastTrip(json: String): String {
            val o = JSONObject(json)
            val start = o.optLong("start")
            val id = "t$start"
            Store.editTrips(ctx) { arr ->
                if (Store.indexOf(arr, id) < 0) {
                    arr.put(
                        JSONObject()
                            .put("id", id).put("start", start).put("end", o.optLong("end"))
                            .put("status", "done").put("auto", false)
                            .put("lat", o.optDouble("lat")).put("lon", o.optDouble("lon"))
                            .put("spotId", o.optString("spotId")).put("spotName", o.optString("spotName"))
                            .put("catches", JSONArray()).put("photos", JSONArray())
                            .put("notes", "").put("tackle", "").put("rating", 0)
                    )
                }
                Unit
            }
            ConditionsWorker.enqueue(ctx, id)
            return id
        }

        /** 바뀐 칸만 받아서 고쳐요 (자동 종료·날씨 갱신과 서로 덮어쓰지 않도록). */
        @JavascriptInterface
        fun updateTrip(id: String, patchJson: String) {
            val patch = JSONObject(patchJson)
            val allowed = setOf("notes", "tackle", "gear", "catches", "rating", "start", "end", "spotId", "spotName", "lat", "lon", "title")
            var timeChanged = false
            Store.editTrips(ctx) { arr ->
                val i = Store.indexOf(arr, id)
                if (i >= 0) {
                    val t = arr.getJSONObject(i)
                    val keys = patch.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k !in allowed) continue
                        if (k == "end" && t.optString("status") == "active") continue
                        t.put(k, patch.get(k))
                        if (k == "start" || k == "end" || k == "lat" || k == "lon") timeChanged = true
                    }
                }
                Unit
            }
            if (timeChanged) ConditionsWorker.enqueue(ctx, id)
        }

        @JavascriptInterface
        fun refreshWeather(id: String) {
            ConditionsWorker.enqueue(ctx, id)
        }

        // ----- 사진 -----

        @JavascriptInterface
        fun savePhoto(id: String, b64: String): String {
            val bytes = try {
                Base64.decode(b64, Base64.DEFAULT)
            } catch (_: Exception) {
                return ""
            }
            val name = safeName("${id}_${System.currentTimeMillis()}.jpg")
            File(Store.photosDir(ctx), name).writeBytes(bytes)
            Store.editTrips(ctx) { arr ->
                val i = Store.indexOf(arr, id)
                if (i >= 0) {
                    val t = arr.getJSONObject(i)
                    val p = t.optJSONArray("photos") ?: JSONArray().also { t.put("photos", it) }
                    p.put(name)
                }
                Unit
            }
            return name
        }

        @JavascriptInterface
        fun deletePhoto(id: String, name: String) {
            val n = safeName(name)
            File(Store.photosDir(ctx), n).delete()
            Store.editTrips(ctx) { arr ->
                val i = Store.indexOf(arr, id)
                if (i >= 0) {
                    val t = arr.getJSONObject(i)
                    val p = t.optJSONArray("photos") ?: JSONArray()
                    val keep = JSONArray()
                    for (k in 0 until p.length()) if (p.optString(k) != n) keep.put(p.optString(k))
                    t.put("photos", keep)
                }
                Unit
            }
        }

        // ----- 포인트 -----

        @JavascriptInterface
        fun saveSpot(json: String): String {
            val o = JSONObject(json)
            var id = o.optString("id")
            if (id.isEmpty()) id = "s${System.currentTimeMillis()}"
            Store.editSpots(ctx) { arr ->
                val i = Store.indexOf(arr, id)
                val s = if (i >= 0) arr.getJSONObject(i) else JSONObject().also { arr.put(it) }
                s.put("id", id)
                    .put("name", o.optString("name", "포인트"))
                    .put("lat", o.optDouble("lat", s.optDouble("lat")))
                    .put("lon", o.optDouble("lon", s.optDouble("lon")))
                    .put("radius", o.optInt("radius", Store.defaultRadius(ctx)))
                    .put("auto", o.optBoolean("auto", true))
                Unit
            }
            Geo.registerAll(ctx)
            return id
        }

        @JavascriptInterface
        fun deleteSpot(id: String) {
            Store.editSpots(ctx) { arr ->
                val i = Store.indexOf(arr, id)
                if (i >= 0) arr.remove(i)
                Unit
            }
            Geo.registerAll(ctx)
        }

        @JavascriptInterface
        fun saveSettings(json: String) {
            val o = JSONObject(json)
            Store.prefs(ctx).edit()
                .putInt("loiterMin", o.optInt("loiterMin", Store.loiterMin(ctx)).coerceIn(3, 60))
                .putInt("radius", o.optInt("radius", Store.defaultRadius(ctx)).coerceIn(50, 3000))
                .apply()
            Geo.registerAll(ctx)
        }

        // ----- 위치 -----

        @JavascriptInterface
        fun getLocation() {
            if (!Geo.hasFine(ctx)) {
                runOnUiThread {
                    requestPermissions(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                        REQ_LOC
                    )
                }
                js("window.onNativeLocation&&window.onNativeLocation('{\"ok\":false,\"err\":\"perm\"}')")
                return
            }
            runOnUiThread {
                Geo.current(ctx) { loc ->
                    if (loc == null) {
                        js("window.onNativeLocation&&window.onNativeLocation('{\"ok\":false,\"err\":\"none\"}')")
                    } else {
                        Thread {
                            val o = JSONObject()
                                .put("ok", true)
                                .put("lat", loc.latitude).put("lon", loc.longitude)
                                .put("acc", loc.accuracy.toDouble())
                                .put("place", Geo.placeName(ctx, loc.latitude, loc.longitude))
                            js("window.onNativeLocation&&window.onNativeLocation(${JSONObject.quote(o.toString())})")
                        }.start()
                    }
                }
            }
        }

        /** 장소 이름으로 검색 (예: "오천항") → window.onNativePlaces([{name,lat,lon}]) */
        @JavascriptInterface
        fun searchPlace(q: String) {
            Thread {
                val arr = JSONArray()
                try {
                    @Suppress("DEPRECATION")
                    Geocoder(ctx, Locale.KOREA).getFromLocationName(q, 6)?.forEach { a ->
                        arr.put(
                            JSONObject()
                                .put("name", listOfNotNull(a.featureName, a.getAddressLine(0)).distinct().joinToString(" · "))
                                .put("lat", a.latitude)
                                .put("lon", a.longitude)
                        )
                    }
                } catch (_: Exception) {
                }
                js("window.onNativePlaces&&window.onNativePlaces(${JSONObject.quote(arr.toString())})")
            }.start()
        }

        /** 좌표 → 지명 (포인트 이름 기본값용) */
        @JavascriptInterface
        fun placeName(lat: String, lon: String): String {
            val la = lat.toDoubleOrNull() ?: return ""
            val lo = lon.toDoubleOrNull() ?: return ""
            return Geo.placeName(ctx, la, lo)
        }

        // ----- 권한 -----

        @JavascriptInterface
        fun permState(): String {
            val pm = getSystemService(PowerManager::class.java)
            return JSONObject()
                .put("fine", Geo.hasFine(ctx))
                .put("background", Geo.hasBackground(ctx))
                .put(
                    "notify", Build.VERSION.SDK_INT < 33 ||
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                )
                .put("battery", pm.isIgnoringBatteryOptimizations(packageName))
                .toString()
        }

        @JavascriptInterface
        fun requestLocation() = runOnUiThread {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                REQ_LOC
            )
        }

        /** "항상 허용" — 안드로이드 11부터는 시스템 설정 화면이 열려요. */
        @JavascriptInterface
        fun requestBackground() = runOnUiThread {
            if (!Geo.hasFine(ctx)) {
                requestPermissions(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                    REQ_LOC
                )
            } else {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG)
            }
        }

        @JavascriptInterface
        fun requestNotify() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            }
        }

        @SuppressLint("BatteryLife")
        @JavascriptInterface
        fun requestBattery() = runOnUiThread {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            } catch (_: Exception) {
                openAppSettings()
            }
        }

        @JavascriptInterface
        fun openAppSettings() = runOnUiThread {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
            }
        }

        // ----- 백업 -----

        @JavascriptInterface
        fun exportBackup() {
            Thread {
                val path = try {
                    exportZip()
                } catch (_: Exception) {
                    ""
                }
                js("window.onNativeExport&&window.onNativeExport(${JSONObject.quote(path)})")
            }.start()
        }

        @JavascriptInterface
        fun importBackup() = runOnUiThread {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                )
            try {
                startActivityForResult(i, REQ_IMPORT)
            } catch (_: Exception) {
                js("window.onNativeImport&&window.onNativeImport(-1)")
            }
        }
    }

    companion object {
        const val APP_HOST = "appassets.androidplatform.net"
        private const val REQ_FILE = 10
        private const val REQ_IMPORT = 11
        private const val REQ_LOC = 1
        private const val REQ_BG = 2
        private const val REQ_NOTIFY = 3
    }
}
