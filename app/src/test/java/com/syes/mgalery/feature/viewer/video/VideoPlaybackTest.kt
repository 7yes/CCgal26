package com.syes.mgalery.feature.viewer.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPlaybackTest {

    @Test
    fun `pauses when the activity is paused for a chooser or dialog`() {
        assertTrue(shouldPauseOnActivityPause(changingConfigurations = false))
    }

    @Test
    fun `does not pause when the pause is a rotation`() {
        assertFalse(shouldPauseOnActivityPause(changingConfigurations = true))
    }

    @Test
    fun `a closed vault gate releases a vault player and nothing else`() {
        assertTrue(shouldReleaseForVaultGate(gateOpen = false, playsVault = true))
        assertFalse(shouldReleaseForVaultGate(gateOpen = false, playsVault = false))
        assertFalse(shouldReleaseForVaultGate(gateOpen = true, playsVault = true))
        assertFalse(shouldReleaseForVaultGate(gateOpen = true, playsVault = false))
    }

    @Test
    fun `no player is held for a vault video while the gate is closed`() {
        assertFalse(
            shouldHoldPlayer(
                settledOnVideo = true,
                started = true,
                locked = false,
                vaultClosed = true,
            ),
        )
        assertTrue(
            shouldHoldPlayer(
                settledOnVideo = true,
                started = true,
                locked = false,
                vaultClosed = false,
            ),
        )
    }

    @Test
    fun `a lifecycle pause remembers the intent from before it`() {
        assertTrue(playIntentAfterRelease(pausedWhilePlaying = true, playWhenReady = false))
        assertFalse(playIntentAfterRelease(pausedWhilePlaying = false, playWhenReady = false))
        assertTrue(playIntentAfterRelease(pausedWhilePlaying = null, playWhenReady = true))
        assertFalse(playIntentAfterRelease(pausedWhilePlaying = null, playWhenReady = false))
    }

    @Test
    fun `holds a player only for a settled video while started and unlocked`() {
        assertTrue(shouldHoldPlayer(settledOnVideo = true, started = true, locked = false))
    }

    @Test
    fun `no player when the page is not the settled video`() {
        assertFalse(shouldHoldPlayer(settledOnVideo = false, started = true, locked = false))
    }

    @Test
    fun `no player once the app stops`() {
        assertFalse(shouldHoldPlayer(settledOnVideo = true, started = false, locked = false))
    }

    @Test
    fun `no player while locked`() {
        assertFalse(shouldHoldPlayer(settledOnVideo = true, started = true, locked = true))
    }

    @Test
    fun `reducer tracks playing, buffering and progress`() {
        var s = VideoPlaybackState()
        s = s.reduce(PlayerEvent.PlayingChanged(true))
        s = s.reduce(PlayerEvent.BufferingChanged(true))
        s = s.reduce(PlayerEvent.Progress(positionMs = 1_500, durationMs = 9_000))
        assertTrue(s.isPlaying)
        assertTrue(s.isBuffering)
        assertEquals(1_500L, s.positionMs)
        assertEquals(9_000L, s.durationMs)
    }

    @Test
    fun `negative or unknown duration is kept as zero and position is clamped`() {
        val s = VideoPlaybackState().reduce(PlayerEvent.Progress(positionMs = -4, durationMs = -1))
        assertEquals(0L, s.positionMs)
        assertEquals(0L, s.durationMs)
    }

    @Test
    fun `mute toggles and survives other events`() {
        var s = VideoPlaybackState().reduce(PlayerEvent.MuteToggled)
        assertTrue(s.isMuted)
        s = s.reduce(PlayerEvent.PlayingChanged(true))
        assertTrue(s.isMuted)
        assertFalse(s.reduce(PlayerEvent.MuteToggled).isMuted)
    }

    @Test
    fun `error stops playback and a later play clears it`() {
        var s = VideoPlaybackState(isPlaying = true, isBuffering = true)
        s = s.reduce(PlayerEvent.Failed)
        assertTrue(s.hasError)
        assertFalse(s.isPlaying)
        assertFalse(s.isBuffering)
        s = s.reduce(PlayerEvent.PlayingChanged(true))
        assertFalse(s.hasError)
    }

    @Test
    fun `released keeps position and mute but stops playing`() {
        val s = VideoPlaybackState(
            isPlaying = true,
            positionMs = 700,
            durationMs = 5_000,
            isMuted = true,
        )
            .reduce(PlayerEvent.Released)
        assertFalse(s.isPlaying)
        assertFalse(s.isBuffering)
        assertEquals(700L, s.positionMs)
        assertTrue(s.isMuted)
    }

    @Test
    fun `resume position restarts from zero when the video had ended`() {
        assertEquals(0L, resumePositionMs(savedMs = 5_000, durationMs = 5_000))
        assertEquals(0L, resumePositionMs(savedMs = -3, durationMs = 5_000))
        assertEquals(2_000L, resumePositionMs(savedMs = 2_000, durationMs = 5_000))
        assertEquals(2_000L, resumePositionMs(savedMs = 2_000, durationMs = 0))
    }

    @Test
    fun `no error by default`() {
        assertFalse(VideoPlaybackState().hasError)
    }

    @Test
    fun `a new video autoplays`() {
        assertTrue(shouldAutoPlay(sameMedia = false, wasPlaying = false, covered = false))
    }

    @Test
    fun `the same video resumes playing only if it was playing`() {
        assertTrue(shouldAutoPlay(sameMedia = true, wasPlaying = true, covered = false))
        assertFalse(shouldAutoPlay(sameMedia = true, wasPlaying = false, covered = false))
    }

    @Test
    fun `nothing autoplays under a sheet`() {
        assertFalse(shouldAutoPlay(sameMedia = false, wasPlaying = true, covered = true))
        assertFalse(shouldAutoPlay(sameMedia = true, wasPlaying = true, covered = true))
    }

    @Test
    fun `a finished video does not count as playing`() {
        assertFalse(wantsToPlay(playWhenReady = true, ended = true))
        assertTrue(wantsToPlay(playWhenReady = true, ended = false))
        assertFalse(wantsToPlay(playWhenReady = false, ended = false))
    }

    @Test
    fun `reducer tracks play-when-ready and ended`() {
        var s = VideoPlaybackState()
        s = s.reduce(PlayerEvent.PlayWhenReadyChanged(true))
        assertTrue(s.playWhenReady)
        s = s.reduce(PlayerEvent.EndedChanged(true))
        assertTrue(s.isEnded)
        s = s.reduce(PlayerEvent.Released)
        assertFalse(s.playWhenReady)
    }

    @Test
    fun `centre button shows pause while buffering with play-when-ready`() {
        val buffering =
            VideoPlaybackState(playWhenReady = true, isPlaying = false, isBuffering = true)
        assertTrue(buffering.showsPause())
        assertFalse(buffering.copy(playWhenReady = false).showsPause())
        assertTrue(VideoPlaybackState(playWhenReady = true, isPlaying = true).showsPause())
    }

    @Test
    fun `centre button shows play when ended or failed`() {
        assertFalse(VideoPlaybackState(playWhenReady = true, isEnded = true).showsPause())
        assertFalse(VideoPlaybackState(playWhenReady = true, hasError = true).showsPause())
    }

    @Test
    fun `a paused same video is not restarted, a playing one is (intent semantics)`() {
        val intent = wantsToPlay(playWhenReady = false, ended = false)
        assertFalse(shouldAutoPlay(sameMedia = true, wasPlaying = intent, covered = false))
        val ended = wantsToPlay(playWhenReady = true, ended = true)
        assertFalse(shouldAutoPlay(sameMedia = true, wasPlaying = ended, covered = false))
    }

    @Test
    fun `switching media resets position and playing at once`() {
        val s = VideoSession(mediaId = 1, positionMs = 4_000, isMuted = true, wasPlaying = true)
        assertTrue(s.switchTo(1))
        assertEquals(4_000L, s.positionMs)
        assertTrue(s.wasPlaying)
        assertFalse(s.switchTo(2))
        assertEquals(2L, s.mediaId)
        assertEquals(0L, s.positionMs)
        assertFalse(s.wasPlaying)
        assertTrue(s.isMuted)
    }

    @Test
    fun `a page only gets the player that belongs to its media`() {
        assertTrue(pageOwnsPlayer(playerMediaId = 5, pageMediaId = 5))
        assertFalse(pageOwnsPlayer(playerMediaId = 4, pageMediaId = 5))
        assertFalse(pageOwnsPlayer(VideoSession.NO_MEDIA, VideoSession.NO_MEDIA))
    }

    @Test
    fun `acquire needs the hold and a live started lifecycle`() {
        assertTrue(shouldAcquirePlayer(hold = true, startedNow = true))
        // Stale hold: ON_STOP already released but recomposition has not cleared hold yet.
        assertFalse(shouldAcquirePlayer(hold = true, startedNow = false))
        assertFalse(shouldAcquirePlayer(hold = false, startedNow = true))
    }

    @Test
    fun `a mid-swipe page never holds a player, only the settled video does`() {
        // The pager reports settledOnVideo only for the page it stopped on, so A -> B -> C in one
        // fling leaves just C with a player.
        assertFalse(shouldHoldPlayer(settledOnVideo = false, started = true, locked = false))
        assertTrue(shouldHoldPlayer(settledOnVideo = true, started = true, locked = false))
    }
}
