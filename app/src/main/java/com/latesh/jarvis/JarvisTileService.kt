package com.latesh.jarvis

import android.content.Intent
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class JarvisTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (JarvisOverlayService.isRunning) {
            JarvisOverlayService.stop(this)
        } else if (Settings.canDrawOverlays(this)) {
            JarvisOverlayService.start(this)
        } else {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivityAndCollapse(intent)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = JarvisOverlayService.isRunning
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (active) "Jarvis ON" else "Jarvis Orb"
        tile.updateTile()
    }
}
