package com.syes.mgalery.keys

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.R
import com.syes.mgalery.core.media.LocalVaultPlayback
import com.syes.mgalery.core.media.VaultPlayback
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.privacy.LocalHidePrivate
import com.syes.mgalery.core.privacy.rememberUnlockPrompt
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.keys.gate.KeysGateContract.Effect
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.keys.gate.KeysGateScreen
import com.syes.mgalery.keys.gate.KeysGateViewModel
import com.syes.mgalery.navigation.KeysNavigation
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * "Veil Keys": a second launcher entry (own icon, label and task) that manages which private tags
 * Veil may reveal (spec §3.5). BiometricPrompt on every start, relock on every stop.
 */
@AndroidEntryPoint
class KeysActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()
    private val gateViewModel: KeysGateViewModel by viewModels()

    @Inject
    lateinit var vaultPlayback: VaultPlayback

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) gateViewModel.onIntent(Intent.Recreated)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) {
            CompositionLocalProvider(
                LocalHidePrivate provides false,
                LocalVaultPlayback provides vaultPlayback,
            ) {
                KeysRoot(gateViewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        gateViewModel.onIntent(Intent.Started)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) gateViewModel.onIntent(Intent.Stopped)
    }
}

@Composable
private fun KeysRoot(viewModel: KeysGateViewModel) {
    // Not lifecycle-aware on purpose: the relock taken in onStop must reach the content before
    // the first frame after coming back.
    val state by viewModel.state.collectAsState()
    val unlock = rememberUnlockPrompt(stringResource(R.string.keys_unlock_title)) { result ->
        viewModel.onIntent(Intent.UnlockFinished(result))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.RequestUnlock -> unlock()
        }
    }
    if (state.gate == Gate.UNLOCKED) {
        // A new key per unlock: state saved before a process death (back stack, tab, dialog
        // text) is never restored into a later unlock. A rotation keeps the key, so it restores.
        key(state.session) { KeysNavigation() }
    } else {
        KeysGateScreen(state = state, onIntent = viewModel::onIntent)
    }
}
