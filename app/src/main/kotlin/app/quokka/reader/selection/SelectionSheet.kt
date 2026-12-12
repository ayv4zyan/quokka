package app.quokka.reader.selection

import android.content.Context
import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.QuokkaApp
import app.quokka.R
import app.quokka.dictionary.DictionaryEntry
import app.quokka.dictionary.Lookup
import app.quokka.dictionary.PartOfSpeech
import app.quokka.dictionary.Sense
import app.quokka.library.OpenBook
import app.quokka.reader.access.touchExplorationEnabled
import app.quokka.style.SheetBackdropShadow
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.offsetOrNull
import app.quokka.style.sheetContainerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What the floating action bar needs for one settled selection, available without waiting on the dictionary. */
internal class BarActions(val selection: SelectionState.Settled, val plan: SheetPlan, val apps: TextApps) {
    val hasMore get() = apps.others.isNotEmpty()
}

/** Everything the selection sheet shows for one settled selection. */
class SheetContent(val selection: SelectionState.Settled, val plan: SheetPlan, val lookup: Lookup?, val apps: TextApps) {
    /** A definition shows for one English word (or a line saying there is none), and for a phrase the dictionary has. */
    val defines get() = plan.lookUp == LookUp.WORD || lookup != null
}

/**
 * The reading surface with what a selection offers over it: its actions in a bar floating just
 * below the handle the finger let go of, and for a word its definition in a sheet below. Both
 * follow [selection]: they hide while a finger moves the selection's ends, and show what the
 * reader most likely wants once the finger lifts. The text stays scrollable, and the bar moves
 * with it. [anchor] reads where the selection is in the window.
 *
 * [onHighlight] and [onRemoveHighlight] change the book's highlights; without [onHighlight] the
 * selection can't be highlighted, as in a note. [onDone] clears the selection, after any action
 * and when the reader swipes the definition away or goes back. [onSheetTop] follows the row of the
 * screen where the sheet's top is while it is up, with the room the bar needs under the selection.
 */
