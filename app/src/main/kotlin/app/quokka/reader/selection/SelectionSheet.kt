package app.quokka.reader.selection

import android.content.Context
import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.QuokkaApp
import app.quokka.R
import app.quokka.reader.access.touchExplorationEnabled
import app.quokka.dictionary.DictionaryEntry
import app.quokka.dictionary.Lookup
import app.quokka.dictionary.PartOfSpeech
import app.quokka.dictionary.Sense
import app.quokka.library.OpenBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Everything the selection sheet shows for one settled selection. */
class SheetContent(val selection: SelectionState.Settled, val plan: SheetPlan, val lookup: Lookup?, val apps: TextApps) {
    /** A definition shows for one English word (or a line saying there is none), and for a phrase the dictionary has. */
    val defines get() = plan.lookUp == LookUp.WORD || lookup != null
}

/**
 * The reading surface with the selection sheet below it. The sheet follows [selection]: it hides
 * while a finger moves the selection's ends, and shows what the reader most likely wants once
 * the finger lifts. The text above it stays scrollable.
 *
 * [onHighlight] and [onRemoveHighlight] change the book's highlights; without [onHighlight] the
 * selection can't be highlighted, as in a note. [onDone] clears the selection, after any action
 * and when the reader swipes the sheet away or goes back. [onSheetTop] follows the row of the
 * screen where the sheet's top is while it is up.
 */
@Composable
fun SelectionSheet(
    selection: SelectionState,
    book: OpenBook,
    onHighlight: ((TextRange) -> Unit)?,
    onRemoveHighlight: (String) -> Unit,
    onDone: () -> Unit,
    onSheetTop: (Int) -> Unit,
    body: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val iconSize = with(LocalDensity.current) { 24.dp.roundToPx() }
    val canHighlight = onHighlight != null
    val content by produceState<SheetContent?>(null, selection, canHighlight) {
        value = null
        val settled = selection as? SelectionState.Settled ?: return@produceState
        value = withContext(Dispatchers.IO) { sheetContent(context, settled, iconSize, canHighlight) }
    }
    SheetScaffold(
        content = content,
        onAction = { sheet, action ->
            val text = sheet.selection.text
            when (action) {
                Action.HIGHLIGHT -> onHighlight?.invoke(sheet.selection.range)
                Action.REMOVE_HIGHLIGHT -> sheet.selection.highlight?.let(onRemoveHighlight)
                Action.COPY -> TextApps.copy(context, book.book.metadata.title, text)
                Action.SHARE -> TextApps.share(context, resources.getString(R.string.shared_from, text, source(resources, book)), book.book.metadata.title)
                Action.TRANSLATE -> sheet.apps.translate(context, text)
            }
            onDone()
        },
        onApp = { sheet, app ->
            sheet.apps.open(context, app, sheet.selection.text)
            onDone()
        },
        onDismiss = onDone,
        onSheetTop = onSheetTop,
        body = body,
    )
}

/** Looks the selection up and asks which apps act on text. Off the main thread. */
private fun sheetContent(context: Context, selection: SelectionState.Settled, iconSize: Int, canHighlight: Boolean): SheetContent {
    val apps = TextApps.query(context, iconSize)
    val phone = context.resources.configuration.locales[0]
    val plan = SheetPlan.of(
        selection.words,
        selection.language,
        phone,
        highlighted = selection.highlight != null,
        canTranslate = apps.canTranslate,
        canHighlight = canHighlight,
    )
    val lookup = if (plan.lookUp == LookUp.NEVER) null else QuokkaApp.of(context).dictionary.lookup(selection.text)
    return SheetContent(selection, plan, lookup, apps)
}

