package com.syes.mgalery.feature.viewer.video

import android.content.Context
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import com.syes.mgalery.core.image.isVaultUri
import com.syes.mgalery.core.media.LocalVaultPlayback
import com.syes.mgalery.core.media.VaultPlayback
import com.syes.mgalery.core.media.vaultMediaSourceFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val PROGRESS_INTERVAL_MS = 250L
private const val TAG = "VideoPlayer"

/** Stands in for the vault gate when none is provided (plain videos only care that it is not closed). */
private val GateAlwaysOpen: StateFlow<Boolean> = MutableStateFlow(true)

/**
 * What survives rotation for the viewer's one player: where the last video stopped and whether the
 * user muted. Lives in saved state (not a ViewModel) so it dies with the viewer session.
 */
internal class VideoSession(
    var mediaId: Long = NO_MEDIA,
    var positionMs: Long = 0,
    var isMuted: Boolean = false,
    /** The player's play-when-ready intent (not isPlaying); a paused video stays paused. */
    var wasPlaying: Boolean = false,
) {
    /** Set by the live host: refreshes [positionMs]/[wasPlaying] from its player at save time. */
    var sync: (() -> Unit)? = null

    /**
     * Points the session at [id]. Returns true if it already was that media; otherwise the resume
     * position and playing flag are reset at once.
     */
    fun switchTo(id: Long): Boolean {
        if (mediaId == id) return true
        mediaId = id
        positionMs = 0
        wasPlaying = false
        return false
    }

    companion object {
        const val NO_MEDIA = -1L

        val Saver: Saver<VideoSession, Any> = listSaver(
            save = {
                it.sync?.invoke()
                listOf(it.mediaId, it.positionMs, it.isMuted, it.wasPlaying)
            },
            restore = {
                VideoSession(it[0] as Long, it[1] as Long, it[2] as Boolean, it[3] as Boolean)
            },
        )
    }
}

/**
 * Owns at most one [ExoPlayer] for the whole pager. Created by [rememberVideoPlayerHost]; the
 * composable decides when a player may exist, this class only builds and tears it down.
 */
