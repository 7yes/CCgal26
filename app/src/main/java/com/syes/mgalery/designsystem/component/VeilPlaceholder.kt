package com.syes.mgalery.designsystem.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilIndigo
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.designsystem.theme.VeilViolet

/**
 * Branded full-screen message: gradient app mark, title and subtitle. [actions] go under the
 * subtitle.
 */
@Composable
fun VeilPlaceholder(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    @DrawableRes markRes: Int = R.drawable.ic_launcher_foreground,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Brush.linearGradient(listOf(VeilIndigo, VeilViolet))),
                contentAlignment = Alignment.Center,
            ) {
                // The mark is drawn on a 108dp adaptive-icon canvas; oversize it so the artwork fills the tile.
                Image(
                    painter = painterResource(markRes),
                    contentDescription = null,
                    modifier = Modifier.requiredSize(168.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            actions()
        }
    }
}

@Preview(name = "Light")
@Composable
private fun VeilPlaceholderLightPreview() {
    VeilTheme(darkTheme = false) {
        VeilPlaceholder("Veil", "Your private gallery is getting ready.")
    }
}

@Preview(name = "Dark")
@Composable
private fun VeilPlaceholderDarkPreview() {
    VeilTheme(darkTheme = true) {
        VeilPlaceholder("Veil", "Your private gallery is getting ready.")
    }
}
