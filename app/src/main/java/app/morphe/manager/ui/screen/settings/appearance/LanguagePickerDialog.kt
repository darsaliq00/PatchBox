/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.appearance

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.ui.screen.shared.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*

/**
 * Language picker dialog with searchable list.
 *
 * @param current The language in effect, which the header names.
 * @param offersTranslating Retained for caller compatibility; external translation portal is disabled.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun DialogHostScope.LanguagePickerDialog(
    title: String,
    languages: List<LanguageOption>,
    current: LanguageOption,
    offersTranslating: Boolean,
    onLanguageSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val search = rememberSearchFieldState()

    val filteredLanguages = remember(search.query, languages) {
        if (search.query.isBlank()) {
            languages
        } else {
            languages.filter { language ->
                language.displayName.contains(search.query, ignoreCase = true) ||
                        language.description.contains(search.query, ignoreCase = true) ||
                        language.code.contains(search.query, ignoreCase = true)
            }
        }
    }

    val accent = MaterialTheme.colorScheme.primary
    ListDialog(
        onDismissRequest = onDismiss,
        header = {
            ListDialogHeader(
                decorativeIcon = true,
                icon = { modifier ->
                    ListDialogHeaderIcon(icon = MaterialSymbols.Rounded.Language, color = accent, modifier = modifier)
                },
                title = title,
                // The language in effect, so the choice reads before the list is scrolled to it
                subtitle = current.displayName,
                search = search,
                accentColor = accent
            )
        },
        footer = {
            AppDialogOutlinedButton(
                text = stringResource(android.R.string.cancel),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
        },
        hideFooterWhileTyping = true
    ) {
        SearchFieldBackHandler(search)

        DialogLazyList(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(SegmentGap)
        ) {
            if (filteredLanguages.isEmpty()) {
                item(key = "empty_state") {
                    EmptyState(
                        message = stringResource(R.string.search_no_results),
                        icon = MaterialSymbols.Rounded.Search_off,
                        modifier = Modifier.animatedListItem(this)
                    )
                }
            }

            // Joined into one group, as the choices of the other pickers are
            itemsIndexed(items = filteredLanguages, key = { _, language -> language.code }) { index, language ->
                LanguageItem(
                    language = language,
                    isSelected = current.code == language.code,
                    onClick = { onLanguageSelected(language.code) },
                    segment = ListSegment.of(index, filteredLanguages.size),
                    modifier = Modifier.animatedListItem(this)
                )
            }
        }
    }
}

/**
 * Individual language item in the list.
 */
@Composable
private fun LanguageItem(
    language: LanguageOption,
    isSelected: Boolean,
    onClick: () -> Unit,
    segment: ListSegment,
    modifier: Modifier = Modifier
) {
    RadioSelectionCard(
        selected = isSelected,
        onSelect = onClick,
        modifier = modifier.endsBlock(segment.endsBlock),
        shape = segment.shape
    ) {
        IconTextRow(
            modifier = Modifier.weight(1f),
            // The flag sits beside the name, as an icon does in the other pickers, and leaves the
            // lead to the same radio mark they carry
            leadingContent = {
                Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Text(text = language.flag, style = MaterialTheme.typography.titleLarge)
                }
            },
            title = language.displayName,
            // A language already shown in its own name has nothing more to say here
            description = language.description.takeIf { it != language.displayName }
        )
    }
}
