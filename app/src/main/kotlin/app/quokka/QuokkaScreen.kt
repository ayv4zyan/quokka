package app.quokka

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.quokka.library.CantOpenSheet
import app.quokka.library.LibraryScreen
import app.quokka.library.Shelf
import app.quokka.reader.Opening
import app.quokka.reader.Reader
import app.quokka.reader.ReaderViewModel
import app.quokka.reader.Screen
import app.quokka.style.QuokkaTheme
import app.quokka.style.surfaceEdgeColor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The whole app: the book being read, with the library one back gesture behind it.
 *
 * The library and the reader are two layers. Leaving a book, the reader's layer shrinks toward a
 * card and fades, showing the library under it; a predictive back gesture holds it part way, the
 * way leaving any screen of the phone does. A book opened from the library rises out of it.
 */
@Composable
fun QuokkaScreen(viewModel: ReaderViewModel) {
    QuokkaTheme {
        val shelf = QuokkaApp.of(LocalContext.current).shelf
        val screen by viewModel.screen.collectAsState()
        val grid = rememberLazyGridState()
        val scope = rememberCoroutineScope()
        // Registered whatever shows, so books picked just before the system stopped the app still arrive when it comes back.
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) shelf.add(uris)
        }

        // How far the reader has gone toward the library: 0 reading, PEEK at the end of a back gesture, 1 gone.
        val away = remember { Animatable(0f) }
        var edge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
        val reading = screen as? Screen.Reading
        val leave: () -> Unit = {
            scope.launch {
                away.animateTo(1f, tween(LEAVE_MS, easing = EmphasizedAccelerate))
                viewModel.close()
            }
        }

        // Composed before the reader's own back handlers, so they come first: back undoes a jump
        // and hides the chrome before it leaves the book.
        BackHandler(enabled = screen == Screen.Opening, onBack = viewModel::close)
        PredictiveBackHandler(enabled = reading != null) { gesture ->
            try {
                gesture.collect { event ->
                    edge = event.swipeEdge
                    away.snapTo(event.progress * PEEK)
                }
                away.animateTo(1f, tween(LEAVE_MS, easing = EmphasizedDecelerate))
                viewModel.close()
            } catch (e: CancellationException) {
                scope.launch { away.animateTo(0f, tween(RETURN_MS, easing = EmphasizedDecelerate)) }
                throw e
            }
        }

        Box(Modifier.fillMaxSize()) {
            val libraryShows by remember { derivedStateOf { away.value > 0f } }
            if (screen == Screen.Library || (reading != null && libraryShows)) {
                LibraryScreen(
                    shelf = shelf,
                    grid = grid,
                    visible = screen == Screen.Library,
                    onRetry = viewModel::openLast,
                    onOpen = { book ->
                        // The book will rise out of the library, so it starts all the way away, before its first frame.
                        scope.launch(start = CoroutineStart.UNDISPATCHED) { away.snapTo(1f) }
                        viewModel.open(book.id, book.title)
                    },
                    onAdd = { picker.launch(arrayOf(EPUB_TYPE)) },
                )
            }
            if (reading != null) {
                key(reading.book.id) {
                    LaunchedEffect(Unit) { if (away.value > 0f) away.animateTo(0f, tween(ENTER_MS, easing = EmphasizedDecelerate)) }
                    val cardEdge = surfaceEdgeColor()
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val a = away.value
                                val held = (a / PEEK).coerceAtMost(1f)
                                val gone = ((a - PEEK) / (1f - PEEK)).coerceAtLeast(0f)
                                val scale = 1f - HELD_SHRINK * held - GONE_SHRINK * gone
                                scaleX = scale
                                scaleY = scale
                                translationX = (if (edge == BackEventCompat.EDGE_LEFT) 1 else -1) * held * SHIFT.toPx()
                                alpha = 1f - gone
                                shape = RoundedCornerShape(CORNER * held)
                                clip = a > 0f
                                shadowElevation = ELEVATION.toPx() * held
                            }
                            .drawWithContent {
                                drawContent()
                                val held = (away.value / PEEK).coerceAtMost(1f)
                                if (held > 0f && cardEdge.alpha > 0f) {
                                    val stroke = 1.dp.toPx()
                                    val half = stroke / 2f
                                    val r = (CORNER.toPx() * held - half).coerceAtLeast(0f)
                                    drawRoundRect(
                                        color = cardEdge.copy(alpha = cardEdge.alpha * held),
                                        topLeft = Offset(half, half),
                                        size = Size(size.width - stroke, size.height - stroke),
                                        cornerRadius = CornerRadius(r, r),
                                        style = Stroke(stroke),
                                    )
                                }
                            },
                    ) {
                        Reader(reading.book, viewModel, onLibrary = leave, leaving = libraryShows)
                    }
                }
            }
            if (screen == Screen.Opening) Opening()
        }

        CantOpen(shelf)
    }
}

/** Why a file the reader opened or added can't be read, over whatever is on screen. */
@Composable
private fun CantOpen(shelf: Shelf) {
    val state by shelf.state.collectAsState()
    CantOpenSheet(state.cantOpen, onDismiss = shelf::dismissCantOpen)
}

private const val EPUB_TYPE = "application/epub+zip"

/** How far a back gesture takes the reader toward the library before it is let go. */
private const val PEEK = 0.5f

/** How much the reader's layer shrinks while a back gesture holds it, as Android's own back does, and then as it leaves. */
private const val HELD_SHRINK = 0.1f
private const val GONE_SHRINK = 0.05f
private val SHIFT = 8.dp
private val CORNER = 28.dp
private val ELEVATION = 8.dp

// Material 3 emphasized motion.
private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
private const val LEAVE_MS = 300
private const val ENTER_MS = 400
private const val RETURN_MS = 250