/** The book a shared passage comes from: its title, and its author when it names one. */
private fun source(resources: Resources, book: OpenBook): String {
    val metadata = book.book.metadata
    val author = metadata.authors.firstOrNull()?.name ?: return metadata.title
    return resources.getString(R.string.book_by, metadata.title, author)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetScaffold(
    content: SheetContent?,
    onAction: (SheetContent, Action) -> Unit,
    onApp: (SheetContent, TextApp) -> Unit,
    onDismiss: () -> Unit,
    onSheetTop: (Int) -> Unit,
    body: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    // A standard sheet, so the text behind it still scrolls, with no half-open state: it is shown or hidden.
    val sheet = remember(density) {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = { with(density) { 56.dp.toPx() } },
            velocityThreshold = { with(density) { 125.dp.toPx() } },
            initialValue = SheetValue.Hidden,
            confirmValueChange = { true },
            skipHiddenState = false,
        )
    }
    // The last content stays on the sheet while it slides away.
    var shown by remember { mutableStateOf(content) }
    val latest by rememberUpdatedState(content)
    // With TalkBack, the sheet takes its focus as it opens, so the reader hears it, as a dialog would be heard.
    val exploring = touchExplorationEnabled()
    val first = remember { FocusRequester() }
    LaunchedEffect(content) {
        if (content != null) {
            shown = content
            snapshotFlow { sheet.hasExpandedState }.first { it }
            sheet.expand()
            if (exploring) first.requestFocus()
        } else {
            sheet.hide()
        }
    }
    // The reader swiped the sheet away.
    LaunchedEffect(sheet) {
        var open = false
        snapshotFlow { sheet.currentValue }.collect { value ->
            if (value == SheetValue.Expanded) {
                open = true
            } else if (open) {
                open = false
                if (latest != null) onDismiss()
            }
        }
    }
    LaunchedEffect(sheet) {
        snapshotFlow { if (latest != null && sheet.targetValue == SheetValue.Expanded) sheet.requireOffset() else null }
            .collect { top -> if (top != null) onSheetTop(top.roundToInt()) }
    }
    BackHandler(enabled = content != null, onBack = onDismiss)

    BottomSheetScaffold(
        sheetContent = { shown?.let { SheetBody(it, first, { action -> onAction(it, action) }, { app -> onApp(it, app) }) } },
        scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheet),
        sheetPeekHeight = 0.dp,
        sheetShadowElevation = 8.dp,
        sheetDragHandle = { BottomSheetDefaults.DragHandle() },
        containerColor = Color.Transparent,
        content = { body() },
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SheetBody(content: SheetContent, first: FocusRequester, onAction: (Action) -> Unit, onApp: (TextApp) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .semantics { testTagsAsResourceId = true }
            .testTag("selection-sheet")
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = 8.dp),
    ) {
        // The sheet's first thing is where its focus goes: the word looked up, or else the first action.
        if (content.defines) Definition(content.selection.text, content.lookup, first)
        ActionRow(content.plan.actions, onAction, first.takeUnless { content.defines })
        if (content.apps.others.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            for (app in content.apps.others) {
                ListItem(
                    headlineContent = { Text(app.label) },
                    leadingContent = { Image(app.icon, contentDescription = null, Modifier.size(24.dp)) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { onApp(app) }.padding(horizontal = 8.dp),
                )
            }
        }
    }
}

