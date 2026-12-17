package com.itsash.tunnl

import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: connect the last profile or disconnect, without opening the app. */
class TunnlTile : TileService() {

    private val listener: (VpnState.Snapshot) -> Unit = { render(it) }

    override fun onStartListening() {
        VpnState.listen(listener)
    }

    override fun onStopListening() {
        VpnState.unlisten(listener)
    }

    override fun onClick() {
        if (VpnState.active) {
            TunnlVpnService.disconnect(this)
            return
        }
        val store = Store(this)
        val id = store.lastId()
        val p = id?.let { store.profile(it) }
        // No profile, no VPN permission yet, or credentials needed: open the app.
        if (p == null || VpnService.prepare(this) != null || (!p.autologin && store.password(p.id) == null) ||
            (p.keyPassword && store.keyPassword(p.id) == null)
        ) {
            openApp()
            return
        }
        TunnlVpnService.connect(this, p.id, null)
    }

    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                android.app.PendingIntent.getActivity(this, 0, i, android.app.PendingIntent.FLAG_IMMUTABLE),
            )
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
        }
    }

    private fun render(s: VpnState.Snapshot) {
        val t = qsTile ?: return
        t.state = when (s.phase) {
            VpnState.Phase.CONNECTED -> Tile.STATE_ACTIVE
            VpnState.Phase.DISCONNECTED, VpnState.Phase.ERROR -> Tile.STATE_INACTIVE
            else -> Tile.STATE_ACTIVE
        }
        t.label = getString(R.string.app_name)
        t.subtitle = when (s.phase) {
            VpnState.Phase.CONNECTED -> s.profileName
            VpnState.Phase.DISCONNECTED, VpnState.Phase.ERROR -> getString(R.string.state_off)
            else -> getString(R.string.state_connecting)
        }
        t.updateTile()
    }
}
