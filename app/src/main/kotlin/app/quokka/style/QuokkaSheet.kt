package app.quokka.style

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A hidden sheet rises to its content, with Material's 56 dp distance and 125 dp/s velocity thresholds. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberQuokkaSheetState(skipPartial: Boolean = true): SheetState = rememberBottomSheetState(
    initialValue = SheetValue.Hidden,
    enabledValues = if (skipPartial) FullSheetValues else PartialSheetValues,
)

@OptIn(ExperimentalMaterial3Api::class)
private val FullSheetValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
@OptIn(ExperimentalMaterial3Api::class)
private val PartialSheetValues = FullSheetValues + SheetValue.PartiallyExpanded

/** A modal sheet for secondary actions and lists. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuokkaSheet(
    onDismiss: () -> Unit,
    tag: String,
    sheet: SheetState = rememberQuokkaSheetState(),
    scrim: Color = BottomSheetDefaults.ScrimColor,
    containerColor: Color = sheetContainerColor(),
    windowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets },
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.modalSheetShadow(sheet).quokkaSheetTag(tag),
        sheetState = sheet,
        shape = SheetShape,
        containerColor = containerColor,
        scrimColor = scrim,
        dragHandle = { SheetDragHandle() },
        contentWindowInsets = windowInsets,
        content = content,
    )
}

/** An in-window sheet that keeps the passage behind it interactive. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuokkaSheetScaffold(
    sheet: SheetState,
    body: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    peekHeight: Dp = 0.dp,
    containerColor: Color = sheetContainerColor(),
    dragHandleModifier: Modifier = Modifier,
    overlay: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    BottomSheetScaffold(
        sheetContent = content,
        modifier = modifier,
        scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheet),
        sheetPeekHeight = peekHeight,
        sheetShape = SheetShape,
        sheetContainerColor = containerColor,
        sheetShadowElevation = 0.dp,
        sheetDragHandle = { SheetDragHandle(dragHandleModifier) },
        containerColor = Color.Transparent,
        content = {
            Box {
                body()
                SheetBackdropShadow(sheet)
                overlay()
            }
        },
    )
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.quokkaSheetTag(tag: String): Modifier = semantics { testTagsAsResourceId = true }.testTag(tag)
