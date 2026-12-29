package com.syes.mgalery.feature.viewer.video

/** What the viewer shows for the one video that owns the player. */
data class VideoPlaybackState(
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    /** 0 while unknown. */
    val durationMs: Long = 0,
    val isMuted: Boolean = false,
    val isBuffering: Boolean = false,
    val hasError: Boolean = false,
    /** The user's intent (what the centre button follows); differs from [isPlaying] while buffering. */
    val playWhenReady: Boolean = false,
    val isEnded: Boolean = false,
)

/** The centre button offers Pause while the user intends to play, even while buffering. */
fun VideoPlaybackState.showsPause(): Boolean = playWhenReady && !isEnded && !hasError

/** Facts reported by the player (or the user) that change [VideoPlaybackState]. */
sealed interface PlayerEvent {
    data class PlayingChanged(val isPlaying: Boolean) : PlayerEvent

    data class BufferingChanged(val isBuffering: Boolean) : PlayerEvent

    data class PlayWhenReadyChanged(val playWhenReady: Boolean) : PlayerEvent

    data class EndedChanged(val isEnded: Boolean) : PlayerEvent

    data class Progress(val positionMs: Long, val durationMs: Long) : PlayerEvent

    data object MuteToggled : PlayerEvent

    data object Failed : PlayerEvent

    /** The player was let go; position and mute stay so the page can resume. */
    data object Released : PlayerEvent
}

fun VideoPlaybackState.reduce(event: PlayerEvent): VideoPlaybackState = when (event) {
    is PlayerEvent.PlayingChanged ->
        copy(isPlaying = event.isPlaying, hasError = if (event.isPlaying) false else hasError)

    is PlayerEvent.BufferingChanged -> copy(isBuffering = event.isBuffering)

    is PlayerEvent.PlayWhenReadyChanged -> copy(playWhenReady = event.playWhenReady)

    is PlayerEvent.EndedChanged -> copy(isEnded = event.isEnded)

    is PlayerEvent.Progress ->
        copy(
            positionMs = event.positionMs.coerceAtLeast(0),
            durationMs = event.durationMs.coerceAtLeast(0),
        )

    PlayerEvent.MuteToggled -> copy(isMuted = !isMuted)

    PlayerEvent.Failed -> copy(isPlaying = false, isBuffering = false, hasError = true)

    PlayerEvent.Released -> copy(isPlaying = false, isBuffering = false, playWhenReady = false)
}

/** A page may show the player only if the host built it for that very media (never a stale one). */
fun pageOwnsPlayer(playerMediaId: Long, pageMediaId: Long): Boolean =
    playerMediaId != VideoSession.NO_MEDIA && playerMediaId == pageMediaId

/**
 * Whether a player may exist right now. Only the page the pager settled on counts, so pre-fetched
 * neighbours never get one; a stopped app or an engaged lock gives it up.
 */
fun shouldHoldPlayer(
    settledOnVideo: Boolean,
    started: Boolean,
    locked: Boolean,
    vaultClosed: Boolean = false,
): Boolean = settledOnVideo && started && !locked && !vaultClosed

/** Whether the player must be released now that the vault gate is [gateOpen] or closed. */
fun shouldReleaseForVaultGate(gateOpen: Boolean, playsVault: Boolean): Boolean =
    !gateOpen && playsVault

/**
 * Final gate before building a player: [hold] comes from the last composition and may be stale
 * right after ON_STOP, so the lifecycle is re-checked live ([startedNow]).
 */
fun shouldAcquirePlayer(hold: Boolean, startedNow: Boolean): Boolean = hold && startedNow

/** Where a fresh player starts: a finished (or invalid) position restarts from the beginning. */
fun resumePositionMs(savedMs: Long, durationMs: Long): Long =
    if (savedMs <= 0 || (durationMs > 0 && savedMs >= durationMs)) 0 else savedMs

/**
 * Whether a fresh player starts playing. A different video always starts; the same one (after a
 * rotation or a stop) only if it was playing, so a paused video is never started by a rebuild.
 * Under a sheet nothing starts.
 */
fun shouldAutoPlay(sameMedia: Boolean, wasPlaying: Boolean, covered: Boolean): Boolean =
    !covered && (!sameMedia || wasPlaying)

/** A video that reached its end is not "playing": rebuilding must not replay it. */
fun wantsToPlay(playWhenReady: Boolean, ended: Boolean): Boolean = playWhenReady && !ended

/**
 * Whether the video pauses when the activity pauses. A rotation pauses the activity too, but the
 * rebuilt player must carry on, so only a pause with no configuration change (the Share chooser,
 * the system delete-consent dialog) counts.
 */
fun shouldPauseOnActivityPause(changingConfigurations: Boolean): Boolean = !changingConfigurations

/**
 * The play-when-ready intent to remember when the player is let go. After a lifecycle pause the
 * player's own flag is already false, so the intent captured just before the pause wins
 * ([pausedWhilePlaying], null when no lifecycle pause happened).
 */
fun playIntentAfterRelease(pausedWhilePlaying: Boolean?, playWhenReady: Boolean): Boolean =
    pausedWhilePlaying ?: playWhenReady
