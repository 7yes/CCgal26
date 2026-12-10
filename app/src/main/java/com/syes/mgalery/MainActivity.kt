package com.syes.mgalery

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.ui.res.stringResource
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.designsystem.component.VeilPlaceholder
import dagger.hilt.android.AndroidEntryPoint

/** Veil gallery entry point. `FragmentActivity` because BiometricPrompt (M4) requires it. */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) {
            VeilPlaceholder(
                title = stringResource(R.string.app_name),
                subtitle = stringResource(R.string.placeholder_gallery_subtitle),
            )
        }
    }
}