@Stable
class VideoPlayerHost internal constructor(
    private val session: VideoSession,
    private val vault: VaultPlayback? = null,
) {
    /** The live player, null whenever no video page is settled (or the app is stopped/locked). */
    var player: Player? by mutableStateOf(null)
        private set

    /** The media id [player] was built for; pages must only show it when this is their own id. */
    var playerMediaId: Long by mutableStateOf(VideoSession.NO_MEDIA)
        private set

    var state: VideoPlaybackState by mutableStateOf(VideoPlaybackState(isMuted = session.isMuted))
        private set

    /** Only flips when the error flag does, so readers outside the controls skip progress ticks. */
    val hasError: Boolean by derivedStateOf { state.hasError }

    /** Latest "a sheet covers the viewer" flag, kept current by [rememberVideoPlayerHost]. */
    internal var covered: Boolean = false

    private var exo: ExoPlayer? = null
    private var currentId: Long = VideoSession.NO_MEDIA
    private var currentUri: String? = null
    private var currentMimeType: String? = null
    private var appContext: Context? = null

    /**
     * The play intent captured when the activity paused (null otherwise): pausing clears the
     * player's own flag, and the stop that may follow must still save "was playing".
     */
    private var pausedWhilePlaying: Boolean? = null

    init {
        session.sync = ::snapshotSession
    }

    /** The player for [mediaId] if (and only if) the host currently holds one for it. */
    fun playerFor(mediaId: Long): Player? =
        if (pageOwnsPlayer(playerMediaId, mediaId)) player else null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) =
            dispatch(PlayerEvent.PlayingChanged(isPlaying))

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            dispatch(PlayerEvent.PlayWhenReadyChanged(playWhenReady))
            snapshotSession()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            dispatch(PlayerEvent.BufferingChanged(playbackState == Player.STATE_BUFFERING))
            dispatch(PlayerEvent.EndedChanged(playbackState == Player.STATE_ENDED))
            refreshProgress()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = refreshProgress()

        override fun onPlayerError(error: PlaybackException) {
            // The screen only says "can't play"; the code and cause are what tells a bad file from a
            // codec that failed.
            Log.w(TAG, "Playback failed: ${error.errorCodeName}", error)
            dispatch(PlayerEvent.Failed)
        }
    }

    /** The activity paused (chooser, consent dialog): stop playing but remember the intent. */
    internal fun pauseForActivityPause() {
        val current = exo ?: return
        if (pausedWhilePlaying == null) {
            pausedWhilePlaying = wantsToPlay(
                current.playWhenReady,
                ended = current.playbackState == Player.STATE_ENDED,
            )
        }
        current.pause()
    }

    /** The activity came back without stopping: from here the player's own state is the truth. */
    internal fun onActivityResumed() {
        pausedWhilePlaying = null
        snapshotSession()
    }

    fun play() {
        pausedWhilePlaying = null
        exo?.let {
            // Replay from the start once the video has ended.
            if (it.playbackState == Player.STATE_ENDED) it.seekTo(0)
            it.play()
        }
    }

    fun pause() {
        exo?.pause()
    }

    fun seekTo(positionMs: Long) {
        exo?.seekTo(positionMs.coerceAtLeast(0))
        refreshProgress()
    }

    fun toggleMute() {
        session.isMuted = !session.isMuted
        exo?.volume = if (session.isMuted) 0f else 1f
        dispatch(PlayerEvent.MuteToggled)
    }

    /** Rebuilds the player for the same media after an error, resuming and playing. */
    fun retry() {
        val context = appContext ?: return
        val uri = currentUri ?: return
        if (exo == null || currentId == VideoSession.NO_MEDIA) return
        val id = currentId
        release()
        session.mediaId = id
        session.wasPlaying = true
        acquire(context, id, uri, covered = covered, mimeType = currentMimeType)
    }

    /** Releases a vault player the moment the vault gate closes (a no-op for plain videos). */
    internal suspend fun watchVaultGate() {
        val gate = vault?.isOpen ?: return
        gate.collect { open ->
            if (shouldReleaseForVaultGate(
                    open,
                    playsVault = currentUri?.let(::isVaultUri) == true,
                )
            ) {
                release()
            }
        }
    }

    @OptIn(markerClass = [UnstableApi::class])
    internal fun acquire(
        context: Context,
        mediaId: Long,
        uri: String,
        covered: Boolean,
        mimeType: String? = null,
    ) {
        if (exo != null && currentId == mediaId) return
        release()
        pausedWhilePlaying = null
        val sameMedia = session.switchTo(mediaId)
        val resume = session.positionMs
        val autoPlay = shouldAutoPlay(sameMedia, session.wasPlaying, covered)
        currentId = mediaId
        currentUri = uri
        currentMimeType = mimeType
        appContext = context.applicationContext
        state = VideoPlaybackState(
            isMuted = session.isMuted,
            positionMs = resume,
            playWhenReady = autoPlay,
        )
        val audio = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setUsage(C.USAGE_MEDIA)
            .build()
        // Fallback: when the first decoder of a type fails to start, try the next one (some devices
        // have a broken hardware decoder next to a working software one).
        val renderers = DefaultRenderersFactory(context.applicationContext)
            .setEnableDecoderFallback(true)
        val builder = ExoPlayer.Builder(context.applicationContext, renderers)
            .setAudioAttributes(audio, true)
            .setHandleAudioBecomingNoisy(true)
        // Vault videos stream through the decrypting data source (no temp file, no proxy).
        if (vault != null && isVaultUri(uri)) {
            builder.setMediaSourceFactory(
                vaultMediaSourceFactory(context.applicationContext, vault.reader),
            )
        }
        val created = builder.build()
        created.addListener(listener)
        created.repeatMode = Player.REPEAT_MODE_OFF
        created.volume = if (session.isMuted) 0f else 1f
        created.setMediaItem(videoMediaItem(uri, mimeType), resumePositionMs(resume, 0))
        created.prepare()
        created.playWhenReady = autoPlay
        session.wasPlaying = autoPlay
        exo = created
        playerMediaId = mediaId
        player = created
    }

    internal fun release() {
        val current = exo ?: return
        refreshProgress()
        session.wasPlaying = currentPlayIntent(current)
        pausedWhilePlaying = null
        // Stop exposing the player before it is released, so no page draws a dead one.
        exo = null
        player = null
        playerMediaId = VideoSession.NO_MEDIA
        current.removeListener(listener)
        current.release()
        dispatch(PlayerEvent.Released)
    }

    /** Writes the live player's position and intent into the session (no state changes). */
    private fun snapshotSession() {
        val current = exo ?: return
        val duration = current.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        session.positionMs = resumePositionMs(current.currentPosition, duration)
        session.wasPlaying = currentPlayIntent(current)
    }

    private fun currentPlayIntent(current: ExoPlayer): Boolean = playIntentAfterRelease(
        pausedWhilePlaying,
        wantsToPlay(
            current.playWhenReady,
            ended = current.playbackState == Player.STATE_ENDED,
        ),
    )

    internal fun refreshProgress() {
        val current = exo ?: return
        snapshotSession()
        val duration = current.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        dispatch(PlayerEvent.Progress(current.currentPosition, duration))
    }

    internal suspend fun trackProgress() {
        while (true) {
            if (exo?.isPlaying == true) refreshProgress()
            delay(PROGRESS_INTERVAL_MS)
        }
    }

    private fun dispatch(event: PlayerEvent) {
        state = state.reduce(event)
    }
}

