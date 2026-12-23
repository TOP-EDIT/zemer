package app.kreate.android.service.player

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.widget.Toast
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastMap
import androidx.compose.ui.util.fastMapIndexed
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import app.kreate.android.Preferences
import app.kreate.android.R
import app.kreate.android.utils.ConnectivityUtils
import app.kreate.database.models.PersistentQueue
import app.kreate.di.CacheType
import app.kreate.di.clearCachedStreamUrlOf
import it.fast4x.rimusic.Database
import it.fast4x.rimusic.enums.NotificationButtons
import it.fast4x.rimusic.enums.QueueLoopType
import it.fast4x.rimusic.service.LoginRequiredException
import it.fast4x.rimusic.service.MissingDecipherKeyException
import it.fast4x.rimusic.service.NoInternetException
import it.fast4x.rimusic.service.PlayableFormatNotFoundException
import it.fast4x.rimusic.service.UnknownException
import it.fast4x.rimusic.service.UnplayableException
import it.fast4x.rimusic.utils.isNetworkAvailable
import it.fast4x.rimusic.utils.mediaItems
import it.fast4x.rimusic.utils.playNext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.knighthat.utils.Toaster
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalAtomicApi::class)
@UnstableApi
class ExoPlayerListener(
    private val player: StatefulPlayer,
    private val mediaSession: MediaSession,
    private val waitingForNetwork: MutableStateFlow<Boolean>,
    private val sendOpenEqualizerIntent: () -> Unit,
    private val sendCloseEqualizerIntent: () -> Unit,
    private val onMediaTransition: (MediaItem?) -> Unit
): Player.Listener, KoinComponent {

    private val context: Context by inject()
    private val cache: Cache by inject( CacheType.CACHE )

    private var volumeNormalizationJob: Job = Job()
    private var errorTimestamp = 0L
    private var lastErrorMessage = ""

    var loudnessEnhancer: LoudnessEnhancer? = null
        private set

    /**
     * Requires [Preferences.ENABLE_PERSISTENT_QUEUE] to be **enabled** to work.
     */
    @AnyThread
    fun saveQueueToDatabase() {
        if( !Preferences.ENABLE_PERSISTENT_QUEUE.value ) return

        CoroutineScope( Dispatchers.Default ).launch {
            val (queue, index, playerPos) = withContext(Dispatchers.Main ) {
                // Any call related to [Player] must happen on main thread
                with( player ) {
                    Triple(currentTimeline.mediaItems, currentMediaItemIndex, currentPosition)
                }
            }
            if( queue.isEmpty() ) return@launch

            val queueItems = queue.fastMapIndexed { i, m ->
                PersistentQueue(
                    songId = m.mediaId,
                    position = if( i == index ) playerPos else null
                )
            }
            Database.asyncTransaction {
                queueTable.deleteAll()
                queue.forEach( ::insertIgnore )
                queueTable.insertIgnore( queueItems )
            }
        }
    }

    /**
     * (Re)render media control in notification area.
     */
    @AnyThread
    fun updateMediaControl( context: Context, player: Player ) {
        CoroutineScope(Dispatchers.Default ).launch {
            var firstButton: CommandButton? = null
            var secondButton: CommandButton? = null
            val buttons = mutableListOf<CommandButton>()

            NotificationButtons.entries
                .fastMap { it to PlaybackController.makeButton( context, player, it ) }
                .fastForEach { (nBtn, cmdBtn) ->
                    when (nBtn) {
                        Preferences.MEDIA_NOTIFICATION_FIRST_ICON.value -> firstButton = cmdBtn
                        Preferences.MEDIA_NOTIFICATION_SECOND_ICON.value -> secondButton = cmdBtn
                        else -> buttons.add( cmdBtn )
                    }
                }

            val layoutButton = buildList {
                firstButton?.also( ::add )
                secondButton?.also( ::add )
                addAll( buttons )
            }

            withContext( Dispatchers.Main ) {
                mediaSession.setMediaButtonPreferences( layoutButton )
            }
        }
    }

    private fun loadFromRadio( reason: Int ) {
        // Don't fetch more item if:
        // - Feature is disabled
        // - When song is repeated
        // - Start new queue
        if( !Preferences.QUEUE_AUTO_APPEND.value
            || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
        ) return

        val positionToLast = player.mediaItemCount - player.currentMediaItemIndex
        // Make sure only add when about 10 songs to the last song in queue
        // TODO: Add slider in settings to let user change number of songs
        if( positionToLast <= 10 && !player.isLoadingRadio() )
            player.startRadio()
    }

    @MainThread
    private fun traverseErrorStack( t: Throwable ): Throwable =
        when( t ) {
            is PlayableFormatNotFoundException,
            is UnplayableException,
            is LoginRequiredException,
            is NoInternetException,
            is UnknownException,
            is MissingDecipherKeyException -> t

            else -> t.cause?.let( ::traverseErrorStack ) ?: t
        }

    @MainThread
    private fun printErrorMessage( errMsg: String )  {
        // If the same error is set within 10s, it'll be ignored.
        val timeWindow = errorTimestamp + 10.seconds.inWholeMilliseconds

        if( errMsg == lastErrorMessage
            && System.currentTimeMillis() <= timeWindow
        ) return

        lastErrorMessage = errMsg
        // When field is successfully set, update timestamp.
        errorTimestamp = System.currentTimeMillis()
        // Finally, print the error if not blank
        if( errMsg.isNotBlank() )
            Toaster.e( errMsg, Toast.LENGTH_LONG )
    }

    override fun onPlayWhenReadyChanged( playWhenReady: Boolean, reason: Int ) {
        saveQueueToDatabase()
        watchLoading()
    }

    override fun onRepeatModeChanged( repeatMode: Int ) {
        updateMediaControl( context, this.player )
        Preferences.QUEUE_LOOP_TYPE.value = QueueLoopType.from( repeatMode )
    }

    override fun onMediaItemTransition( mediaItem: MediaItem?, reason: Int ) {
        if ( player.playerError != null ) player.prepare()

        watchLoading()
        loadFromRadio(reason)
        onMediaTransition( mediaItem )
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if ( reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED )
            saveQueueToDatabase()
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        updateMediaControl( context, this.player )
        if (shuffleModeEnabled) {
            val shuffledIndices = IntArray(player.mediaItemCount) { it }
            shuffledIndices.shuffle()
            shuffledIndices[shuffledIndices.indexOf(player.currentMediaItemIndex)] = shuffledIndices[0]
            shuffledIndices[0] = player.currentMediaItemIndex
            player.setShuffleOrder(DefaultShuffleOrder(shuffledIndices, System.currentTimeMillis()))
        }
    }

    //<editor-fold desc="Music+: recovery">
    private val recoveryScope = CoroutineScope( Dispatchers.Main )
    private var stuckJob: Job? = null
    private var recoverId = ""
    private var recoverCount = 0
    private var recoverAt = 0L
    private var failedInRow = 0

    /**
     * Try the current song again: with a new address, and the second time also without the part
     * that is already saved (it may belong to another format of the song).
     * @return false when it was tried twice in the last minute
     */
    @MainThread
    private fun recover( badData: Boolean ): Boolean {
        val id = player.currentMediaItem?.mediaId ?: return false
        val now = System.currentTimeMillis()
        if( id != recoverId || now - recoverAt > 60_000L ) recoverCount = 0
        if( recoverCount >= 2 ) return false
        recoverId = id
        recoverAt = now
        recoverCount++

        clearCachedStreamUrlOf( id )
        val position = player.currentPosition
        val index = player.currentMediaItemIndex
        val dropSaved = badData || recoverCount == 2
        player.stopLoading()
        recoveryScope.launch {
            if( dropSaved ) withContext( Dispatchers.IO ) {
                runCatching { cache.removeResource( id ) }
            }
            if( player.currentMediaItem?.mediaId != id ) return@launch
            player.seekTo( index, position )
            player.prepare()
        }
        return true
    }

    /** The song can't be played: go on to the next one, but not through a whole list of failures. */
    @MainThread
    private fun giveUp() {
        failedInRow++
        if( failedInRow <= 3 && player.hasNextMediaItem() ) player.playNext()
        else player.stop()
    }

    /** "Loading" with nothing arriving for 20 seconds counts as an error. */
    @MainThread
    private fun watchLoading() {
        stuckJob?.cancel()
        if( player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady ) return
        stuckJob = recoveryScope.launch {
            var had = player.totalBufferedDuration
            while( true ) {
                delay( 20.seconds )
                if( player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady ) return@launch
                val has = player.totalBufferedDuration
                if( has <= had ) break
                had = has
            }
            if( !ConnectivityUtils.isAvailable.value ) {
                waitForNetwork()
                return@launch
            }
            if( !recover( false ) ) {
                printErrorMessage( context.getString( R.string.error_unknown ) )
                giveUp()
            }
        }
    }

    @MainThread
    private fun waitForNetwork() {
        printErrorMessage( context.getString( R.string.no_connection ) )
        player.stopLoading() // idle, so the service loads it again when the network is back
        waitingForNetwork.value = true

        // The system's "network is back" can be missed (it goes out late, or the network never quite
        // left): so also try by ourselves, less and less often, as long as the customer wants it to play
        val id = player.currentMediaItem?.mediaId
        networkJob?.cancel()
        networkJob = recoveryScope.launch {
            val wait = if( System.currentTimeMillis() - networkRetryAt < 90_000L ) minOf( networkWait * 2, 30 ) else 3
            networkWait = wait
            do delay( wait.seconds ) while( !isNetworkAvailable( context ) )
            if( player.playbackState != Player.STATE_IDLE || !player.playWhenReady
                || player.currentMediaItem?.mediaId != id ) return@launch
            waitingForNetwork.value = false
            networkRetryAt = System.currentTimeMillis()
            id?.let( ::clearCachedStreamUrlOf )
            player.prepare()
        }
    }

    private var networkJob: Job? = null
    private var networkWait = 3
    private var networkRetryAt = 0L

    /** The connection failed, not the song: worth waiting for, never a reason to give the song up. */
    private fun isNetworkTrouble( error: PlaybackException ): Boolean {
        if( error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ) return true
        return generateSequence<Throwable>( error ) { it.cause }.take( 12 ).any {
            it is NoInternetException || it is java.net.UnknownHostException || it is java.net.SocketException
                || it is java.nio.channels.UnresolvedAddressException
        }
    }

    override fun onPlaybackStateChanged( playbackState: Int ) = watchLoading()

    override fun onIsPlayingChanged( isPlaying: Boolean ) {
        if( isPlaying ) failedInRow = 0
    }
    //</editor-fold>

    override fun onPlayerError( error: PlaybackException ) {
        val rootCause = traverseErrorStack( error )

        // Music+: no network -> go on by itself when it is back; anything else -> try again first
        if( isNetworkTrouble( error ) || !isNetworkAvailable( context ) || !ConnectivityUtils.isAvailable.value ) {
            waitForNetwork()
            return
        }
        if( recover( error.errorCode in 3000..3999 ) ) return

        when( rootCause ) {
            is PlayableFormatNotFoundException -> context.getString( R.string.error_couldn_t_find_a_playable_audio_format )
            is NoInternetException -> context.getString( R.string.no_connection )
            is MissingDecipherKeyException -> context.getString( R.string.error_failed_to_decipher_signature )

            else -> rootCause.message ?: context.getString( R.string.error_unknown )
        }.also( ::printErrorMessage )

        giveUp()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (
            events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED
            )
        ) {
            val isBufferingOrReady =
                player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY
            if (isBufferingOrReady && player.playWhenReady) {
                sendOpenEqualizerIntent()
            } else {
                sendCloseEqualizerIntent()
                if (!player.playWhenReady) {
                    waitingForNetwork.value = false
                }
            }
        }
    }
}