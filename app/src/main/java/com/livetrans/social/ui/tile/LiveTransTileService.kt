package com.livetrans.social.ui.tile

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.livetrans.social.LiveTransApp
import com.livetrans.social.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Quick Settings tile allowing users to toggle live translation from the notification shade,
 * or jump straight to the setup checklist when Accessibility / Overlay permissions are missing.
 */
class LiveTransTileService : TileService() {

    private var listeningScope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()

        val app = applicationContext as? LiveTransApp ?: return
        listeningScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        listeningScope = scope
        scope.launch {
            app.liveSession.isLiveActive.collect {
                updateTileState()
            }
        }
    }

    override fun onStopListening() {
        listeningScope?.cancel()
        listeningScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? LiveTransApp ?: return
        val permissions = app.checkPermissionStatus()
        if (!permissions.readyForTextMode) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_REQUIRE_SETUP, true)
            }
            startActivityAndCollapseCompat(intent)
            return
        }

        app.toggleLiveTranslation()
        updateTileState()
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        val app = applicationContext as? LiveTransApp ?: return
        val permissions = app.checkPermissionStatus()
        val isLive = app.liveSession.isLiveActive.value

        tile.state = if (permissions.readyForTextMode && isLive) {
            Tile.STATE_ACTIVE
        } else {
            Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !permissions.readyForTextMode -> "Cần cấp quyền"
                isLive -> "Đang bật"
                else -> "Đang tắt"
            }
        }
        tile.updateTile()
    }

    private fun startActivityAndCollapseCompat(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_OPEN_APP,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val REQUEST_CODE_OPEN_APP = 2001

        fun requestTileRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, LiveTransTileService::class.java)
                )
            }
        }
    }
}
