package com.syes.mgalery.keys

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.viewModels
import androidx.compose.ui.res.stringResource
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.R
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.designsystem.component.VeilPlaceholder
import dagger.hilt.android.AndroidEntryPoint

/**
 * "Veil Keys": a second launcher entry (own icon, label and task) that manages which
 * private tags Veil may reveal. Screenshots and the Recents preview are always blocked.
 */
@AndroidEntryPoint
class KeysActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) {
            VeilPlaceholder(
                title = stringResource(R.string.keys_app_name),
                subtitle = stringResource(R.string.placeholder_keys_subtitle),
                markRes = R.drawable.ic_keys_foreground,
            )
        }
    }
}
