package app.quokka.reader.access

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.TtsSpan
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.GridView
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionItemInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat
import androidx.customview.widget.ExploreByTouchHelper
import app.quokka.R
import app.quokka.reader.layout.BlockLayout
import app.quokka.reader.layout.FormulaSpan
import app.quokka.reader.layout.InlinePictureSpan
import app.quokka.reader.layout.NO_BREAK_SPACE
import app.quokka.reader.layout.Readable
import app.quokka.reader.layout.Tap
import app.quokka.reader.selection.TextPoint
import app.quokka.reader.selection.TextRange
import app.quokka.reader.viewport.Viewport
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What TalkBack needs from a view that draws a passage. Rows are pixels from the view's top. */
internal interface ReadingSurface {
    /** Blocks in the passage, or 0 while it isn't laid out. */
    val count: Int

    fun layout(index: Int): BlockLayout

    /** Where block [index] starts. Only cheap near the screen. */
    fun topOf(index: Int): Int

    /** The block under row [y], and the row inside it. */
    fun hit(y: Int): Viewport.Hit

    /** The blocks on screen. */
    val shown: IntRange

    /** The rows where the reader reads: below the status bar, above what covers the bottom. */
    val readingTop: Int
    val readingBottom: Int

    fun locale(index: Int): Locale

    /** Does what a tap on block [index] reaching [tap] does. */
    fun perform(tap: Tap, index: Int)

    val selected: TextRange?

    /** Selects [range], as a long-press does, or clears the selection. */
    fun select(range: TextRange?)

    /** Whether the view scrolls its own text; a passage in a sheet is scrolled by the sheet. */
    val scrolls: Boolean

    /** Scrolls by [dy] pixels toward the end, as the reader would, and returns how far it moved. */
    fun scroll(dy: Int): Int

    fun canScroll(forward: Boolean): Boolean
}

/**
 * The page as TalkBack reads it. Every block's [Readable]s are virtual views: paragraphs to read
 * and move through by character, word and line, headings, pictures by their descriptions, tables
 * cell by cell, and buttons. Links in the text are listed by TalkBack and followed by their spans.
 *
 * Reading on scrolls the book: when TalkBack reaches the last thing on screen it scrolls forward,
 * and what comes next lands on the reading line; whatever TalkBack moves to is brought on screen,
 * so the page follows the voice.
 */
internal class ReadingAccess(private val host: View, private val surface: ReadingSurface) : ExploreByTouchHelper(host) {
    private class Placed(val index: Int, val item: Int, val readable: Readable)

    /** Virtual view ids, one per readable TalkBack has met: block index and place in the block, packed. */
    private val ids = HashMap<Long, Int>()
    private val keys = ArrayList<Long>()

    /** Where TalkBack's reading controls are in the text of [cursorNode], in that node's characters; -1 before they move. */
    private var cursorNode = INVALID_ID
    private var cursor = -1
    private var segments: Segments? = null

    /** Where a selection made with the reading controls started, or -1. */
    private var anchor = -1

    /** The step the reading controls just took, for the event that tells TalkBack what to say. */
    private var traversal: Traversal? = null

    private class Traversal(val node: Int, val from: Int, val to: Int, val action: Int, val granularity: Int)

    private val manager = checkNotNull(host.context.getSystemService(AccessibilityManager::class.java))
    private val clipboard = checkNotNull(host.context.getSystemService(ClipboardManager::class.java))

    /** When a finger last explored the page; focus that follows a finger doesn't scroll the page under it. */
    private var lastHover = 0L

    private var movePending = false
    private val announceMove = Runnable { announceMoved() }

    private var provider: AccessibilityNodeProviderCompat? = null

    /** A new passage: every id and the reading controls' place start over. */
    fun reset() {
        ids.clear()
        keys.clear()
        forgetCursor()
        invalidateRoot()
    }

