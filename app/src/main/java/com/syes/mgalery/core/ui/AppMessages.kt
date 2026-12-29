package com.syes.mgalery.core.ui

import android.content.res.Resources
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.privacy.LocalHidePrivate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Messages that outlive the screen that caused them (a sheet that closed, a lock change). */
sealed interface AppMessage {
    data object NoScreenLock : AppMessage

    data object NothingRevealed : AppMessage

    /** "Finish securing" was tapped but nothing can be deleted right now. */
    data object NothingToFinish : AppMessage

    /** A system dialog was declined. */
    data object Cancelled : AppMessage

    data class UnlockFailed(val message: String) : AppMessage

    data class HiddenByPrivateTag(val tagName: String) : AppMessage
}

@Singleton
class AppMessages @Inject constructor() {
    private val channel = Channel<AppMessage>(Channel.BUFFERED)

    /** One collector at a time: the started activity's [AppMessageHost]. */
    val messages: Flow<AppMessage> = channel.receiveAsFlow()

    fun post(message: AppMessage) {
        channel.trySend(message)
    }
}

/**
 * Whether [this] may be on screen now: a private tag's name never shows while Veil hides private
 * photos ([LocalHidePrivate]).
 */
fun AppMessage.mayShow(hidePrivate: Boolean): Boolean =
    !hidePrivate || this !is AppMessage.HiddenByPrivateTag

/**
 * Shows [messages] as snackbars; the newest replaces the one on screen. One that [mayShow] no
 * longer allows is dropped, or dismissed when the lock engages while it shows.
 */
@Composable
fun AppMessageHost(messages: Flow<AppMessage>, modifier: Modifier = Modifier) {
    val hostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val hidePrivate = LocalHidePrivate.current
    val currentHidePrivate by rememberUpdatedState(hidePrivate)
    var showing by remember { mutableStateOf<AppMessage?>(null) }
    CollectEffects(messages) { message ->
        if (!message.mayShow(currentHidePrivate)) return@CollectEffects
        val text = message.text(resources)
        hostState.currentSnackbarData?.dismiss()
        scope.launch {
            showing = message
            try {
                hostState.showSnackbar(text)
            } finally {
                if (showing === message) showing = null
            }
        }
    }
    LaunchedEffect(hidePrivate) {
        if (showing?.mayShow(hidePrivate) == false) hostState.currentSnackbarData?.dismiss()
    }
    SnackbarHost(hostState, modifier)
}

private fun AppMessage.text(resources: Resources): String = when (this) {
    AppMessage.NoScreenLock -> resources.getString(R.string.no_screen_lock)
    AppMessage.NothingRevealed -> resources.getString(R.string.message_nothing_revealed)
    AppMessage.NothingToFinish -> resources.getString(R.string.message_nothing_to_finish)
    AppMessage.Cancelled -> resources.getString(R.string.trash_cancelled)
    is AppMessage.UnlockFailed -> message
    is AppMessage.HiddenByPrivateTag -> resources.getString(R.string.message_hidden_by_tag, tagName)
}