@Composable
fun SelectionSheet(
    selection: SelectionState,
    anchor: () -> SelectionAnchor?,
    book: OpenBook,
    stacked: Boolean = false,
    onHighlight: ((TextRange) -> Unit)?,
    onRemoveHighlight: (String) -> Unit,
    onDone: () -> Unit,
    onSheetTop: (top: Int, room: Int) -> Unit,
    body: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = QuokkaApp.of(context)
    val iconSize = with(LocalDensity.current) { TextApps.ICON_SIZE.roundToPx() }
    val canHighlight = onHighlight != null
    val settled = selection as? SelectionState.Settled
    val cachedApps = if (settled != null) app.textApps.peek(iconSize) else null
    val immediateBar = remember(settled, cachedApps, canHighlight) {
        if (settled != null && cachedApps != null) {
            BarActions(settled, planFor(context, settled, cachedApps, canHighlight), cachedApps)
        } else {
            null
        }
    }
    val immediateContent = remember(immediateBar) {
        immediateBar?.takeIf { it.plan.lookUp == LookUp.NEVER }?.let { SheetContent(it.selection, it.plan, lookup = null, it.apps) }
    }
    val loaded by produceState<SheetContent?>(null, settled, immediateBar, canHighlight) {
        if (settled == null || immediateContent != null) {
            value = null
            return@produceState
        }
        val apps = immediateBar?.apps ?: app.textApps.get(iconSize)
        val plan = immediateBar?.plan ?: planFor(context, settled, apps, canHighlight)
        value = withContext(Dispatchers.IO) {
            val lookup = if (plan.lookUp == LookUp.NEVER) null else app.dictionary.lookup(settled.text)
            SheetContent(settled, plan, lookup, apps)
        }
    }
    val content = immediateContent ?: loaded?.takeIf { it.selection == settled }
    val barActions = immediateBar ?: content?.let { BarActions(it.selection, it.plan, it.apps) }
    SheetScaffold(
        content = content,
        barActions = barActions,
        adjusting = selection == SelectionState.Adjusting,
        stacked = stacked,
        anchor = anchor,
        onAction = { bar, action ->
            val text = bar.selection.text
            when (action) {
                Action.HIGHLIGHT -> onHighlight?.invoke(bar.selection.range)
                Action.REMOVE_HIGHLIGHT -> bar.selection.highlight?.let(onRemoveHighlight)
                Action.COPY -> TextApps.copy(context, book.book.metadata.title, text)
                Action.SHARE -> TextApps.share(context, resources.getString(R.string.shared_from, text, source(resources, book)), book.book.metadata.title)
                Action.TRANSLATE -> bar.apps.translate(context, text)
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

/** Plans what to offer for [selection] given the phone's cached [apps]. */
private fun planFor(context: Context, selection: SelectionState.Settled, apps: TextApps, canHighlight: Boolean): SheetPlan =
    SheetPlan.of(
        selection.words,
        selection.language,
        context.resources.configuration.locales[0],
        highlighted = selection.highlight != null,
        canTranslate = apps.canTranslate,
        canHighlight = canHighlight,
    )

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
    barActions: BarActions?,
    adjusting: Boolean,
    stacked: Boolean,
    anchor: () -> SelectionAnchor?,
    onAction: (BarActions, Action) -> Unit,
    onApp: (SheetContent, TextApp) -> Unit,
    onDismiss: () -> Unit,
    onSheetTop: (Int, Int) -> Unit,
    body: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // A standard sheet, so the text behind it still scrolls. For a word it opens as far as the
    // definition, low in the thumb's reach, and the rest waits below that line for a drag up.
    val sheet = remember(density) {
        SheetState(
            skipPartiallyExpanded = false,
            positionalThreshold = { with(density) { 56.dp.toPx() } },
            velocityThreshold = { with(density) { 125.dp.toPx() } },
            initialValue = SheetValue.Hidden,
            confirmValueChange = { true },
            skipHiddenState = false,
        )
    }
    // How many of the actions fit on the bar; the rest wait in the sheet, with the other apps.
    var fit by remember { mutableIntStateOf(Int.MAX_VALUE) }
    // The room the bar takes under the selection, which the text keeps clear as the sheet rises.
    var barRoom by remember { mutableIntStateOf(0) }
    // The selection whose rest the reader asked for with the more button.
    var moreFor by remember { mutableStateOf<SheetContent?>(null) }
    val more = content != null && moreFor === content
    // A word's sheet holds its definition; a passage's only opens for what waits behind the more button.
    val wanted = content != null && (content.defines || more)
    // The last content stays on the sheet while it slides away, then leaves composition once hidden.
    var shown by remember { mutableStateOf<SheetContent?>(null) }
    // How far the sheet opens: its handle, the definition (or the rest), and the navigation bar under them.
    var handle by remember { mutableIntStateOf(0) }
    var lead by remember { mutableIntStateOf(0) }
    var measuredFor by remember { mutableStateOf<SheetContent?>(null) }
    var anchoredFor by remember { mutableStateOf<SheetContent?>(null) }
    var anchoredPeek by remember { mutableIntStateOf(-1) }
    var anchoredMeanings by remember { mutableStateOf(false) }
    var meanings by remember { mutableStateOf(false) }
    var meaningsJob by remember { mutableStateOf<Job?>(null) }
    val scroll = rememberScrollState()
    var screen by remember { mutableIntStateOf(0) }
    val navigation = WindowInsets.navigationBars.getBottom(density)
    val latestNavigation by rememberUpdatedState(navigation)
    val openGapPx = with(density) { OPEN_GAP.toPx() }
    val maxPeekPx = if (screen > 0) (screen - openGapPx).toInt().coerceAtLeast(0) else Int.MAX_VALUE
    val peekPx = (handle + lead + navigation).coerceAtMost(maxPeekPx)
    val opens = with(density) { peekPx.toDp() } + OPEN_GAP
    // How far the sheet has risen past the line, 0 to 1: what waits below it comes in as it does.
    val opensPx = peekPx + openGapPx
    val revealDistancePx = with(density) { REVEAL_DISTANCE.toPx() }
    val reveal = {
        val offset = sheet.offsetOrNull() ?: Float.MAX_VALUE
        ((screen - opensPx - offset) / revealDistancePx).coerceIn(0f, 1f)
    }
    val latest by rememberUpdatedState(content)
    val latestWanted by rememberUpdatedState(wanted)
    // With TalkBack, the sheet takes its focus as it opens, so the reader hears it, as a dialog would be heard.
    val exploring = touchExplorationEnabled()
    val first = remember { FocusRequester() }
    LaunchedEffect(content, wanted) {
        meaningsJob?.cancel()
        meaningsJob = null
        if (content != null && wanted) {
            if (shown !== content) {
                meanings = false
                shown = content
                scroll.scrollTo(0)
            }
            // Measured and laid out with this content's peek height before the sheet starts to rise,
            // so its open animation travels straight to the line without jumping mid-flight.
            snapshotFlow {
                val limit = if (screen > 0) (screen - openGapPx).toInt().coerceAtLeast(0) else Int.MAX_VALUE
                val targetPeek = (handle + lead + latestNavigation).coerceAtMost(limit)
                measuredFor === content &&
                    anchoredFor === content &&
                    !anchoredMeanings &&
                    handle > 0 &&
                    lead > 0 &&
                    anchoredPeek == targetPeek &&
                    (sheet.hasPartiallyExpandedState || sheet.hasExpandedState)
            }.first { it }
            sheet.show()
            if (exploring) first.requestFocus()
        } else {
            sheet.hide()
            if (content == null) {
                shown = null
                measuredFor = null
                anchoredFor = null
                meanings = false
            }
        }
    }
    // The reader swiped the sheet away: a word's definition takes the selection with it, the rest of a passage's actions only closes.
    LaunchedEffect(sheet) {
        var open = false
        snapshotFlow { sheet.currentValue }.collect { value ->
            if (value != SheetValue.Hidden) {
                open = true
            } else if (open) {
                open = false
                val current = latest
                if (current != null && latestWanted) {
                    if (current.defines) onDismiss() else moreFor = null
                }
            }
        }
    }
    // The sheet's top, updated alongside keeping the selection above it so the bar never jumps ahead of the text.
    var keptSheetTop by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(sheet) {
        snapshotFlow {
            val offset = sheet.offsetOrNull()?.roundToInt()
            when {
                latest != null && sheet.targetValue != SheetValue.Hidden && offset != null -> Triple(offset, barRoom, true)
                latest != null && sheet.currentValue != SheetValue.Hidden && offset != null -> Triple(offset, barRoom, false)
                else -> null
            }
        }.collect { state ->
            if (state != null) {
                if (state.third) onSheetTop(state.first, state.second)
                keptSheetTop = state.first
            } else {
                keptSheetTop = null
            }
        }
    }
    BackHandler(enabled = barActions != null || content != null) { if (more && !content.defines) moreFor = null else onDismiss() }

    BottomSheetScaffold(
        sheetContent = {
            shown?.let { item ->
                // Placement runs after StandardBottomSheet updates its anchors for this peekPx,
                // telling the open effect the sheet's anchors match this content.
                Box(
                    Modifier.layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            placeable.place(0, 0)
                            anchoredPeek = peekPx
                            anchoredFor = item
                            anchoredMeanings = meanings
                        }
                    },
                ) {
                    key(item) {
                        SheetBody(
                            item,
                            waiting = item.plan.actions.drop(fit),
                            first = first,
                            scroll = scroll,
                            meanings = meanings,
                            onMeanings = { all ->
                                meaningsJob?.cancel()
                                meaningsJob = scope.launch {
                                    if (all) {
                                        meanings = true
                                        snapshotFlow { anchoredFor === shown && anchoredMeanings && sheet.hasExpandedState }.first { it }
                                        sheet.expand()
                                    } else {
                                        coroutineScope {
                                            launch { scroll.animateScrollTo(0) }
                                            if (sheet.hasPartiallyExpandedState) sheet.partialExpand()
                                        }
                                        meanings = false
                                    }
                                }
                            },
                            onLeadHeight = { measured, height ->
                                lead = height
                                measuredFor = measured
                            },
                            reveal = reveal,
                            onAction = { action -> onAction(BarActions(item.selection, item.plan, item.apps), action) },
                            onApp = { app -> onApp(item, app) },
                        )
                    }
                }
            }
        },
        scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheet),
        sheetPeekHeight = opens,
        sheetShape = SheetShape,
        sheetContainerColor = sheetContainerColor(stacked = stacked),
        sheetShadowElevation = 0.dp,
        sheetDragHandle = { SheetDragHandle(Modifier.onSizeChanged { handle = it.height }) },
        modifier = Modifier.onSizeChanged { screen = it.height },
        containerColor = Color.Transparent,
        content = {
            Box {
                body()
                SheetBackdropShadow(sheet)
                FloatingActions(
                    actions = barActions,
                    adjusting = adjusting,
                    anchor = anchor,
                    sheetTop = { keptSheetTop },
                    exploring = exploring,
                    defines = content?.defines,
                    onFit = { fit = it },
                    onHeight = { barRoom = it },
                    onAction = onAction,
                    onMore = {
                        val current = content ?: return@FloatingActions
                        if (!current.defines) {
                            moreFor = if (more) null else current
                        } else {
                            meaningsJob?.cancel()
                            meaningsJob = scope.launch {
                                if (sheet.currentValue == SheetValue.Expanded) {
                                    if (sheet.hasPartiallyExpandedState) sheet.partialExpand()
                                } else if (sheet.hasExpandedState) {
                                    sheet.expand()
                                }
                            }
                        }
                    },
                )
            }
        },
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SheetBody(
    content: SheetContent,
    waiting: List<Action>,
    first: FocusRequester,
    scroll: ScrollState,
    meanings: Boolean,
    onMeanings: (Boolean) -> Unit,
    onLeadHeight: (SheetContent, Int) -> Unit,
    reveal: () -> Float,
    onAction: (Action) -> Unit,
    onApp: (TextApp) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .semantics { testTagsAsResourceId = true }
            .testTag("selection-sheet")
            .verticalScroll(scroll)
            .navigationBarsPadding()
            .padding(bottom = 8.dp),
    ) {
        // The sheet opens as far as these: a word's definition, or for a passage what waits behind
        // the more button. Measured with the meanings short, so asking for all of them doesn't move
        // where the sheet opens.
        Column(
            Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    placeable.place(0, 0)
                    if (!meanings) onLeadHeight(content, placeable.height)
                }
            },
        ) {
            // The sheet's first thing is where its focus goes.
            if (content.defines) {
                Definition(content.selection.text, content.lookup, first, meanings, onMeanings)
            } else {
                Waiting(waiting, content.apps.others, first, onAction, onApp)
            }
        }
        if (content.defines && (waiting.isNotEmpty() || content.apps.others.isNotEmpty())) {
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            Column(Modifier.graphicsLayer { alpha = reveal() }) {
                Waiting(waiting, content.apps.others, null, onAction, onApp)
            }
        }
    }
}

