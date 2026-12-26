package de.pandale.den.android.ui

import org.connectbot.terminal.VTermKey

enum class ExtraKey(val label: String) {
    ESC("ESC"),
    TAB("TAB"),
    CTRL("CTRL"),
    ALT("ALT"),
    SHIFT("SHIFT"),
    UP("UP"),
    DOWN("DOWN"),
    LEFT("LEFT"),
    RIGHT("RIGHT"),
    HOME("HOME"),
    END("END"),
    PGUP("PGUP"),
    PGDN("PGDN"),
    DEL("DEL"),
    SELECT("SEL"),
    COPY("COPY"),
    PASTE("PASTE"),
}

data class ExtraKeysConfig(
    val enabled: Boolean = true,
    val order: List<ExtraKey> = ExtraKey.entries.toList(),
    val visible: Set<ExtraKey> = ExtraKey.entries.toSet(),
) {
    init {
        require(order.size == ExtraKey.entries.size)
        require(order.toSet() == ExtraKey.entries.toSet())
        require(visible.all { it in order })
    }

    fun visibleKeys(): List<ExtraKey> = order.filter { it in visible }

    fun withVisibility(key: ExtraKey, shown: Boolean): ExtraKeysConfig = copy(
        visible = if (shown) visible + key else visible - key,
    )

    fun move(key: ExtraKey, targetIndex: Int): ExtraKeysConfig {
        val currentIndex = order.indexOf(key)
        require(currentIndex >= 0)
        require(targetIndex in order.indices)
        if (currentIndex == targetIndex) {
            return this
        }
        val updated = order.toMutableList()
        updated.add(targetIndex, updated.removeAt(currentIndex))
        return copy(order = updated)
    }

    companion object {
        fun decode(enabled: Boolean, orderText: String?, visibleText: String?): ExtraKeysConfig {
            val savedOrder = parseOrderNames(orderText)
            val order = savedOrder?.let { it + ExtraKey.entries.filter { key -> key !in it } }
                ?: ExtraKey.entries.toList()
            val savedVisible = parseVisible(visibleText)
            val visible = when {
                savedVisible == null -> order.toSet()
                savedOrder == null -> savedVisible
                else -> savedVisible + ExtraKey.entries.filter { key -> key !in savedOrder }
            }
            return try {
                ExtraKeysConfig(enabled, order, visible)
            } catch (_: IllegalArgumentException) {
                ExtraKeysConfig(enabled)
            }
        }

        fun encodeOrder(order: List<ExtraKey>): String = order.joinToString(",") { it.name }

        fun encodeVisible(visible: Set<ExtraKey>): String =
            ExtraKey.entries.filter { it in visible }.joinToString(",") { it.name }

        private fun parseOrderNames(text: String?): List<ExtraKey>? {
            if (text == null) {
                return null
            }
            val parsed = text.split(',').map { name ->
                ExtraKey.entries.firstOrNull { it.name == name } ?: return null
            }
            return parsed.takeIf { it.toSet().size == it.size }
        }

        private fun parseVisible(text: String?): Set<ExtraKey>? {
            if (text == null) {
                return null
            }
            if (text.isEmpty()) {
                return emptySet()
            }
            return text.split(',').mapTo(HashSet()) { name ->
                ExtraKey.entries.firstOrNull { it.name == name } ?: return null
            }
        }
    }
}

internal fun ExtraKey.keyCode(): Int? = when (this) {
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
    ExtraKey.CTRL, ExtraKey.ALT, ExtraKey.SHIFT,
    ExtraKey.SELECT, ExtraKey.COPY, ExtraKey.PASTE -> null
}
