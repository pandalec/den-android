package de.pandale.den.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.connectbot.terminal.VTermKey

@Composable
fun ExtraKeysRow(viewModel: DenViewModel) {
    val modifiers = viewModel.modifiers
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 4.dp, top = 4.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExtraKeyButton(label = "ESC", onClick = { viewModel.dispatchSpecialKey(VTermKey.ESCAPE) })
        ExtraKeyButton(label = "TAB", onClick = { viewModel.dispatchSpecialKey(VTermKey.TAB) })
        ModifierKeyButton(
            label = "CTRL",
            state = modifiers.ctrl,
            onTap = modifiers::tapCtrl,
            onLongPress = modifiers::longPressCtrl,
        )
        ModifierKeyButton(
            label = "ALT",
            state = modifiers.alt,
            onTap = modifiers::tapAlt,
            onLongPress = modifiers::longPressAlt,
        )
        ModifierKeyButton(
            label = "SHIFT",
            state = modifiers.shift,
            onTap = modifiers::tapShift,
            onLongPress = modifiers::longPressShift,
        )
        ExtraKeyButton(label = "UP", onClick = { viewModel.dispatchSpecialKey(VTermKey.UP) })
        ExtraKeyButton(label = "DOWN", onClick = { viewModel.dispatchSpecialKey(VTermKey.DOWN) })
        ExtraKeyButton(label = "LEFT", onClick = { viewModel.dispatchSpecialKey(VTermKey.LEFT) })
        ExtraKeyButton(label = "RIGHT", onClick = { viewModel.dispatchSpecialKey(VTermKey.RIGHT) })
        ExtraKeyButton(label = "HOME", onClick = { viewModel.dispatchSpecialKey(VTermKey.HOME) })
        ExtraKeyButton(label = "END", onClick = { viewModel.dispatchSpecialKey(VTermKey.END) })
        ExtraKeyButton(label = "PGUP", onClick = { viewModel.dispatchSpecialKey(VTermKey.PAGEUP) })
        ExtraKeyButton(label = "PGDN", onClick = { viewModel.dispatchSpecialKey(VTermKey.PAGEDOWN) })
        ExtraKeyButton(label = "DEL", onClick = { viewModel.dispatchSpecialKey(VTermKey.DEL) })
    }
}

@Composable
private fun ExtraKeyButton(label: String, onClick: () -> Unit) {
    KeyCap(
        label = label,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        onClick = onClick,
    )
}

@Composable
private fun ModifierKeyButton(
    label: String,
    state: StickyState,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val containerColor = when (state) {
        StickyState.OFF -> MaterialTheme.colorScheme.surface
        StickyState.ONCE -> MaterialTheme.colorScheme.primaryContainer
        StickyState.LOCKED -> MaterialTheme.colorScheme.primary
    }
    val contentColor = when (state) {
        StickyState.OFF -> MaterialTheme.colorScheme.onSurface
        StickyState.ONCE -> MaterialTheme.colorScheme.onPrimaryContainer
        StickyState.LOCKED -> MaterialTheme.colorScheme.onPrimary
    }
    KeyCap(
        label = label,
        containerColor = containerColor,
        contentColor = contentColor,
        onClick = onTap,
        onLongClick = onLongPress,
    )
}

@Composable
private fun KeyCap(
    label: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .background(containerColor)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