    /** Moves TalkBack's focus to the first thing block [index], or a block after it, reads: where a note that just opened starts. */
    fun focusFrom(index: Int) {
        for (block in index until surface.count) {
            val item = surface.layout(block).readables.indexOfFirst { it.isTopLevel }
            if (item < 0) continue
            getAccessibilityNodeProvider(host).performAction(idOf(block, item), AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            return
        }
    }

    /** Hover events from the host: a finger exploring the page. */
    fun hover(event: MotionEvent): Boolean {
        lastHover = SystemClock.uptimeMillis()
        return dispatchHoverEvent(event)
    }

    /** The text moved or was laid out again. TalkBack hears it at most every so often, as with any scrolling view. */
    fun moved() {
        if (!manager.isEnabled || movePending) return
        movePending = true
        host.postDelayed(announceMove, MOVE_EVENT_INTERVAL_MS)
    }

    private fun announceMoved() {
        host.removeCallbacks(announceMove)
        movePending = false
        if (!manager.isEnabled) return
        invalidateRoot()
        host.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
    }

    // region Ids

    private fun idOf(index: Int, item: Int): Int {
        val key = index.toLong() shl 32 or item.toLong()
        return ids.getOrPut(key) {
            keys += key
            keys.size - 1
        }
    }

    private fun placed(id: Int): Placed? {
        val key = keys.getOrNull(id) ?: return null
        val index = (key ushr 32).toInt()
        val item = key.toInt()
        if (index >= surface.count) return null
        val readable = surface.layout(index).readables.getOrNull(item) ?: return null
        return Placed(index, item, readable)
    }

    // endregion

    // region The tree

    override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
        if (surface.count == 0) return
        val shown = surface.shown
        if (shown.isEmpty()) return
        var top = surface.topOf(shown.first)
        for (index in shown) {
            val block = surface.layout(index)
            block.readables.forEachIndexed { item, readable ->
                val onScreen = top + readable.bounds.bottom > 0 && top + readable.bounds.top < host.height
                if (readable.isTopLevel && onScreen) virtualViewIds += idOf(index, item)
            }
            top += block.height
        }
    }

    override fun getVirtualViewAt(x: Float, y: Float): Int {
        if (surface.count == 0) return INVALID_ID
        val hit = surface.hit(y.roundToInt())
        val readables = surface.layout(hit.index).readables
        val px = x.roundToInt()
        // A cell before the table that holds it, then whatever holds the point, then the nearest above or below.
        val holding = readables.indices.filter { readables[it].bounds.contains(px, hit.y) }
        val item = holding.firstOrNull { !readables[it].isTopLevel }
            ?: holding.firstOrNull()
            ?: readables.indices.filter { readables[it].isTopLevel }.minByOrNull { verticalDistance(readables[it].bounds, hit.y) }
            ?: return INVALID_ID
        return idOf(hit.index, item)
    }