/** The definition: the likeliest entry's top senses, the other entries in a line each, and the rest a tap away. */
@Composable
private fun Definition(query: String, lookup: Lookup?, first: FocusRequester) {
    val lead = Modifier.focusRequester(first).focusable()
    if (lookup == null) {
        Text(
            stringResource(R.string.no_definition, query),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = lead.padding(horizontal = 24.dp, vertical = 8.dp).testTag("no-definition"),
        )
        return
    }
    var expanded by remember(lookup) { mutableStateOf(false) }
    val likeliest = lookup.entries.first()
    val others = lookup.entries.drop(1)
    val compact = likeliest.compactSenses()
    Column(Modifier.fillMaxWidth().animateContentSize().padding(horizontal = 24.dp)) {
        Text(likeliest.headword, style = MaterialTheme.typography.headlineSmall, modifier = lead.testTag("headword"))
        if (expanded) {
            Senses(likeliest, examples = true)
            for (entry in others) {
                Spacer(Modifier.height(16.dp))
                Text(entry.headword, style = MaterialTheme.typography.titleLarge)
                Senses(entry, examples = true)
            }
            Text(
                stringResource(R.string.dictionary_attribution),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        } else {
            for ((partOfSpeech, senses) in compact.groupBy { it.partOfSpeech }) {
                PartOfSpeechLabel(partOfSpeech)
                senses.forEachIndexed { i, sense -> SenseLine(i + 1, sense, example = false) }
            }
            for (entry in others) OtherEntry(entry)
        }
        if (others.isNotEmpty() || likeliest.senses.size > compact.size || likeliest.senses.any { it.examples.isNotEmpty() }) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("more-meanings")) {
                Text(stringResource(if (expanded) R.string.fewer_meanings else R.string.more_meanings))
            }
        }
    }
}

/** Every sense of [entry], under a label for each part of speech. */
@Composable
private fun Senses(entry: DictionaryEntry, examples: Boolean) {
    for ((partOfSpeech, senses) in entry.senses.groupBy { it.partOfSpeech }) {
        PartOfSpeechLabel(partOfSpeech)
        senses.forEachIndexed { i, sense -> SenseLine(i + 1, sense, examples) }
    }
}

@Composable
private fun PartOfSpeechLabel(partOfSpeech: PartOfSpeech) {
    Text(
        stringResource(partOfSpeech.label),
        style = MaterialTheme.typography.labelLarge,
        fontStyle = FontStyle.Italic,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).testTag("part-of-speech"),
    )
}

@Composable
private fun SenseLine(number: Int, sense: Sense, example: Boolean) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text("$number", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(22.dp))
        Column {
            Text(sense.definition, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (example && sense.examples.isNotEmpty()) {
                Text(
                    "“${sense.examples.first()}”",
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Another word the selection may mean, in one line: its headword, parts of speech and first sense. */
@Composable
private fun OtherEntry(entry: DictionaryEntry) {
    Column(Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(entry.headword, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("other-headword"))
            val parts = entry.senses.map { it.partOfSpeech }.distinct().map { stringResource(it.label) }
            Text(parts.joinToString(", "), style = MaterialTheme.typography.labelLarge, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            entry.senses.first().definition,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ActionRow(actions: List<Action>, onAction: (Action) -> Unit, first: FocusRequester?) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        for ((i, action) in actions.withIndex()) {
            Column(
                (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier)
                    .weight(1f)
                    .clip(MaterialTheme.shapes.large)
                    .clickable(role = Role.Button) { onAction(action) }
                    .padding(vertical = 8.dp)
                    .testTag("action-${action.name.lowercase()}"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(painterResource(action.icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(action.label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

private val Action.icon: Int
    @DrawableRes get() = when (this) {
        Action.TRANSLATE -> R.drawable.ic_translate
        Action.HIGHLIGHT -> R.drawable.ic_highlight
        Action.REMOVE_HIGHLIGHT -> R.drawable.ic_remove_highlight
        Action.COPY -> R.drawable.ic_copy
        Action.SHARE -> R.drawable.ic_share
    }

private val Action.label: Int
    @StringRes get() = when (this) {
        Action.TRANSLATE -> R.string.action_translate
        Action.HIGHLIGHT -> R.string.action_highlight
        Action.REMOVE_HIGHLIGHT -> R.string.action_remove_highlight
        Action.COPY -> R.string.action_copy
        Action.SHARE -> R.string.action_share
    }

private val PartOfSpeech.label: Int
    @StringRes get() = when (this) {
        PartOfSpeech.NOUN -> R.string.part_of_speech_noun
        PartOfSpeech.VERB -> R.string.part_of_speech_verb
        PartOfSpeech.ADJECTIVE -> R.string.part_of_speech_adjective
        PartOfSpeech.ADVERB -> R.string.part_of_speech_adverb
    }
