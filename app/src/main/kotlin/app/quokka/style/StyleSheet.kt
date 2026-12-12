package app.quokka.style

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.paddingFromBaseline
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.quokka.QuokkaApp
import app.quokka.R

/**
 * The reader's style, all of it on one sheet: a swatch for each typeface, set in its own face,
 * light or dark, and how to change the size. A tap sets the page behind the sheet again at once,
 * so the reader sees their own page in the new face or theme, at the same line. The sheet leaves
 * the page undimmed for that.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun StyleSheet(style: ReadingStyle, onDismiss: () -> Unit) {
    val face by style.face.collectAsState()
    val theme by style.theme.collectAsState()
    val fonts = QuokkaApp.of(LocalContext.current).fonts
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        shape = SheetShape,
        containerColor = sheetContainerColor(),
        scrimColor = Color.Transparent,
        dragHandle = { SheetDragHandle() },
        modifier = Modifier.modalSheetShadow(sheet).semantics { testTagsAsResourceId = true }.testTag(TAG_SHEET),
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (each in Face.entries) {
                    Swatch(each, fonts.of(each), selected = each == face, onClick = { style.choose(each) }, Modifier.weight(1f))
                }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                for ((index, each) in Theme.entries.withIndex()) {
                    SegmentedButton(
                        selected = each == theme,
                        onClick = { style.choose(each) },
                        shape = SegmentedButtonDefaults.itemShape(index, Theme.entries.size),
                        modifier = Modifier.testTag(tagOf(each)),
                    ) {
                        Text(stringResource(each.label))
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(painterResource(R.drawable.ic_pinch), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.pinch_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Credit where the faces are shown, as the dictionary's is under its definitions.
            Text(
                stringResource(R.string.typeface_attribution),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
    }
}

/** A typeface to choose: "Aa" and its name, set in the face itself, as large as every other face's. */
@Composable
private fun Swatch(face: Face, fonts: FaceFonts, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val family = remember(fonts) { FontFamily(fonts.family) }
    val shape = RoundedCornerShape(16.dp)
    val scheme = MaterialTheme.colorScheme
    val unselected = sheetControlSurfaceColor()
    val unselectedBorder = surfaceEdgeColor().copy(alpha = 0.7f)
    val container by animateColorAsState(if (selected) scheme.secondaryContainer else unselected, label = "swatch")
    val border by animateColorAsState(if (selected) scheme.primary else unselectedBorder, label = "swatch border")
    val borderWidth = if (selected) 2.dp else 1.dp
    val content = if (selected) scheme.onSecondaryContainer else scheme.onSurface
    // Each line sits on a baseline at the same height in every swatch, whatever the face's own spacing.
    Box(
        modifier
            .height(SWATCH_HEIGHT)
            .clip(shape)
            .background(container)
            .border(borderWidth, border, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp)
            .testTag(tagOf(face)),
    ) {
        Text(
            "Aa",
            fontFamily = family,
            fontSize = SAMPLE_SIZE * fonts.sizeScale,
            color = content,
            modifier = Modifier.align(Alignment.TopCenter).paddingFromBaseline(top = SAMPLE_BASELINE).clearAndSetSemantics {},
        )
        Text(
            stringResource(face.label),
            style = MaterialTheme.typography.labelLarge,
            fontFamily = family,
            fontSize = MaterialTheme.typography.labelLarge.fontSize * fonts.sizeScale,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopCenter).paddingFromBaseline(top = NAME_BASELINE),
        )
    }
}

/** The bottom bar's button that opens [StyleSheet]. */
@Composable
fun StyleButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag(TAG_BUTTON)) {
        Icon(painterResource(R.drawable.ic_style), contentDescription = stringResource(R.string.style))
    }
}

fun tagOf(face: Face) = "face-${face.name.lowercase()}"

fun tagOf(theme: Theme) = "theme-${theme.name.lowercase()}"

private val SAMPLE_SIZE = 28.sp
private val SWATCH_HEIGHT = 96.dp
private val SAMPLE_BASELINE = 50.dp
private val NAME_BASELINE = 78.dp

const val TAG_SHEET = "style-sheet"
const val TAG_BUTTON = "style"
