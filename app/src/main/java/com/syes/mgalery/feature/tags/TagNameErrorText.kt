package com.syes.mgalery.feature.tags

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.R
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.policy.TagNamePolicy

/** Inline text for a refused tag name (spec §7), shared by the picker and the Tag manager. */
@Composable
fun tagNameErrorText(error: TagNameError): String = when (error) {
    TagNameError.EMPTY -> stringResource(R.string.tag_name_empty)

    TagNameError.TOO_LONG -> pluralStringResource(
        R.plurals.tag_name_too_long,
        TagNamePolicy.MAX_LENGTH,
        TagNamePolicy.MAX_LENGTH,
    )

    TagNameError.DUPLICATE -> stringResource(R.string.tag_name_duplicate)
}