/** The item the player loads for [uri]. */
internal fun videoMediaItem(uri: String, mimeType: String?): MediaItem = if (isVaultUri(uri)) {
    // The vault uri has no extension: the mime type tells Media3 what it is.
    MediaItem.Builder().setUri(uri.toUri()).setMimeType(mimeType).build()
} else {
    MediaItem.fromUri(uri.toUri())
}

/** The viewer's saved [VideoSession]; call it above any list-dependent block so it survives it. */
@Composable
internal fun rememberVideoSession(): VideoSession =
    rememberSaveable(saver = VideoSession.Saver) { VideoSession() }

/**
 * The single entry point for the pager. Pass the settled page's media when (and only when) it is a
 * video; pass null for pictures and while the pager is still scrolling, so neighbours pre-fetched
 * by the pager never get a player.
 *
 * @param settledVideoId id of the video the pager settled on, or null.
 * @param settledVideoUri content:// uri of that video.
 * @param locked true while the Veil lock is engaged (e.g. `hidePrivate` for a private item); the
 * player is released and nothing plays until it clears.
 * @param settledVideoMimeType MIME type of that video; vault uris carry no extension, so it is
 * what tells Media3 which extractor to use.
 * @param covered true while a sheet (Details, Tags) is open over the viewer: the player pauses and
 * does not start until the user plays it.
 */
@Composable
internal fun rememberVideoPlayerHost(
    session: VideoSession,
    settledVideoId: Long?,
    settledVideoUri: String?,
    settledVideoMimeType: String? = null,
    locked: Boolean = false,
    covered: Boolean = false,
): VideoPlayerHost {
    val context = LocalContext.current
    val vault = LocalVaultPlayback.current
    val host = remember(session, vault) { VideoPlayerHost(session, vault) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val gateOpen by (vault?.isOpen ?: GateAlwaysOpen).collectAsState()
    val hold = shouldHoldPlayer(
        settledOnVideo = settledVideoId != null && settledVideoUri != null,
        started = lifecycleState.isAtLeast(Lifecycle.State.STARTED),
        locked = locked,
        vaultClosed = !gateOpen && settledVideoUri != null && isVaultUri(settledVideoUri),
    )

    // Release synchronously on stop (state captured first), without waiting for a recomposition.
    // A pause that isn't a rotation (Share chooser, delete-consent dialog) only stops playback.
    val activity = LocalActivity.current
    DisposableEffect(lifecycle, host, activity) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE ->
                    if (shouldPauseOnActivityPause(activity?.isChangingConfigurations == true)) {
                        host.pauseForActivityPause()
                    }

                Lifecycle.Event.ON_RESUME -> host.onActivityResumed()

                Lifecycle.Event.ON_STOP -> host.release()

                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val currentCovered by rememberUpdatedState(covered)
    SideEffect { host.covered = covered }
    DisposableEffect(host, hold, settledVideoId, settledVideoUri) {
        // `hold` can be stale right after ON_STOP; re-check the live lifecycle before building.
        val startedNow = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (shouldAcquirePlayer(hold, startedNow) && settledVideoId != null &&
            settledVideoUri != null
        ) {
            host.acquire(
                context,
                settledVideoId,
                settledVideoUri,
                currentCovered,
                settledVideoMimeType,
            )
        }
        onDispose { host.release() }
    }
    LaunchedEffect(host, covered) { if (covered) host.pause() }
    LaunchedEffect(host) { host.trackProgress() }
    // A lock that does not recompose the viewer must still stop a vault stream at once.
    LaunchedEffect(host) { host.watchVaultGate() }
    return host
}
