package app.quokka.library

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheet
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.reader.access.touchExplorationEnabled
import app.quokka.style.SheetBackdropShadow
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.quokkaSheetTag
import app.quokka.style.rememberQuokkaSheetState
import app.quokka.style.sheetContainerColor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What a long press on a book shows: its cover, title, author and the publisher's description,
 * with sharing it and removing it from the library below.
 *
 * Lives in the activity window rather than a separate window so opening never allocates
 * a new window, surface, or render pipeline mid-animation, and waits one frame after anchoring so
 * the spring rises cleanly at full display refresh rate.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun BookSheet(book: Shelved, onShare: () -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberQuokkaSheetState()
    val scope = rememberCoroutineScope()
    var anchored by remember { mutableStateOf(false) }
    var dismissing by remember { mutableStateOf(false) }
    val exploring = touchExplorationEnabled()
    val first = remember { FocusRequester() }

    // The sheet slides away before the action, so nothing jumps.
    fun dismiss(after: (() -> Unit)? = null) {
        if (dismissing) return
        dismissing = true
        scope.launch { sheet.hide() }.invokeOnCompletion {
            after?.invoke()
            onDismiss()
        }
    }

    LaunchedEffect(sheet) {
        snapshotFlow { anchored && sheet.hasExpandedState }.first { it }
        // Let the first frame finish composition, layout and GPU upload before the spring starts,
        // so the fastest frames of the rise aren't spent on first-frame setup.
        withFrameNanos { }
        if (!dismissing) {
            sheet.show()
            if (exploring) first.requestFocus()
        }
    }

    val scrimVisible by remember(sheet) { derivedStateOf { sheet.targetValue != SheetValue.Hidden } }
    val scrimAlpha = animateFloatAsState(
        targetValue = if (scrimVisible) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "book-sheet-scrim",
    )
    val scrimColor = BottomSheetDefaults.ScrimColor
    val closeSheet = stringResource(R.string.close_book_sheet)
    val topInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)

    Box(Modifier.fillMaxSize().semantics { isTraversalGroup = true }) {
        // Consumes every touch outside the sheet so the shelf behind cannot scroll while open.
        Canvas(
            Modifier
                .fillMaxSize()
                .preferredFrameRate(FrameRateCategory.High)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val slop = viewConfiguration.touchSlop
                        var dragged = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                if (!dragged) dismiss()
                                break
                            }
                            if ((change.position - down.position).getDistance() > slop) dragged = true
                            change.consume()
                        }
                    }
                }
                .semantics {
                    traversalIndex = 1f
                    contentDescription = closeSheet
                    onClick {
                        dismiss()
                        true
                    }
                },
        ) {
            drawRect(color = scrimColor, alpha = scrimAlpha.value.coerceIn(0f, 1f))
        }

        SheetBackdropShadow(sheet)

        BottomSheet(
            state = sheet,
            onDismissRequest = onDismiss,
            shape = SheetShape,
            containerColor = sheetContainerColor(),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            dragHandle = { SheetDragHandle() },
            contentWindowInsets = { topInsets },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .consumeWindowInsets(topInsets)
                .preferredFrameRate(FrameRateCategory.High)
                .quokkaSheetTag(TAG_SHEET),
        ) {
            Column(
                Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            placeable.place(0, 0)
                            if (!anchored) anchored = true
                        }
                    }
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding(),
            ) {
                Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Cover(book, Modifier.width(88.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(book.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.focusRequester(first).focusable())
                        if (book.author != null) Text(book.author, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        progress(book)?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
                    }
                }
                if (book.description != null) Description(book.description)
                Column(Modifier.padding(top = 12.dp, bottom = 8.dp)) {
                    Action(R.drawable.ic_share, R.string.share_book, TAG_SHARE) { dismiss(onShare) }
                    Action(R.drawable.ic_delete, R.string.remove_book, TAG_REMOVE) { dismiss(onRemove) }
                }
            }
        }
    }
}

/** The publisher's description: a few lines, and all of it after a tap. */
@Composable
private fun Description(text: String) {
    var expanded by remember { mutableStateOf(false) }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (expanded) Int.MAX_VALUE else DESCRIPTION_LINES,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .animateContentSize()
            .padding(horizontal = 24.dp, vertical = 12.dp)
            .testTag(TAG_DESCRIPTION),
    )
}

@Composable
private fun Action(icon: Int, label: Int, tag: String, onClick: () -> Unit) {
    // Keep the book actions' 16 dp icon gap with Material's 12 dp list spacing.
    val iconPadding = with(LocalDensity.current) { (16.dp.roundToPx() - 12.dp.roundToPx()).toDp() }
    ListItem(
        leadingContent = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.padding(end = iconPadding)) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp).testTag(tag),
    ) { Text(stringResource(label)) }
}

private const val DESCRIPTION_LINES = 5

const val TAG_SHEET = "book-sheet"
const val TAG_DESCRIPTION = "book-description"
const val TAG_SHARE = "share-book"
const val TAG_REMOVE = "remove-book"
