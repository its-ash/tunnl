package com.itsash.tunnl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.TileService
import android.content.ComponentName
import java.math.BigInteger
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * The VPN. Runs the OpenVPN 3 core on its own thread with no Flutter engine, so it stays light
 * while the UI is closed. Per-app routing is done by Android (allowed / disallowed apps).
 */
class TunnlVpnService : VpnService(), Engine.Host {

    private lateinit var store: Store
    private var engine: Engine? = null
    private var worker: Thread? = null
    @Volatile private var userStop = false
    @Volatile private var lastError = ""
    @Volatile private var authFailed = false
    @Volatile private var challengeCookie = ""
    private var profile: Profile? = null
    private var network: Network? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        store = Store(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnect()
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> intent.getStringExtra(EXTRA_ID)?.let { start(it, Pending.take()) }
            // Always-on VPN, or the system restarted us: connect the last profile.
            else -> {
                val id = store.lastId()
                if (id == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (worker == null) start(id, null)
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        disconnect()
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    // ---- session ----

    private fun start(id: String, once: Pending.Creds?) {
        val p = store.profile(id)
        val content = store.content(id)
        if (p == null || content == null) {
            fail(id, "", "This profile no longer exists.")
            return
        }
        foreground(p.name, getString(R.string.state_connecting))
        // Switching profiles: stop the old session without running its finish() (which stops the service).
        val old = worker
        val oldEngine = engine
        if (old != null) {
            engine = null
            worker = null
            oldEngine?.stop()
            old.join(5000)
            unwatchNetwork()
        }
        // A dynamic challenge answer goes back with the cookie from the failed attempt.
        val prev = VpnState.current
        val cookie = if (prev.need == VpnState.Need.CHALLENGE && prev.profileId == id && once?.response != null) prev.challengeCookie else ""
        profile = p
        store.setLast(id)
        userStop = false
        lastError = ""
        authFailed = false
        challengeCookie = ""
        VpnState.clearLog()
        VpnState.update {
            VpnState.Snapshot(phase = VpnState.Phase.CONNECTING, profileId = id, profileName = p.name, detail = "Starting")
        }
        refreshTile()

        val opts = options(p, once, cookie) ?: return
        val e = Engine(this)
        engine = e
        VpnState.engine = e
        watchNetwork()
        worker = Thread({
            val err = try {
                e.connect(content, opts)
            } catch (t: Throwable) {
                t.message ?: t.javaClass.simpleName
            }
            if (engine === e) finish(p, err)
            if (VpnState.engine === e) VpnState.engine = null
            e.destroy()
        }, "tunnl-engine").apply { start() }
    }

    /** Engine options for [p], or null after reporting what is missing. */
    private fun options(p: Profile, once: Pending.Creds?, cookie: String): Map<String, String>? {
        val s = store.settings()
        val o = mutableMapOf(
            "allowLan" to if (s.allowLan) "1" else "0",
            "routeEmulation" to if (Build.VERSION.SDK_INT < 33) "1" else "0",
            "legacy" to if (s.legacy) "1" else "0",
            "nonPreferred" to if (s.legacy) "1" else "0",
            "proto" to s.proto,
            "gui" to "tunnl ${versionName()}",
            "platform" to "Android ${Build.VERSION.RELEASE}",
        )
        if (cookie.isNotEmpty()) {
            o["cookie"] = cookie
            o["response"] = once?.response.orEmpty()
        } else if (!p.autologin) {
            val user = once?.username ?: p.username
            val pass = once?.password ?: store.password(p.id)
            if (user.isBlank() || pass == null) {
                fail(p.id, p.name, "", VpnState.Need.CREDENTIALS)
                return null
            }
            o["username"] = user
            o["password"] = pass
            once?.response?.let { o["response"] = it }
        }
        if (p.keyPassword) {
            val kp = once?.keyPassword ?: store.keyPassword(p.id)
            if (kp == null) {
                fail(p.id, p.name, "", VpnState.Need.KEY_PASSWORD)
                return null
            }
            o["keyPassword"] = kp
        }
        if (s.mode == RouteMode.ONLY && s.apps.none { installed(it) }) {
            fail(p.id, p.name, getString(R.string.err_no_apps))
            return null
        }
        return o
    }

    private fun finish(p: Profile, err: String) {
        engine = null
        worker = null
        unwatchNetwork()
        val cookie = challengeCookie
        when {
            cookie.isNotEmpty() -> {
                val c = parseChallenge(cookie)
                VpnState.update {
                    it.copy(
                        phase = VpnState.Phase.ERROR, need = VpnState.Need.CHALLENGE, challenge = c.first,
                        challengeEcho = c.second, challengeCookie = cookie, error = "", since = 0,
                    )
                }
            }
            userStop -> VpnState.update { VpnState.Snapshot(profileId = p.id, profileName = p.name) }
            authFailed -> {
                store.setCredentials(p.id, p.username, null, false)
                VpnState.update {
                    VpnState.Snapshot(
                        phase = VpnState.Phase.ERROR, profileId = p.id, profileName = p.name,
                        error = getString(R.string.err_auth), need = VpnState.Need.CREDENTIALS,
                    )
                }
            }
            else -> {
                val msg = lastError.ifBlank { err }
                VpnState.update {
                    if (msg.isBlank()) VpnState.Snapshot(profileId = p.id, profileName = p.name)
                    else VpnState.Snapshot(phase = VpnState.Phase.ERROR, profileId = p.id, profileName = p.name, error = msg)
                }
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (VpnState.current.phase == VpnState.Phase.ERROR && !userStop) notifyError(p.name, VpnState.current)
        refreshTile()
        stopSelf()
    }

    private fun fail(id: String, name: String, error: String, need: VpnState.Need = VpnState.Need.NONE) {
        VpnState.update { VpnState.Snapshot(phase = VpnState.Phase.ERROR, profileId = id, profileName = name, error = error, need = need) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (need != VpnState.Need.NONE || error.isNotBlank()) notifyError(name, VpnState.current)
        if (worker == null) stopSelf()
    }

    private fun disconnect() {
        val e = engine ?: run {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        userStop = true
        VpnState.update { it.copy(phase = VpnState.Phase.DISCONNECTING, detail = "") }
        e.stop()
    }

    // ---- Engine.Host ----

    override fun establish(config: String): Int {
        if (userStop) return -1
        val p = profile ?: return -1
        val s = store.settings()
        val b = Builder()
        var session = p.name
        var hasV4 = false
        var hasV6 = false
        config.lineSequence().map { it.split(' ') }.forEach { f ->
            try {
                when (f[0]) {
                    "addr" -> {
                        b.addAddress(f[1], f[2].toInt())
                        if (f[3] == "1") hasV6 = true else hasV4 = true
                    }
                    "route" -> addRoute(b, f[1], f[2].toInt())
                    "exclude" -> if (Build.VERSION.SDK_INT >= 33) {
                        b.excludeRoute(IpPrefix(InetAddress.getByName(f[1]), f[2].toInt()))
                    }
                    "dns" -> b.addDnsServer(f[1])
                    "domain" -> b.addSearchDomain(f[1])
                    "mtu" -> b.setMtu(f[1].toInt())
                    "session" -> session = f.drop(1).joinToString(" ")
                    "proxy" -> if (Build.VERSION.SDK_INT >= 29) b.setHttpProxy(ProxyInfo.buildDirectProxy(f[1], f[2].toInt()))
                }
            } catch (t: Exception) {
                VpnState.log("tun: ignored '${f.joinToString(" ")}': ${t.message}")
            }
        }
        if (!hasV4 && !hasV6) return -1
        b.setSession(session)
        b.setConfigureIntent(openApp())
        when (s.mode) {
            RouteMode.ALL -> Unit
            RouteMode.ONLY -> s.apps.filter { installed(it) && it != packageName }.forEach { b.addAllowedApplication(it) }
            RouteMode.EXCEPT -> s.apps.filter { installed(it) }.forEach { b.addDisallowedApplication(it) }
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false) // follow the underlying network
        network?.let { b.setUnderlyingNetworks(arrayOf(it)) }
        val pfd = try {
            b.establish()
        } catch (t: Exception) {
            lastError = t.message ?: "Android refused to start the VPN."
            null
        } ?: return -1
        return pfd.detachFd()
    }

    private fun addRoute(b: Builder, ip: String, prefix: Int) {
        val addr = InetAddress.getByName(ip)
        // Android rejects routes whose host bits are set: mask them off.
        val bytes = addr.address
        for (i in bytes.indices) {
            val keep = (prefix - i * 8).coerceIn(0, 8)
            bytes[i] = (bytes[i].toInt() and (0xFF shl (8 - keep))).toByte()
        }
        b.addRoute(InetAddress.getByAddress(bytes), prefix)
    }

    override fun protect(fd: Int): Boolean = super.protect(fd)

    override fun localNetworks(ipv6: Boolean): Array<String> {
        val lp: LinkProperties = network?.let { cm.getLinkProperties(it) } ?: return emptyArray()
        return lp.linkAddresses.mapNotNull { la ->
            val a = la.address
            if ((a is Inet6Address) != ipv6 || a.isLinkLocalAddress || a.isLoopbackAddress) return@mapNotNull null
            val bits = a.address.size * 8
            val n = BigInteger(1, a.address).shiftRight(bits - la.prefixLength).shiftLeft(bits - la.prefixLength)
            val raw = n.toByteArray().takeLast(a.address.size).toByteArray().let { ByteArray(a.address.size - it.size) + it }
            "${InetAddress.getByAddress(raw).hostAddress}/${la.prefixLength}"
        }.toTypedArray()
    }

    override fun onEvent(name: String, info: String, error: Boolean, fatal: Boolean) {
        VpnState.log("event $name${if (info.isNotEmpty()) " $info" else ""}")
        // A stop sent before the core was ready is dropped by it: repeat it.
        if (userStop) engine?.stop()
        when (name) {
            "CONNECTED" -> {
                val i = engine?.info() ?: emptyMap()
                VpnState.update {
                    it.copy(phase = VpnState.Phase.CONNECTED, detail = "", error = "", need = VpnState.Need.NONE,
                        since = System.currentTimeMillis(), info = i, url = "")
                }
                profile?.let { foreground(it.name, getString(R.string.state_connected)) }
            }
            "RECONNECTING" -> phase(VpnState.Phase.RECONNECTING, "Reconnecting")
            "PAUSE" -> phase(VpnState.Phase.PAUSED, "Waiting for a network")
            "RESUME" -> phase(VpnState.Phase.RECONNECTING, "Reconnecting")
            "RESOLVE" -> detail("Looking up the server")
            "WAIT" -> detail("Waiting for the server")
            "CONNECTING" -> detail("Connecting")
            "GET_CONFIG" -> detail("Getting settings")
            "ASSIGN_IP" -> detail("Getting an address")
            "ADD_ROUTES" -> detail("Adding routes")
            "AUTH_FAILED" -> {
                authFailed = true
                lastError = getString(R.string.err_auth)
            }
            "DYNAMIC_CHALLENGE" -> challengeCookie = info
            "INFO" -> if (info.startsWith("OPEN_URL:") || info.startsWith("WEB_AUTH:")) {
                val url = info.substringAfter("OPEN_URL:").let { if (info.startsWith("WEB_AUTH:")) it.substringAfter("WEB_AUTH:").substringAfter(':') else it }
                VpnState.update { it.copy(url = url, detail = "Finish signing in, in your browser") }
                notifyUrl(url)
            }
            "AUTH_PENDING" -> detail("Waiting for sign-in approval")
            else -> if (error && fatal || name in FATAL) {
                lastError = describe(name, info)
            }
        }
    }

    override fun onLog(text: String) = VpnState.log(text)

    private fun phase(p: VpnState.Phase, d: String) {
        VpnState.update { it.copy(phase = p, detail = d) }
        profile?.let { foreground(it.name, d) }
    }

    private fun detail(d: String) {
        if (VpnState.current.phase == VpnState.Phase.CONNECTED) return
        VpnState.update { it.copy(detail = d) }
    }

    private fun describe(name: String, info: String): String {
        val base = when (name) {
            "CERT_VERIFY_FAIL" -> "The server certificate could not be verified."
            "TLS_VERSION_MIN" -> "The server's TLS version is too old."
            "CONNECTION_TIMEOUT" -> "The server did not answer."
            "TUN_SETUP_FAILED", "TUN_IFACE_CREATE" -> "Android could not start the VPN interface."
            "PROXY_NEED_CREDS" -> "The proxy needs a username and password."
            "INACTIVE_TIMEOUT" -> "Disconnected after being idle."
            "SESSION_EXPIRED" -> "The session expired."
            "CLIENT_HALT" -> "The server stopped the connection."
            "UNSUPPORTED_FEATURE" -> "This profile uses a feature tunnl does not support."
            "EPKI_ERROR", "EPKI_INVALID_ALIAS" -> "This profile needs a certificate from Android's key store, which is not supported."
            else -> name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
        }
        return if (info.isBlank()) base else "$base ($info)"
    }

    // ---- network changes: pause when offline, reconnect at once on a new network ----

    private fun watchNetwork() {
        if (callback != null) return
        network = cm.activeNetwork
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                val prev = network
                network = n
                setUnderlyingNetworks(arrayOf(n))
                val e = engine ?: return
                when {
                    VpnState.current.phase == VpnState.Phase.PAUSED -> e.resume()
                    prev != null && prev != n -> e.reconnect(0)
                }
            }

            override fun onLost(n: Network) {
                if (n != network) return
                network = null
                engine?.pause("network down")
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching { cm.registerBestMatchingNetworkCallbackCompat(req, cb) }
        callback = cb
    }

    private fun ConnectivityManager.registerBestMatchingNetworkCallbackCompat(r: NetworkRequest, cb: ConnectivityManager.NetworkCallback) {
        if (Build.VERSION.SDK_INT >= 31) registerBestMatchingNetworkCallback(r, cb, android.os.Handler(mainLooper))
        else requestNetwork(r, cb)
    }

    private fun unwatchNetwork() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }

    // ---- notifications ----

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_VPN, getString(R.string.ch_vpn), NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, getString(R.string.ch_alert), NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun foreground(title: String, text: String) {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TunnlVpnService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CH_VPN)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp())
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), stop).build())
            .build()
        // The type must match android:foregroundServiceType in the manifest (specialUse), or Android 14+ throws.
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTE_ID, n)
        } catch (e: Exception) {
            VpnState.log("notification: ${e.message}")
        }
    }

    private fun notifyError(name: String, s: VpnState.Snapshot) {
        val text = when (s.need) {
            VpnState.Need.CREDENTIALS -> s.error.ifBlank { getString(R.string.need_creds) }
            VpnState.Need.CHALLENGE -> getString(R.string.need_challenge)
            VpnState.Need.KEY_PASSWORD -> getString(R.string.need_key)
            VpnState.Need.NONE -> s.error
        }
        if (text.isBlank()) return
        val n = Notification.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(name.ifBlank { getString(R.string.app_name) })
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(ALERT_ID, n) }
    }

    private fun notifyUrl(url: String) {
        val open = PendingIntent.getActivity(
            this, 2, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(getString(R.string.sign_in_title))
            .setContentText(getString(R.string.sign_in_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(ALERT_ID, n) }
    }

    // ---- helpers ----

    private fun refreshTile() {
        runCatching { TileService.requestListeningState(this, ComponentName(this, TunnlTile::class.java)) }
    }

    private fun installed(pkg: String) = runCatching { packageManager.getApplicationInfo(pkg, 0); true }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()

    /** CRV1:<flags>:<state>:<user b64>:<text> → (text, echo). */
    private fun parseChallenge(cookie: String): Pair<String, Boolean> {
        val parts = cookie.split(':', limit = 5)
        val flags = parts.getOrNull(1).orEmpty()
        return (parts.getOrNull(4) ?: cookie) to ('E' in flags)
    }

    /** Credentials typed in the UI for one connect: passed in memory, never in an Intent. */
    object Pending {
        data class Creds(val username: String?, val password: String?, val response: String?, val cookie: String?, val keyPassword: String?)

        @Volatile private var creds: Creds? = null
        fun put(c: Creds?) { creds = c }
        fun take(): Creds? = creds.also { creds = null }
    }

    companion object {
        const val ACTION_CONNECT = "com.itsash.tunnl.CONNECT"
        const val ACTION_DISCONNECT = "com.itsash.tunnl.DISCONNECT"
        const val EXTRA_ID = "id"
        private const val CH_VPN = "vpn"
        private const val CH_ALERT = "alerts"
        private const val NOTE_ID = 1
        private const val ALERT_ID = 2
        private val FATAL = setOf(
            "CERT_VERIFY_FAIL", "TLS_VERSION_MIN", "CONNECTION_TIMEOUT", "TUN_SETUP_FAILED", "TUN_IFACE_CREATE",
            "PROXY_NEED_CREDS", "CLIENT_HALT", "UNSUPPORTED_FEATURE", "EPKI_ERROR", "EPKI_INVALID_ALIAS", "SESSION_EXPIRED",
        )

        fun connect(ctx: Context, id: String, creds: Pending.Creds?) {
            Pending.put(creds)
            ctx.startForegroundService(Intent(ctx, TunnlVpnService::class.java).setAction(ACTION_CONNECT).putExtra(EXTRA_ID, id))
        }

        fun disconnect(ctx: Context) {
            if (!VpnState.active) return
            ctx.startService(Intent(ctx, TunnlVpnService::class.java).setAction(ACTION_DISCONNECT))
        }
    }
}
