package com.nesoi.seerr.android.ui.browse

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nesoi.seerr.android.R
import com.nesoi.seerr.android.media.BrowseModel
import com.nesoi.seerr.android.media.SavedFilter

/** Rename, reorder (drag the handle) or delete the tab's saved filters. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageSavedFilters(model: BrowseModel, onDismiss: () -> Unit) {
    val saved by model.saved.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<SavedFilter?>(null) }
    val listState = rememberLazyListState()
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val moveUp = stringResource(R.string.filters_move_up)
    val moveDown = stringResource(R.string.filters_move_down)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.filters_manage_title), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            if (saved.isEmpty()) {
                Text(stringResource(R.string.filters_manage_empty), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(state = listState) {
                items(saved, key = { it.id }) { filter ->
                    val isDragging = draggingId == filter.id
                    val index = saved.indexOf(filter)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (isDragging) Modifier.zIndex(1f).graphicsLayer { translationY = dragOffset } else Modifier.animateItem())
                            .semantics {
                                customActions = listOf(
                                    CustomAccessibilityAction(moveUp) { model.move(index, index - 1); true },
                                    CustomAccessibilityAction(moveDown) { model.move(index, index + 1); true },
                                )
                            }
                            .padding(start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(48.dp).pointerInput(filter.id) {
                                detectDragGestures(
                                    onDragStart = { draggingId = filter.id; dragOffset = 0f },
                                    onDragEnd = { draggingId = null; dragOffset = 0f },
                                    onDragCancel = { draggingId = null; dragOffset = 0f },
                                ) { change, amount ->
                                    change.consume()
                                    dragOffset += amount.y
                                    val rows = listState.layoutInfo.visibleItemsInfo
                                    val current = rows.firstOrNull { it.key == filter.id } ?: return@detectDragGestures
                                    val middle = current.offset + dragOffset + current.size / 2
                                    val target = rows.firstOrNull { it.key != filter.id && middle >= it.offset && middle < it.offset + it.size }
                                    if (target != null) {
                                        model.move(current.index, target.index)
                                        // The row now sits where the target was; keep it under the finger.
                                        dragOffset += current.offset - target.offset
                                    }
                                }
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.DragHandle, contentDescription = stringResource(R.string.filters_reorder), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(filter.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { renaming = filter }) { Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.filters_rename)) }
                        IconButton(onClick = { model.delete(filter.id) }) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.filters_delete)) }
                    }
                }
            }
        }
    }
    renaming?.let { filter ->
        NameDialog(
            title = stringResource(R.string.filters_rename_title),
            initial = filter.name,
            onDismiss = { renaming = null },
            onConfirm = { model.rename(filter.id, it); renaming = null },
        )
    }
}
