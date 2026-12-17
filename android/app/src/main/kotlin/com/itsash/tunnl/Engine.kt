package com.itsash.tunnl

/**
 * The OpenVPN 3 core (libtunnl.so). One [Engine] is one VPN session.
 * [connect] blocks its thread until the session ends; the other calls may come from any thread.
 */
class Engine(host: Host) {

    /** Callbacks from the core, all on the thread that runs [connect]. */
    interface Host {
        fun protect(fd: Int): Boolean
        /** Lines: `addr|route|exclude <ip> <prefix> <v6>`, `dns <ip>`, `domain <d>`, `mtu <n>`, `session <name>`, `remote <ip> <v6>`, `proxy <host> <port>`. Returns a detached tun fd or -1. */
        fun establish(config: String): Int
        fun localNetworks(ipv6: Boolean): Array<String>
        fun onEvent(name: String, info: String, error: Boolean, fatal: Boolean)
        fun onLog(text: String)
    }

    private var handle = nativeCreate(host)

    /** Runs the session. Returns "" on a normal end or an error message. */
    fun connect(profile: String, options: Map<String, String>): String {
        val opts = options.flatMap { listOf(it.key, it.value) }.toTypedArray()
        return nativeConnect(handle, profile, opts)
    }

    // Control calls may race with destroy() from the engine thread: all go through the lock.
    @Synchronized fun stop() { if (handle != 0L) nativeStop(handle) }
    @Synchronized fun pause(reason: String) { if (handle != 0L) nativePause(handle, reason) }
    @Synchronized fun resume() { if (handle != 0L) nativeResume(handle) }
    @Synchronized fun reconnect(seconds: Int) { if (handle != 0L) nativeReconnect(handle, seconds) }

    /** [bytesIn, bytesOut, packetsIn, packetsOut, msSinceLastPacket or -1]. */
    @Synchronized fun stats(): LongArray? = if (handle != 0L) nativeStats(handle) else null
    @Synchronized fun info(): Map<String, String> = if (handle != 0L) parseKv(nativeInfo(handle)) else emptyMap()

    @Synchronized fun destroy() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
    }

    companion object {
        init {
            System.loadLibrary("tunnl")
        }

        /** Parses a profile without connecting. Keys: see `eval_to_text` in tunnl_jni.cpp. */
        fun eval(profile: String): Map<String, String> = parseKv(nativeEval(profile))

        fun version(): String = nativeVersion()

        fun parseKv(text: String): Map<String, String> =
            text.lineSequence().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

        @JvmStatic private external fun nativeEval(profile: String): String
        @JvmStatic private external fun nativeVersion(): String
        @JvmStatic private external fun nativeCreate(host: Host): Long
        @JvmStatic private external fun nativeDestroy(h: Long)
        @JvmStatic private external fun nativeConnect(h: Long, profile: String, opts: Array<String>): String
        @JvmStatic private external fun nativeStop(h: Long)
        @JvmStatic private external fun nativePause(h: Long, reason: String)
        @JvmStatic private external fun nativeResume(h: Long)
        @JvmStatic private external fun nativeReconnect(h: Long, seconds: Int)
        @JvmStatic private external fun nativeStats(h: Long): LongArray
        @JvmStatic private external fun nativeInfo(h: Long): String
    }
}