    override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
        if (!surface.scrolls || surface.count == 0) return
        node.className = ScrollView::class.java.name
        node.isScrollable = true
        if (surface.canScroll(forward = true)) {
            node.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
            node.addAction(AccessibilityActionCompat.ACTION_SCROLL_DOWN)
        }
        if (surface.canScroll(forward = false)) {
            node.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
            node.addAction(AccessibilityActionCompat.ACTION_SCROLL_UP)
        }
    }

    override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
        val placed = placed(virtualViewId)
        if (placed == null) {
            // TalkBack still holds an id from a passage that is gone.
            node.contentDescription = ""
            setBoundsInScreenFromBoundsInParent(node, Rect())
            return
        }
        val readable = placed.readable
        val shown = surface.shown
        val near = !shown.isEmpty() && placed.index in (shown.first - NEAR)..(shown.last + NEAR)
        if (surface.scrolls) node.addAction(AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN)
        val resources = host.resources
        when (readable) {
            is Readable.Text -> populateText(virtualViewId, placed, readable, node)
            is Readable.Picture -> {
                node.className = ImageView::class.java.name
                node.contentDescription = readable.alt
                if (readable.open != null) {
                    node.isClickable = true
                    node.addAction(AccessibilityActionCompat(AccessibilityNodeInfo.ACTION_CLICK, resources.getString(R.string.access_open_full_screen)))
                }
            }
            is Readable.Table -> {
                node.className = GridView::class.java.name
                node.contentDescription = resources.getString(R.string.access_table)
                node.setCollectionInfo(CollectionInfoCompat.obtain(readable.rows, readable.columns, false, CollectionInfoCompat.SELECTION_MODE_NONE))
                val readables = surface.layout(placed.index).readables
                var cell = placed.item + 1
                while (cell < readables.size && !readables[cell].isTopLevel) node.addChild(host, idOf(placed.index, cell++))
                if (readable.open != null) {
                    node.isClickable = true
                    node.addAction(AccessibilityActionCompat(AccessibilityNodeInfo.ACTION_CLICK, resources.getString(R.string.access_open_full_screen)))
                }
            }
            is Readable.Button -> {
                node.className = Button::class.java.name
                node.text = readable.label
                node.isClickable = true
                node.addAction(AccessibilityActionCompat.ACTION_CLICK)
            }
        }
        // A cell's bounds are in its table's, which ExploreByTouchHelper adds to place it; anything else's are in the view's.
        val parent = if (readable.isTopLevel) null else tableOf(placed).readable.bounds
        setBoundsInScreenFromBoundsInParent(
            node,
            when {
                !near -> Rect()
                parent != null -> Rect(readable.bounds).apply { offset(-parent.left, -parent.top) }
                else -> Rect(readable.bounds).apply { offset(0, surface.topOf(placed.index)) }
            },
        )
    }

    private fun populateText(id: Int, placed: Placed, text: Readable.Text, node: AccessibilityNodeInfoCompat) {
        node.className = TextView::class.java.name
        node.text = textOf(text)
        node.isHeading = text.heading
        node.movementGranularities = AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER or AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD or
            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE or AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH
        node.addAction(AccessibilityActionCompat.ACTION_NEXT_AT_MOVEMENT_GRANULARITY)
        node.addAction(AccessibilityActionCompat.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY)
        text.cell?.let { cell ->
            node.setCollectionItemInfo(CollectionItemInfoCompat.obtain(cell.row, cell.rowSpan, cell.column, cell.columnSpan, cell.header))
            node.setParent(host, idOf(placed.index, tableOf(placed).item))
        }
        if (!text.selectable) return
        node.isTextSelectable = true
        node.isLongClickable = true
        node.addAction(AccessibilityActionCompat(AccessibilityNodeInfo.ACTION_LONG_CLICK, host.resources.getString(R.string.access_select)))
        node.addAction(AccessibilityActionCompat.ACTION_SET_SELECTION)
        val selection = selectionIn(placed, text)
        if (selection != null) {
            node.setTextSelection(selection.start, selection.end)
            node.addAction(AccessibilityActionCompat.ACTION_COPY)
        } else if (id == cursorNode && cursor >= 0) {
            node.setTextSelection(cursor, cursor)
        }
    }

    override fun onPopulateEventForVirtualView(virtualViewId: Int, event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY -> traversal?.takeIf { it.node == virtualViewId }?.let { step ->
                event.fromIndex = step.from
                event.toIndex = step.to
                event.action = step.action
                event.movementGranularity = step.granularity
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> {
                val placed = placed(virtualViewId) ?: return
                val text = placed.readable as? Readable.Text ?: return
                val selection = selectionIn(placed, text)
                event.fromIndex = selection?.start ?: cursor
                event.toIndex = selection?.end ?: cursor
                event.itemCount = textOf(text).length
            }
            else -> Unit
        }
    }

    /**
     * The text a node reads: a list item's marker first, each picture in the line, a formula as
     * often as not, said as its description where it stands, and each formula in its own characters.
     */
    private fun textOf(text: Readable.Text): CharSequence {
        val content = text.piece.layout.text
        val pictures = (content as? Spanned)?.getSpans(0, content.length, InlinePictureSpan::class.java).orEmpty().filter { it.alt.isNotBlank() }
        val formulas = (content as? Spanned)?.getSpans(0, content.length, FormulaSpan::class.java).orEmpty()
        if (text.marker == null && pictures.isEmpty() && formulas.isEmpty()) return content
        val spoken = SpannableStringBuilder(content)
        for (picture in pictures) {
            spoken.setSpan(TtsSpan.TextBuilder(picture.alt).build(), spoken.getSpanStart(picture), spoken.getSpanEnd(picture), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (formula in formulas) {
            val start = spoken.getSpanStart(formula)
            spoken.removeSpan(formula)
            spoken.replace(start, start + formula.text.length, formula.text)
            // The space that keeps an operator on its line is an ordinary one to a listener.
            if (start > 0 && spoken[start - 1] == NO_BREAK_SPACE) spoken.replace(start - 1, start, " ")
            formula.spoken?.let { spoken.setSpan(TtsSpan.TextBuilder(it).build(), start, start + formula.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        return text.marker?.let { spoken.insert(0, "$it ") } ?: spoken
    }

    private fun prefix(text: Readable.Text) = text.marker?.let { it.length + 1 } ?: 0

    /** The point in the passage at character [offset] of [text]'s node. */
    private fun pointOf(placed: Placed, text: Readable.Text, offset: Int): TextPoint {
        val inPiece = (offset - prefix(text)).coerceIn(0, text.piece.layout.text.length)
        return TextPoint(placed.index, text.piece.start + inPiece)
    }

    /** The selection's part in [text], in its node's characters, or null when none of it is there. */
    private fun selectionIn(placed: Placed, text: Readable.Text): Segment? {
        val range = surface.selected?.takeIf { it.covers(placed.index) } ?: return null
        val piece = text.piece
        val start = max(range.startIn(placed.index), piece.start)
        val end = min(range.endIn(placed.index, Int.MAX_VALUE), piece.end)
        if (start >= end) return null
        return Segment(start - piece.start + prefix(text), end - piece.start + prefix(text))
    }

    // endregion

    // region Actions

    override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat {
        provider?.let { return it }
        val inner = checkNotNull(super.getAccessibilityNodeProvider(host))
        // Knowing where TalkBack's focus lands lets the page follow it.
        return object : AccessibilityNodeProviderCompat() {
            override fun createAccessibilityNodeInfo(virtualViewId: Int) = inner.createAccessibilityNodeInfo(virtualViewId)

            override fun findFocus(focus: Int) = inner.findFocus(focus)

            override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
                val done = inner.performAction(virtualViewId, action, arguments)
                if (done && action == AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS && virtualViewId != HOST_ID) focused(virtualViewId)
                return done
            }
        }.also { provider = it }
    }

    private fun focused(id: Int) {
        if (id != cursorNode) forgetCursor()
        cursorNode = id
        // Focus that follows a finger exploring the page doesn't move the page under it.
        if (SystemClock.uptimeMillis() - lastHover > HOVER_QUIET_MS) placed(id)?.let { reveal(it, it.readable.bounds.top, it.readable.bounds.bottom) }
    }

    private fun forgetCursor() {
        cursorNode = INVALID_ID
        cursor = -1
        anchor = -1
        segments = null
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, android.R.id.accessibilityActionScrollDown -> scroll(forward = true)
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollUp -> scroll(forward = false)
        else -> super.performAccessibilityAction(host, action, args)
    }

    override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        val placed = placed(virtualViewId) ?: return false
        val readable = placed.readable
        return when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> {
                val tap = when (readable) {
                    is Readable.Picture -> readable.open
                    is Readable.Table -> readable.open
                    is Readable.Button -> readable.tap
                    is Readable.Text -> null
                } ?: return false
                surface.perform(tap, placed.index)
                true
            }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> (readable as? Readable.Text)?.takeIf { it.selectable }?.let { selectAtCursor(virtualViewId, placed, it) } ?: false
            AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY -> {
                val text = readable as? Readable.Text ?: return false
                val granularity = granularityOf(arguments?.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT) ?: 0) ?: return false
                val extend = arguments?.getBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN) == true
                move(virtualViewId, placed, text, granularity, action, extend)
            }
            AccessibilityNodeInfo.ACTION_SET_SELECTION -> {
                val text = (readable as? Readable.Text)?.takeIf { it.selectable } ?: return false
                val start = arguments?.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, -1) ?: -1
                val end = arguments?.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, -1) ?: -1
                setSelection(virtualViewId, placed, text, start, end)
            }
            AccessibilityNodeInfo.ACTION_COPY -> {
                val text = readable as? Readable.Text ?: return false
                val selection = selectionIn(placed, text) ?: return false
                clipboard.setPrimaryClip(ClipData.newPlainText(null, textOf(text).substring(selection.start, selection.end)))
                true
            }
            android.R.id.accessibilityActionShowOnScreen -> {
                reveal(placed, readable.bounds.top, readable.bounds.bottom)
                true
            }
            else -> false
        }
    }

    /**
     * Scrolls on from what TalkBack is reading, which lands on the reading line, so reading on
     * continues with what the reader sees; with nothing in focus, by a screen.
     */
    private fun scroll(forward: Boolean): Boolean {
        if (!surface.scrolls || !surface.canScroll(forward)) return false
        val page = max(1, (surface.readingBottom - surface.readingTop) * 9 / 10)
        val next = accessibilityFocusedVirtualViewId.takeIf { it != INVALID_ID }?.let { neighbour(it, forward) }
        val toNext = next?.let { surface.topOf(it.index) + it.readable.bounds.top - surface.readingTop }?.takeIf { if (forward) it > 0 else it < 0 }
        val moved = surface.scroll(toNext ?: if (forward) page else -page)
        announceMoved()
        return moved != 0
    }

    /** The readable after (or before) the one with [id], skipping a table's cells and blocks that read nothing. */
    private fun neighbour(id: Int, forward: Boolean): Placed? {
        val placed = placed(id) ?: return null
        var readables = surface.layout(placed.index).readables
        var item = placed.item
        // A cell's neighbours are its table's.
        if (!placed.readable.isTopLevel) item = tableOf(placed).item
        item = if (forward) (item + 1 until readables.size).firstOrNull { readables[it].isTopLevel } ?: -1 else (item - 1 downTo 0).firstOrNull { readables[it].isTopLevel } ?: -1
        if (item >= 0) return Placed(placed.index, item, readables[item])
        val blocks = if (forward) placed.index + 1 until min(surface.count, placed.index + LOOK_AHEAD) else placed.index - 1 downTo max(0, placed.index - LOOK_AHEAD)
        for (index in blocks) {
            readables = surface.layout(index).readables
            item = if (forward) readables.indexOfFirst { it.isTopLevel } else readables.indexOfLast { it.isTopLevel }
            if (item >= 0) return Placed(index, item, readables[item])
        }
        return null
    }

    /**
     * Brings rows [top] to [bottom] of [placed]'s block on screen, when they aren't: its start goes
     * to the reading line. What is already on screen stays put.
     */
    private fun reveal(placed: Placed, top: Int, bottom: Int) {
        if (!surface.scrolls) return
        val blockTop = surface.topOf(placed.index)
        if (blockTop + top >= surface.readingTop && blockTop + bottom <= surface.readingBottom) return
        if (surface.scroll(blockTop + top - surface.readingTop) != 0) announceMoved()
    }

    /** Keeps the line holding [offset] of [text]'s node on screen, scrolling as little as it takes. */
    private fun keepLineShown(placed: Placed, text: Readable.Text, offset: Int) {
        if (!surface.scrolls) return
        val layout = text.piece.layout
        val line = layout.getLineForOffset((offset - prefix(text)).coerceIn(0, layout.text.length))
        val blockTop = surface.topOf(placed.index) + text.piece.y
        val lineTop = blockTop + layout.getLineTop(line)
        val lineBottom = blockTop + layout.getLineBottom(line)
        val dy = when {
            lineTop < surface.readingTop -> lineTop - surface.readingTop
            lineBottom > surface.readingBottom -> min(lineBottom - surface.readingBottom, lineTop - surface.readingTop)
            else -> 0
        }
        if (dy != 0 && surface.scroll(dy) != 0) announceMoved()
    }

    private fun move(id: Int, placed: Placed, text: Readable.Text, granularity: Granularity, action: Int, extend: Boolean): Boolean {
        if (id != cursorNode) forgetCursor()
        cursorNode = id
        val content = textOf(text).toString()
        val segments = segments ?: Segments(content, surface.locale(placed.index), lineStarts(text)).also { segments = it }
        val forward = action == AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
        val from = if (cursor >= 0) cursor else if (forward) 0 else content.length
        val step = (if (forward) segments.following(granularity, from) else segments.preceding(granularity, from)) ?: return false
        cursor = if (forward) step.end else step.start
        if (extend && text.selectable) {
            if (anchor < 0) anchor = from
            surface.select(if (anchor == cursor) null else TextRange(pointOf(placed, text, min(anchor, cursor)), pointOf(placed, text, max(anchor, cursor))))
            sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        } else {
            anchor = -1
        }
        traversal = Traversal(id, step.start, step.end, action, granularityCode(granularity))
        sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY)
        traversal = null
        keepLineShown(placed, text, if (forward) step.end - 1 else step.start)
        return true
    }

    private fun lineStarts(text: Readable.Text): IntArray {
        val layout = text.piece.layout
        return IntArray(layout.lineCount) { line -> if (line == 0) 0 else prefix(text) + layout.getLineStart(line) }
    }

    private fun setSelection(id: Int, placed: Placed, text: Readable.Text, start: Int, end: Int): Boolean {
        val length = textOf(text).length
        if (start !in 0..length || end !in 0..length) return false
        if (start == end) {
            if (selectionIn(placed, text) != null) surface.select(null)
            cursorNode = id
            cursor = start
            anchor = -1
        } else {
            surface.select(TextRange(pointOf(placed, text, min(start, end)), pointOf(placed, text, max(start, end))))
        }
        sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        return true
    }

    /**
     * A long-press on text: the word TalkBack's reading controls are on, as a finger's long-press
     * selects the word under it, or the whole paragraph when they haven't moved in it. The
     * selection sheet then offers what fits, as it does for a finger.
     */
    private fun selectAtCursor(id: Int, placed: Placed, text: Readable.Text): Boolean {
        val content = textOf(text).toString()
        val word = if (id == cursorNode && cursor >= 0) {
            (segments ?: Segments(content, surface.locale(placed.index), lineStarts(text))).at(Granularity.WORD, cursor)
        } else {
            null
        }
        val whole = Segment(prefix(text), content.length)
        val chosen = word ?: whole
        if (chosen.start >= chosen.end) return false
        surface.select(TextRange(pointOf(placed, text, chosen.start), pointOf(placed, text, chosen.end)))
        sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        return true
    }

    // endregion

    private val Readable.isTopLevel get() = !(this is Readable.Text && cell != null)

    /** The table a cell belongs to: the one before it in its block. */
    private fun tableOf(cell: Placed): Placed {
        val readables = surface.layout(cell.index).readables
        val item = readables.subList(0, cell.item).indexOfLast { it is Readable.Table }
        return Placed(cell.index, item, readables[item])
    }

    private fun verticalDistance(bounds: Rect, y: Int) = if (y < bounds.top) bounds.top - y else if (y > bounds.bottom) y - bounds.bottom else 0

    private fun granularityOf(code: Int) = when (code) {
        AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER -> Granularity.CHARACTER
        AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD -> Granularity.WORD
        AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE -> Granularity.LINE
        AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH -> Granularity.PARAGRAPH
        else -> null
    }

    private fun granularityCode(granularity: Granularity) = when (granularity) {
        Granularity.CHARACTER -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER
        Granularity.WORD -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
        Granularity.LINE -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE
        Granularity.PARAGRAPH -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH
    }

    private companion object {
        /** Blocks this far from the screen still get their real place; further ones are simply off screen. */
        const val NEAR = 4

        /** How many blocks that read nothing (breaks, hidden figures) reading on may pass. */
        const val LOOK_AHEAD = 64

        /** How long after a finger explored the page TalkBack's focus is taken to follow the finger. */
        const val HOVER_QUIET_MS = 600L

        /** How often TalkBack hears that the text moved while it keeps moving: as often as the platform tells it about any scrolling view. */
        const val MOVE_EVENT_INTERVAL_MS = 100L
    }
}