/** What waits behind the more button: the actions with no room on the bar, then other apps' text actions. */
@Composable
private fun Waiting(actions: List<Action>, apps: List<TextApp>, first: FocusRequester?, onAction: (Action) -> Unit, onApp: (TextApp) -> Unit) {
    for ((i, action) in actions.withIndex()) {
        WaitingRow(
            (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).testTag("action-${action.name.lowercase()}"),
            onClick = { onAction(action) },
        ) {
            Box(Modifier.size(TextApps.ICON_SIZE), contentAlignment = Alignment.Center) {
                Icon(painterResource(action.icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(action.label), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        }
    }
    for ((i, app) in apps.withIndex()) {
        WaitingRow(if (i == 0 && actions.isEmpty() && first != null) Modifier.focusRequester(first) else Modifier, onClick = { onApp(app) }) {
            Image(app.icon, contentDescription = null, Modifier.size(TextApps.ICON_SIZE))
            Text(app.label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun WaitingRow(modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) { content() }
}

/** The definition: the likeliest entry's top senses, the other entries in a line each, and the rest a tap away. */
@Composable
private fun Definition(query: String, lookup: Lookup?, first: FocusRequester, expanded: Boolean, onExpanded: (Boolean) -> Unit) {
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
    val likeliest = lookup.entries.first()
    val others = lookup.entries.drop(1)
    val compact = likeliest.compactSenses()
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Text(likeliest.headword, style = MaterialTheme.typography.headlineSmall, modifier = lead.testTag("headword"))
        if (expanded) {
            Senses(likeliest, examples = true)
            for (entry in others) {
                Spacer(Modifier.height(16.dp))
                Text(entry.headword, style = MaterialTheme.typography.titleLarge)
                Senses(entry, examples = true)
            }
            Text(
                AnnotatedString.fromHtml(
                    stringResource(R.string.dictionary_credit),
                    linkStyles = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)),
                ),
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
            TextButton(onClick = { onExpanded(!expanded) }, modifier = Modifier.testTag("more-meanings")) {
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

/** Room under what the sheet opens to before the line, so it doesn't sit on the sheet's edge. */
private val OPEN_GAP = 4.dp

/** How far past the line the sheet rises before what waits below it is fully in. */
private val REVEAL_DISTANCE = 48.dp

private val PartOfSpeech.label: Int
    @StringRes get() = when (this) {
        PartOfSpeech.NOUN -> R.string.part_of_speech_noun
        PartOfSpeech.VERB -> R.string.part_of_speech_verb
        PartOfSpeech.ADJECTIVE -> R.string.part_of_speech_adjective
        PartOfSpeech.ADVERB -> R.string.part_of_speech_adverb
    }
