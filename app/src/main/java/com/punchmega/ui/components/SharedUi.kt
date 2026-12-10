package com.punchmega.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

internal fun formatSize(bytes: Long): String = when { bytes >= 1_073_741_824 -> "%.2f GB".format(bytes / 1_073_741_824.0); bytes >= 1_048_576 -> "%.2f MB".format(bytes / 1_048_576.0); bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0); else -> "$bytes B" }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable internal fun ConnectedChoices(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, option ->
            ToggleButton(checked = selected == option, onCheckedChange = { onSelect(option) }, shapes = when (i) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }) { Text(option, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable internal fun ThemeChoices(selected: String, onSelect: (String) -> Unit) {
    val modes = listOf("System", "Light", "Dark")
    val icons = listOf(Icons.Default.SettingsBrightness, Icons.Default.LightMode, Icons.Default.DarkMode)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        modes.forEachIndexed { i, mode ->
            ToggleButton(checked = mode == selected, onCheckedChange = { onSelect(mode) }, shapes = when (i) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                modes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }) { Icon(icons[i], null); Spacer(Modifier.width(4.dp)); Text(mode, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable internal fun BoxScope.ScrollControls(
    state: LazyListState,
    logicalCount: Int = state.layoutInfo.totalItemsCount,
    logicalIndex: Int = state.firstVisibleItemIndex,
    onScrub: ((Int) -> Unit)? = null,
    onTop: (() -> Unit)? = null,
    onBottom: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var trackHeight by remember { mutableIntStateOf(0) }
    var scrubJob by remember { mutableStateOf<Job?>(null) }
    val count = logicalCount
    val currentOnScrub = rememberUpdatedState(onScrub)
    LaunchedEffect(state.isScrollInProgress, dragging) {
        if (state.isScrollInProgress || dragging) visible = true else { delay(2000); visible = false }
    }
    if (count >= 25 && (visible || dragging)) {
        val tint = MaterialTheme.colorScheme.primary
        Canvas(Modifier.align(Alignment.CenterEnd).width(24.dp).fillMaxHeight().onSizeChanged { trackHeight = it.height }
            .pointerInput(count, trackHeight) {
                fun scrub(y: Float) {
                    if (trackHeight > 0) {
                        val index = ((y / trackHeight).coerceIn(0f, 1f) * (count - 1)).toInt()
                        val callback = currentOnScrub.value
                        if (callback != null) callback(index) else { scrubJob?.cancel(); scrubJob = scope.launch { state.scrollToItem(index) } }
                    }
                }
                detectDragGestures(onDragStart = { dragging = true; scrub(it.y) }, onDragEnd = { dragging = false }, onDragCancel = { dragging = false }) { change, _ -> scrub(change.position.y); change.consume() }
            }) {
                val thumb = 48.dp.toPx().coerceAtMost(size.height)
                val fraction = logicalIndex.toFloat() / (count - 1).coerceAtLeast(1)
                drawRoundRect(tint, topLeft = Offset(size.width - 8.dp.toPx(), (size.height - thumb) * fraction), size = Size(6.dp.toPx(), thumb), cornerRadius = CornerRadius(3.dp.toPx()))
            }
        Column(Modifier.align(Alignment.BottomEnd).padding(end = 28.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (logicalIndex > 0) SmallFloatingActionButton(onClick = { if (onTop != null) onTop() else scope.launch { state.scrollToItem(0) } }) { Icon(Icons.Default.KeyboardArrowUp, "Scroll to top") }
            if (logicalIndex < count - 1) SmallFloatingActionButton(onClick = { if (onBottom != null) onBottom() else scope.launch { state.scrollToItem(count - 1) } }) { Icon(Icons.Default.KeyboardArrowDown, "Scroll to bottom") }
        }
    }
}
