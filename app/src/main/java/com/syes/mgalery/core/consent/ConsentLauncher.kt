package com.syes.mgalery.core.consent

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.syes.mgalery.data.trash.PendingIntentConsentRequest
import com.syes.mgalery.domain.model.ConsentRequest

/**
 * Launches MediaStore consent requests (trash / restore / delete) and reports whether they were
 * approved. With MANAGE_MEDIA the system approves without showing anything. The result reaches the
 * new callback after a rotation, so keep the in-flight request in the ViewModel.
 */
@Composable
fun rememberConsentLauncher(onResult: (granted: Boolean) -> Unit): (ConsentRequest) -> Unit {
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result -> currentOnResult(result.resultCode == Activity.RESULT_OK) }
    return remember(launcher) {
        { request ->
            // Every ConsentRequest in the app comes from :data's MediaStore factory.
            val sender = (request as PendingIntentConsentRequest).pendingIntent.intentSender
            launcher.launch(IntentSenderRequest.Builder(sender).build())
        }
    }
}
