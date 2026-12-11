package com.syes.mgalery.designsystem.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme

/**
 * Veil's top-bar lock (spec §6.2, §6.4): 🔒 while locked, 🔓 in the primary colour while
 * unlocked, with a badge counting the revealed private tags. The icon morphs on every change.
 */
@Composable
fun LockButton(
    unlocked: Boolean,
    revealedCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = if (unlocked) {
        pluralStringResource(R.plurals.lock_button_unlocked, revealedCount, revealedCount)
    } else {
        stringResource(R.string.lock_button_locked)
    }
    IconButton(onClick = onClick, modifier = modifier) {
        BadgedBox(
            badge = {
                if (unlocked && revealedCount > 0) {
                    // The description already says the count.
                    Badge(Modifier.clearAndSetSemantics {}) { Text("$revealedCount") }
                }
            },
        ) {
            AnimatedContent(
                targetState = unlocked,
                transitionSpec = {
                    (fadeIn() + scaleIn(initialScale = 0.7f)) togetherWith
                        (fadeOut() + scaleOut(targetScale = 0.7f))
                },
                label = "lock",
            ) { open ->
                val tint = if (open) {
                    MaterialTheme.colorScheme.primary
                } else {
                    LocalContentColor.current
                }
                Icon(
                    if (open) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                    contentDescription = description,
                    tint = tint,
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun LockButtonPreview() {
    VeilTheme {
        LockButton(unlocked = true, revealedCount = 2, onClick = {})
    }
}
