package com.itsash.tunnl

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/** Flutter bridge: channel `com.itsash.tunnl/control` (calls) and `com.itsash.tunnl/state` (status + counters). */
class MainActivity : FlutterActivity() {

    private lateinit var store: Store
    private lateinit var control: MethodChannel
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pendingVpn: (() -> Unit)? = null
    private var pendingVpnDenied: (() -> Unit)? = null
    private var pickResult: MethodChannel.Result? = null
    private var incoming: List<Map<String, String>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(this)
        store = Store(this)
        super.onCreate(savedInstanceState)
        readIncoming(intent)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTE)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readIncoming(intent)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        control = MethodChannel(messenger, "com.itsash.tunnl/control").apply { setMethodCallHandler(::onCall) }
        EventChannel(messenger, "com.itsash.tunnl/state").setStreamHandler(StateStream())
    }

    private fun onCall(call: MethodCall, result: MethodChannel.Result) {
        fun arg(k: String) = call.argument<String>(k)
        try {
            when (call.method) {
                "profiles" -> result.success(store.profiles().map { it.toMap() })
                "lastId" -> result.success(store.lastId())
                "pick" -> {
                    pickResult?.success(null)
                    pickResult = result
                    val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    @Suppress("DEPRECATION") startActivityForResult(i, REQ_PICK)
                }
                "takeIncoming" -> result.success(incoming.also { incoming = null })
                "import" -> background(result) {
                    store.import(arg("content").orEmpty(), arg("name").orEmpty()).toMap()
                }
                "rename" -> { store.rename(arg("id")!!, arg("name").orEmpty()); result.success(null) }
                "delete" -> {
                    val id = arg("id")!!
                    if (VpnState.current.profileId == id && VpnState.active) TunnlVpnService.disconnect(this)
                    store.delete(id)
                    result.success(null)
                }
                "setCredentials" -> background(result) {
                    store.setCredentials(arg("id")!!, arg("username").orEmpty(), arg("password"), call.argument<Boolean>("save") == true)
                    null
                }
                "connect" -> connect(call, result)
                "disconnect" -> { TunnlVpnService.disconnect(this); result.success(null) }
                "settings" -> result.success(store.settings().toMap())
                "updateSettings" -> {
                    store.updateSettings(call.arguments as Map<*, *>)
                    result.success(store.settings().toMap())
                }
                "apps" -> background(result) { apps() }
                "appIcon" -> background(result) { icon(arg("package")!!) }
                "log" -> result.success(VpnState.logLines())
                "lastCrash" -> result.success(CrashLog.read(this))
                "clearCrash" -> { CrashLog.clear(this); result.success(null) }
                "version" -> background(result) { Engine.version() }
                "vpnSettings" -> {
                    startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
                    result.success(null)
                }
                "openUrl" -> {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(arg("url"))))
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        } catch (e: Exception) {
            result.error("error", e.message, null)
        }
    }

    private fun background(result: MethodChannel.Result, f: () -> Any?) {
        io.execute {
            val r = runCatching(f)
            main.post {
                r.fold({ result.success(it) }, { result.error("error", it.message ?: "Error", null) })
            }
        }
    }

    // ---- connect: VPN permission first, then hand credentials to the service in memory ----

    private fun connect(call: MethodCall, result: MethodChannel.Result) {
        val id = call.argument<String>("id")!!
        val save = call.argument<Boolean>("save") == true
        val creds = TunnlVpnService.Pending.Creds(
            username = call.argument("username"), password = call.argument("password"),
            response = call.argument("response"), cookie = call.argument("cookie"),
            keyPassword = call.argument("keyPassword"),
        )
        creds.username?.let { store.setCredentials(id, it, creds.password, save) }
        creds.keyPassword?.let { store.setKeyPassword(id, if (save) it else null) }
        val go = {
            TunnlVpnService.connect(this, id, creds)
            result.success(true)
        }
        val ask = VpnService.prepare(this)
        if (ask == null) {
            go()
            return
        }
        pendingVpn = go
        pendingVpnDenied = { result.success(false) }
        @Suppress("DEPRECATION") startActivityForResult(ask, REQ_VPN)
    }

    @Deprecated("FlutterActivity has no AndroidX result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_VPN -> {
                if (resultCode == RESULT_OK) pendingVpn?.invoke() else pendingVpnDenied?.invoke()
                pendingVpn = null
                pendingVpnDenied = null
            }
            REQ_PICK -> {
                val r = pickResult ?: return
                pickResult = null
                val uris = data?.let { urisOf(it) }.orEmpty()
                if (resultCode != RESULT_OK || uris.isEmpty()) {
                    r.success(null)
                    return
                }
                background(r) { readAll(uris) }
            }
        }
    }

    /** A profile opened or shared from another app: kept until Dart asks with `takeIncoming`. */
    private fun readIncoming(i: Intent?) {
        val uris: List<Uri> = when (i?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(i.data)
            Intent.ACTION_SEND -> listOfNotNull(@Suppress("DEPRECATION") (i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri))
            Intent.ACTION_SEND_MULTIPLE ->
                @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        io.execute {
            val r = readAll(uris)
            main.post {
                incoming = r
                if (::control.isInitialized) control.invokeMethod("incoming", null)
            }
        }
    }

    private fun urisOf(data: Intent): List<Uri> {
        val clip = data.clipData
        return if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(data.data)
    }

    /** Every profile in the files: `[{name, content}]`, or `{name, error}` for a file that failed. */
    private fun readAll(uris: List<Uri>): List<Map<String, String>> = uris.flatMap { uri ->
        runCatching { readUri(uri).map { mapOf("name" to it.name, "content" to it.content) } }
            .getOrElse { listOf(mapOf("name" to nameOf(uri), "error" to (it.message ?: "Could not read the file."))) }
    }

    private fun nameOf(uri: Uri): String {
        var name = ""
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0).orEmpty()
            }
        }
        return name.ifBlank { uri.lastPathSegment?.substringAfterLast('/').orEmpty() }
    }

    private fun readUri(uri: Uri): List<ProfileFiles.Item> {
        val name = nameOf(uri)
        val bytes = contentResolver.openInputStream(uri)?.use { s ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            while (true) {
                val n = s.read(chunk)
                if (n < 0) break
                buf.write(chunk, 0, n)
                require(buf.size() <= MAX_FILE) { "This file is too large to be a VPN profile." }
            }
            buf.toByteArray()
        } ?: throw IllegalArgumentException("Could not read the file.")
        return ProfileFiles.read(name, bytes)
    }

    // ---- apps for split tunneling ----

    private fun apps(): List<Map<String, Any>> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val found = pm.queryIntentActivities(launcher, 0)
        return found.map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != packageName }
            .map {
                mapOf(
                    "package" to it.packageName,
                    "label" to it.loadLabel(pm).toString(),
                    "system" to ((it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0),
                )
            }
            .sortedBy { (it["label"] as String).lowercase() }
    }

    private fun icon(pkg: String): ByteArray? = runCatching {
        val d = packageManager.getApplicationIcon(pkg)
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(bmp))
        ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }.getOrNull()

    // ---- status stream: snapshot on change, counters every second while the UI listens ----

    private inner class StateStream : EventChannel.StreamHandler {
        private var sink: EventChannel.EventSink? = null
        private var last: LongArray? = null
        private var lastAt = 0L
        private val listener: (VpnState.Snapshot) -> Unit = { s -> sink?.success(mapOf("type" to "state") + s.toMap()) }
        private val tick = object : Runnable {
            override fun run() {
                val s = sink ?: return
                val st = VpnState.engine?.takeIf { VpnState.active }?.stats()
                val now = System.currentTimeMillis()
                if (st != null) {
                    val prev = last
                    val dt = (now - lastAt).coerceAtLeast(1)
                    val rin = if (prev == null) 0 else (st[0] - prev[0]).coerceAtLeast(0) * 1000 / dt
                    val rout = if (prev == null) 0 else (st[1] - prev[1]).coerceAtLeast(0) * 1000 / dt
                    s.success(mapOf("type" to "stats", "bytesIn" to st[0], "bytesOut" to st[1], "rateIn" to rin, "rateOut" to rout))
                }
                last = st
                lastAt = now
                main.postDelayed(this, 1000)
            }
        }

        override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
            sink = events
            VpnState.listen(listener)
            main.post(tick)
        }

        override fun onCancel(arguments: Any?) {
            sink = null
            VpnState.unlisten(listener)
            main.removeCallbacks(tick)
        }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQ_VPN = 41
        private const val REQ_PICK = 42
        private const val REQ_NOTE = 43
        private const val MAX_FILE = 8 * 1024 * 1024 // zip bundles; each profile is still capped by Store
    }
}
