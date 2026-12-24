package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VisualThemeModelsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun testFromIdValidValuesAndNormalization() {
        assertEquals(AppVisualTheme.CLASSIC, AppVisualTheme.fromId("classic"))
        assertEquals(AppVisualTheme.NEW_YEAR, AppVisualTheme.fromId("new_year"))
        assertEquals(AppVisualTheme.NEW_YEAR, AppVisualTheme.fromId("  NEW_YEAR "))
        assertEquals(AppVisualTheme.MEDIEVAL, AppVisualTheme.fromId("medieval"))
        assertEquals(AppVisualTheme.NOTHING, AppVisualTheme.fromId("nothing"))
        assertEquals(AppVisualTheme.SOULS, AppVisualTheme.fromId("souls"))
        assertEquals(AppVisualTheme.CYBERPUNK, AppVisualTheme.fromId("cyberpunk"))
        assertEquals(AppVisualTheme.STALKER, AppVisualTheme.fromId("stalker"))
        assertEquals(AppVisualTheme.BUBBLE, AppVisualTheme.fromId("bubble"))
        assertEquals(AppVisualTheme.CASINO, AppVisualTheme.fromId("casino"))
        assertEquals(AppVisualTheme.SPACE, AppVisualTheme.fromId("space"))
    }

    @Test
    fun testFromIdFallbackToDefault() {
        assertEquals(AppVisualTheme.CLASSIC, AppVisualTheme.fromId(null))
        assertEquals(AppVisualTheme.CLASSIC, AppVisualTheme.fromId(""))
        assertEquals(AppVisualTheme.CLASSIC, AppVisualTheme.fromId("   "))
        assertEquals(AppVisualTheme.CLASSIC, AppVisualTheme.fromId("unknown_theme"))
    }

    @Test
    fun testUniqueIdsAndCustomFlag() {
        val ids = AppVisualTheme.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "Theme IDs must be unique")
        assertFalse(AppVisualTheme.CLASSIC.isCustom)
        assertTrue(AppVisualTheme.NEW_YEAR.isCustom)
        assertTrue(AppVisualTheme.MEDIEVAL.isCustom)
        assertTrue(AppVisualTheme.NOTHING.isCustom)
        assertTrue(AppVisualTheme.SOULS.isCustom)
        assertTrue(AppVisualTheme.CYBERPUNK.isCustom)
        assertTrue(AppVisualTheme.STALKER.isCustom)
        assertTrue(AppVisualTheme.BUBBLE.isCustom)
        assertTrue(AppVisualTheme.CASINO.isCustom)
        assertTrue(AppVisualTheme.SPACE.isCustom)
    }

    @Test
    fun testSerializationRoundTrip() {
        for (theme in AppVisualTheme.entries) {
            val encoded = json.encodeToString(theme)
            val decoded = json.decodeFromString<AppVisualTheme>(encoded)
            assertEquals(theme, decoded)
        }
        for (state in ConnectVisualState.entries) {
            val encoded = json.encodeToString(state)
            val decoded = json.decodeFromString<ConnectVisualState>(encoded)
            assertEquals(state, decoded)
        }
    }
}
