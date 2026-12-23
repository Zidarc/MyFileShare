package com.zidarc.myfileshare

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** The tile next to Wi-Fi and Bluetooth: puts what was copied on the phone onto the laptop's clipboard. */
class CopiedTile : TileService() {
    override fun onStartListening() {
        val computer = app.state.value?.computers?.firstOrNull()
        qsTile.state = if (computer?.connected == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        qsTile.subtitle = computer?.name ?: "No laptop yet"
        qsTile.updateTile()
    }

    override fun onTileAdded() = setDone(Step.TILE)
    override fun onTileRemoved() = setDone(Step.TILE, false)

    override fun onClick() = if (isLocked) unlockAndRun(::send) else send()

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") // the new way only exists since Android 14
    private fun send() {
        val intent = Intent(this, SendActivity::class.java).setAction(SEND_COPIED).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE)) else startActivityAndCollapse(intent)
    }
}
