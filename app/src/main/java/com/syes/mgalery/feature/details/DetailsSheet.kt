package com.syes.mgalery.feature.details

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.privacy.LocalOnLeavingApp
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.system.openMap
import com.syes.mgalery.designsystem.component.TagLabel
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaType
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import com.syes.mgalery.feature.grid.formatDuration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Content of the Details bottom-sheet entry (the sheet itself comes from `BottomSheetSceneStrategy`). */
@Composable
fun DetailsRoute(
    mediaId: Long,
    mode: PrivacyMode,
    viewModel: DetailsViewModel = hiltViewModel<DetailsViewModel, DetailsViewModel.Factory> {
        it.create(mediaId, mode)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val noMapsApp = stringResource(R.string.details_no_maps_app)
    val onLeaving = LocalOnLeavingApp.current
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenMap -> if (context.openMap(effect.point)) {
                onLeaving()
            } else {
                Toast.makeText(context, noMapsApp, Toast.LENGTH_SHORT).show()
            }
        }
    }
    DetailsContent(state = state, onIntent = viewModel::onIntent)
}

@Composable
fun DetailsContent(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
    ) {
        Text(
            stringResource(R.string.details_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        val details = state.details
        when {
            state.hidden == true -> Unavailable()

            state.loading || state.hidden == null -> CircularProgressIndicator(
                Modifier.align(Alignment.CenterHorizontally).padding(24.dp),
            )

            details == null -> Unavailable()

            else -> {
                DetailsRows(details, onIntent)
                if (state.storedEncrypted) StoredEncrypted()
                DetailTags(state.tags)
            }
        }
    }
}

@Composable
private fun StoredEncrypted() {
    Text(
        stringResource(R.string.details_stored_encrypted),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun Unavailable() {
    Text(
        stringResource(R.string.details_unavailable),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DetailsRows(details: MediaDetails, onIntent: (Intent) -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { DetailsFormatter(locale) }
    val notAvailable = stringResource(R.string.details_not_available)
    val date = remember(details.takenAt, locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
            .withLocale(locale)
            .format(Instant.ofEpochMilli(details.takenAt).atZone(ZoneId.systemDefault()))
    }
    DetailRow(stringResource(R.string.details_date), date)
    DetailRow(stringResource(R.string.details_path), details.relativePath.orEmpty() + details.name)
    DetailRow(
        stringResource(R.string.details_size),
        Formatter.formatShortFileSize(context, details.size),
    )
    DetailRow(
        stringResource(R.string.details_resolution),
        if (details.width > 0 && details.height > 0) {
            formatter.resolution(details.width, details.height)
        } else {
            notAvailable
        },
    )
    if (details.type == MediaType.Video) {
        DetailRow(
            stringResource(R.string.details_duration),
            details.durationMs?.let(::formatDuration) ?: notAvailable,
        )
        DetailRow(stringResource(R.string.details_codec), details.videoCodec ?: notAvailable)
        DetailRow(
            stringResource(R.string.details_frame_rate),
            details.frameRate?.let(formatter::frameRate) ?: notAvailable,
        )
        DetailRow(
            stringResource(R.string.details_bitrate),
            details.bitrate?.let(formatter::bitrate) ?: notAvailable,
        )
    } else {
        DetailRow(
            stringResource(R.string.details_camera),
            formatter.camera(details.make, details.model) ?: notAvailable,
        )
        DetailRow(stringResource(R.string.details_iso), details.iso?.toString() ?: notAvailable)
        DetailRow(
            stringResource(R.string.details_aperture),
            details.aperture?.let(formatter::aperture) ?: notAvailable,
        )
        DetailRow(
            stringResource(R.string.details_exposure),
            details.exposureSeconds?.let(formatter::exposure) ?: notAvailable,
        )
        DetailRow(
            stringResource(R.string.details_focal_length),
            details.focalLengthMm?.let(formatter::focalLength) ?: notAvailable,
        )
    }
    DetailRow(
        stringResource(R.string.details_location),
        details.location?.let(formatter::coordinates) ?: notAvailable,
    )
    if (details.location != null) {
        OutlinedButton(
            onClick = { onIntent(Intent.OpenInMapsClicked) },
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Icon(Icons.Outlined.Map, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.details_open_in_maps))
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Spec §6.3 "tag chips": read-only here; the viewer's Tags action edits them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailTags(tags: List<Tag>) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            stringResource(R.string.details_tags),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (tags.isEmpty()) {
            Text(
                stringResource(R.string.details_no_tags),
                style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                tags.forEach { TagLabel(it.name) }
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun VideoDetailsPreview() {
    val details = MediaDetails(
        name = "VID_20261209.mp4",
        relativePath = "DCIM/Camera/",
        size = 98_000_000,
        width = 1080,
        height = 1920,
        mimeType = "video/mp4",
        takenAt = 1_765_281_600_000,
        make = null,
        model = null,
        iso = null,
        aperture = null,
        exposureSeconds = null,
        focalLengthMm = null,
        location = GeoPoint(4.711, -74.0721),
        type = MediaType.Video,
        durationMs = 83_000,
        videoCodec = "video/avc",
        frameRate = 29.97,
        bitrate = 12_500_000,
    )
    VeilTheme {
        Surface {
            DetailsContent(state = State(loading = false, details = details), onIntent = {})
        }
    }
}

@PreviewLightDark
@Composable
private fun DetailsPreview() {
    val details = MediaDetails(
        name = "PXL_20261209.jpg",
        relativePath = "DCIM/Camera/",
        size = 2_500_000,
        width = 4032,
        height = 3024,
        mimeType = "image/jpeg",
        takenAt = 1_765_281_600_000,
        make = "Google",
        model = "Pixel 8",
        iso = 100,
        aperture = 1.8,
        exposureSeconds = 1.0 / 120,
        focalLengthMm = 6.9,
        location = GeoPoint(4.711, -74.0721),
    )
    VeilTheme {
        Surface {
            DetailsContent(
                state = State(
                    loading = false,
                    details = details,
                    tags = listOf(
                        Tag(2, "Beach", isPrivate = false, isBuiltIn = false),
                        Tag(3, "Family", isPrivate = false, isBuiltIn = false),
                    ),
                ),
                onIntent = {},
            )
        }
    }
}
