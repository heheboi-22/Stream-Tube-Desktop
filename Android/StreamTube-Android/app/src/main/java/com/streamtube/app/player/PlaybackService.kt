package com.streamtube.app.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.streamtube.app.StreamTubeActivity
import com.streamtube.app.StreamTubeApp

/**
 * Publishes the shared player as a media session: notification controls, lock screen,
 * Bluetooth buttons and Android Auto-style controllers, and background playback.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val manager = (application as StreamTubeApp).container.player
        val forwarding = QueuePlayer(manager.player, manager)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, StreamTubeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(StreamTubeActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, forwarding).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run { release() }
        session = null
        super.onDestroy()
    }
}

/** Routes next / previous from the notification to the app's own queue. */
private class QueuePlayer(player: Player, private val manager: PlayerManager) : ForwardingPlayer(player) {
    override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
        .add(Player.COMMAND_SEEK_TO_NEXT).add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        .add(Player.COMMAND_SEEK_TO_PREVIOUS).add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        .build()

    override fun isCommandAvailable(command: Int): Boolean = when (command) {
        Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
        else -> super.isCommandAvailable(command)
    }

    override fun hasNextMediaItem() = manager.state.value.hasNext
    override fun hasPreviousMediaItem() = manager.state.value.hasPrevious
    override fun seekToNext() = manager.next()
    override fun seekToNextMediaItem() = manager.next()
    override fun seekToPrevious() = manager.previous()
    override fun seekToPreviousMediaItem() = manager.previous()
}
