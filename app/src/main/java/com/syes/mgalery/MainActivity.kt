package com.syes.mgalery

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.syes.mgalery.core.media.LocalVaultPlayback
import com.syes.mgalery.core.media.VaultPlayback
import com.syes.mgalery.core.privacy.LocalHidePrivate
import com.syes.mgalery.core.privacy.LocalOnLeavingApp
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.navigation.VeilNavigation
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Veil gallery entry point. `FragmentActivity` because BiometricPrompt requires it. */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()

    @Inject
    lateinit var vaultPlayback: VaultPlayback

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) { settings ->
            // Not lifecycle-aware on purpose: the lock taken in onStop must reach the content
            // before the first frame after coming back.
            val lock by shellViewModel.lockState.collectAsState()
            val onLeaving = remember { { shellViewModel.lockVeil() } }
            CompositionLocalProvider(
                LocalHidePrivate provides (lock == LockState.LOCKED),
                LocalOnLeavingApp provides onLeaving,
                LocalVaultPlayback provides vaultPlayback,
            ) {
                VeilNavigation(
                    onboardingDone = settings.onboardingDone,
                    messages = shellViewModel.messages,
                )
            }
        }
    }

    /**
     * Spec §3.4: Veil relocks whenever it leaves the foreground, but not for a rotation. Veil's
     * MediaStore consent dialogs are translucent: they only pause Veil, so they never land here
     * (checked on the device in M2). If one ever did, Veil would lock — the safe failure.
     */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) shellViewModel.lockVeil()
    }
}
