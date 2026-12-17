package com.itsash.tunnl

import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque

/**
 * Process-wide VPN status, read by the UI channel, the notification and the tile.
 * Writers: [TunnlVpnService] only. Listeners are called on the main thread.
 */
object VpnState {
    enum class Phase { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, PAUSED, DISCONNECTING, ERROR }

    /** What the UI must ask the user for before the next connect. */
    enum class Need { NONE, CREDENTIALS, CHALLENGE, KEY_PASSWORD }

    data class Snapshot(
        val phase: Phase = Phase.DISCONNECTED,
        val profileId: String? = null,
        val profileName: String = "",
        val detail: String = "",
        val error: String = "",
        val need: Need = Need.NONE,
        val challenge: String = "",
        val challengeEcho: Boolean = false,
        val challengeCookie: String = "",
        val url: String = "",
        val since: Long = 0,
        val info: Map<String, String> = emptyMap(),
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "phase" to phase.name.lowercase(), "profileId" to profileId, "profileName" to profileName,
            "detail" to detail, "error" to error, "need" to need.name.lowercase(), "challenge" to challenge,
            "challengeEcho" to challengeEcho, "url" to url, "since" to since, "info" to info,
        )
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(Snapshot) -> Unit>()

    /** The running session, for live byte counters. Set by the service. */
    @Volatile var engine: Engine? = null

    @Volatile var current = Snapshot()
        private set

    val active get() = current.phase !in setOf(Phase.DISCONNECTED, Phase.ERROR)

    fun update(f: (Snapshot) -> Snapshot) {
        synchronized(this) { current = f(current) }
        val s = current
        main.post { listeners.toList().forEach { it(s) } }
    }

    fun listen(l: (Snapshot) -> Unit) {
        main.post { listeners += l; l(current) }
    }

    fun unlisten(l: (Snapshot) -> Unit) {
        main.post { listeners -= l }
    }

    // ---- log ring buffer (last 400 lines, in memory only) ----

    private val log = ArrayDeque<String>()

    fun log(line: String) = synchronized(log) {
        line.trimEnd().lineSequence().forEach { l ->
            if (log.size >= 400) log.removeFirst()
            log.addLast(l)
        }
    }

    fun logLines(): List<String> = synchronized(log) { log.toList() }

    fun clearLog() = synchronized(log) { log.clear() }
}
