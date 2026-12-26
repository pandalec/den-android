package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtraKeysConfigTest {
    @Test
    fun visibilityAndMovePreserveTheFullOrder() {
        val config = ExtraKeysConfig()
            .withVisibility(ExtraKey.ESC, false)
            .move(ExtraKey.DEL, 0)
            .move(ExtraKey.TAB, 3)

        assertEquals(ExtraKey.DEL, config.order.first())
        assertEquals(ExtraKey.TAB, config.order[3])
        assertEquals(ExtraKey.entries.size, config.order.size)
        assertFalse(ExtraKey.ESC in config.visible)
        assertFalse(ExtraKey.ESC in config.visibleKeys())
        assertEquals(config.order.filter { it in config.visible }, config.visibleKeys())
    }

    @Test
    fun persistenceRoundTripIncludesDisabledAndEmptyVisibility() {
        val config = ExtraKeysConfig(
            enabled = false,
            order = ExtraKey.entries.reversed(),
            visible = emptySet(),
        )

        val decoded = ExtraKeysConfig.decode(
            config.enabled,
            ExtraKeysConfig.encodeOrder(config.order),
            ExtraKeysConfig.encodeVisible(config.visible),
        )

        assertEquals(config, decoded)
        assertTrue(decoded.visibleKeys().isEmpty())
    }

    @Test
    fun corruptPersistenceFallsBackWithoutLosingEnabledState() {
        val decoded = ExtraKeysConfig.decode(
            enabled = false,
            orderText = "ESC,ESC,NOT_A_KEY",
            visibleText = "NOT_A_KEY",
        )

        assertFalse(decoded.enabled)
        assertEquals(ExtraKey.entries.toList(), decoded.order)
        assertEquals(ExtraKey.entries.toSet(), decoded.visible)
    }

    @Test
    fun configSavedBeforeActionKeysGainThemAsVisible() {
        val legacyOrder = ExtraKey.entries.filter { it != ExtraKey.SELECT && it != ExtraKey.COPY && it != ExtraKey.PASTE }
        val legacyVisible = legacyOrder.filter { it != ExtraKey.DEL }.toSet()

        val decoded = ExtraKeysConfig.decode(
            enabled = true,
            orderText = legacyOrder.joinToString(",") { it.name },
            visibleText = legacyVisible.joinToString(",") { it.name },
        )

        assertEquals(ExtraKey.entries.toList(), decoded.order)
        assertTrue(ExtraKey.SELECT in decoded.visible)
        assertTrue(ExtraKey.COPY in decoded.visible)
        assertTrue(ExtraKey.PASTE in decoded.visible)
        assertFalse(ExtraKey.DEL in decoded.visible)
    }

    @Test
    fun currentConfigKeepsExactVisibilityChoices() {
        val visible = ExtraKey.entries.toSet() - ExtraKey.DEL - ExtraKey.COPY

        val decoded = ExtraKeysConfig.decode(
            enabled = true,
            orderText = ExtraKeysConfig.encodeOrder(ExtraKey.entries.toList()),
            visibleText = ExtraKeysConfig.encodeVisible(visible),
        )

        assertEquals(visible, decoded.visible)
    }
}
