package id.framegen.app

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Tile Quick Settings: buka game dulu, tarik panel, ketuk "Framegen". */
class FrameGenTileService : TileService() {

    override fun onStartListening() = refresh()

    private fun refresh() {
        val t = qsTile ?: return
        t.state = if (FrameGenService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = getString(R.string.tile_label)
        t.updateTile()
    }

    override fun onClick() {
        if (FrameGenService.running) {
            startService(Intent(this, FrameGenService::class.java).setAction(FrameGenService.ACTION_STOP))
            refresh()
            return
        }
        val i = Intent(this, CaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        startActivityAndCollapse(pi)
    }
}
