package com.syes.mgalery.keys

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.R
import com.syes.mgalery.keys.browse.PrivateBrowserRoute
import com.syes.mgalery.keys.manage.PrivateTagsRoute
import com.syes.mgalery.keys.reveal.RevealRoute

private enum class KeysTab(val icon: ImageVector, @StringRes val label: Int) {
    SHOW(Icons.Outlined.Visibility, R.string.keys_tab_show),
    BROWSE(Icons.Outlined.PhotoLibrary, R.string.keys_tab_browse),
    MANAGE(Icons.Outlined.LocalOffer, R.string.keys_tab_manage),
}

/** Spec §6.2 KeysHome { Show in Veil | Browse private | Manage private tags }. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeysHome(onOpenPhoto: (tagId: Long?, mediaId: Long) -> Unit, modifier: Modifier = Modifier) {
    var tab by rememberSaveable { mutableStateOf(KeysTab.SHOW) }
    val tabStates = rememberSaveableStateHolder()
    Scaffold(
        modifier = modifier,
        topBar = { TopAppBar(title = { Text(stringResource(tab.label)) }) },
        bottomBar = {
            NavigationBar {
                KeysTab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = { Icon(entry.icon, contentDescription = null) },
                        label = { Text(stringResource(entry.label)) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            tabStates.SaveableStateProvider(tab) {
                when (tab) {
                    KeysTab.SHOW -> RevealRoute()
                    KeysTab.BROWSE -> PrivateBrowserRoute(onOpenPhoto = onOpenPhoto)
                    KeysTab.MANAGE -> PrivateTagsRoute()
                }
            }
        }
    }
}
