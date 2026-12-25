package de.pandale.den.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.connectbot.terminal.VTermKey

internal const val EXTRA_KEYS_ROW_TAG = "extra-keys-row"

@Composable
fun ExtraKeysRow(viewModel: DenViewModel) {
    val state by viewModel.state.collectAsState()
    val config = state.extraKeys
    if (!config.enabled) {
        return
    }
    val keys = config.visibleKeys()
    if (keys.isEmpty()) {
        return
    }
    val modifiers = viewModel.modifiers
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 4.dp, end = 4.dp)
            .testTag(EXTRA_KEYS_ROW_TAG),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        keys.forEach { key ->
            when (key) {
                ExtraKey.CTRL -> ModifierKeyButton(
                    label = key.label,
                    state = modifiers.ctrl,
                    onTap = modifiers::tapCtrl,
                    onLongPress = modifiers::longPressCtrl,
                )
                ExtraKey.ALT -> ModifierKeyButton(
                    label = key.label,
                    state = modifiers.alt,
                    onTap = modifiers::tapAlt,
                    onLongPress = modifiers::longPressAlt,
                )
                ExtraKey.SHIFT -> ModifierKeyButton(
                    label = key.label,
                    state = modifiers.shift,
                    onTap = modifiers::tapShift,
                    onLongPress = modifiers::longPressShift,
                )
                else -> ExtraKeyButton(
                    label = key.label,
                    onClick = { viewModel.dispatchSpecialKey(key.keyCode()) },
                )
            }
        }
    }
}

private fun ExtraKey.keyCode(): Int = when (this) {
    ExtraKey.ESC -> VTermKey.ESCAPE
    ExtraKey.TAB -> VTermKey.TAB
    ExtraKey.UP -> VTermKey.UP
    ExtraKey.DOWN -> VTermKey.DOWN
    ExtraKey.LEFT -> VTermKey.LEFT
    ExtraKey.RIGHT -> VTermKey.RIGHT
    ExtraKey.HOME -> VTermKey.HOME
    ExtraKey.END -> VTermKey.END
    ExtraKey.PGUP -> VTermKey.PAGEUP
    ExtraKey.PGDN -> VTermKey.PAGEDOWN
    ExtraKey.DEL -> VTermKey.DEL
    ExtraKey.CTRL, ExtraKey.ALT, ExtraKey.SHIFT ->
        throw IllegalArgumentException("modifier keys use sticky state")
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
            .defaultMinSize(minHeight = 36.dp)
            .testTag("extra-key-$label")
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .background(containerColor)
            .padding(horizontal = 10.dp),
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
