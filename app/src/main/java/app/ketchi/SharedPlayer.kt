package app.ketchi

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * What the on-screen controls talk to. Everything the viewer does here is reported through
 * [onUserAction]; changes that come from the partner go straight to the real player, so they
 * are never echoed back.
 */
@UnstableApi
class SharedPlayer(player: Player, private val onUserAction: () -> Unit) : ForwardingPlayer(player) {
    private inline fun shared(action: () -> Unit) {
        action()
        onUserAction()
    }

    override fun play() = shared { super.play() }
    override fun pause() = shared { super.pause() }
    override fun setPlayWhenReady(playWhenReady: Boolean) = shared { super.setPlayWhenReady(playWhenReady) }
    override fun seekTo(positionMs: Long) = shared { super.seekTo(positionMs) }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = shared { super.seekTo(mediaItemIndex, positionMs) }
    override fun seekToDefaultPosition() = shared { super.seekToDefaultPosition() }
    override fun seekToDefaultPosition(mediaItemIndex: Int) = shared { super.seekToDefaultPosition(mediaItemIndex) }
    override fun seekBack() = shared { super.seekBack() }
    override fun seekForward() = shared { super.seekForward() }

    // Speed belongs to the drift correction, so hide it from the controls.
    override fun isCommandAvailable(command: Int) =
        command != Player.COMMAND_SET_SPEED_AND_PITCH && super.isCommandAvailable(command)

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon().remove(Player.COMMAND_SET_SPEED_AND_PITCH).build()
}
