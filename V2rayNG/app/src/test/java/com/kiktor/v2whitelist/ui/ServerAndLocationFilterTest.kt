package com.kiktor.v2whitelist.ui

import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.core.domain.inspection.EndpointFilterMode
import com.kiktor.v2whitelist.core.domain.inspection.ServerListFilter
import com.kiktor.v2whitelist.core.domain.inspection.ServerSortOrder
import com.kiktor.v2whitelist.core.domain.inspection.ServerStatusFilter
import com.kiktor.v2whitelist.core.model.EConfigType
import com.kiktor.v2whitelist.viewmodel.ServerListFilterCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAndLocationFilterTest {

    @Test
    fun serverListFilterCodecRoundtripAndFallback() {
        val original = ServerListFilter(
            searchQuery = "transient-search",
            statusFilter = ServerStatusFilter.HIDE_DEAD,
            selectedCountryCodes = setOf("DE", "FI"),
            selectedSubscriptionIds = setOf("sub_1"),
            selectedProtocols = setOf(EConfigType.VLESS, EConfigType.HYSTERIA2),
            requiredServiceIds = setOf("youtube", "chatgpt"),
            endpointFilter = EndpointFilterMode.PASSED_ONLY,
            sortOrder = ServerSortOrder.PING_ASC
        )

        val json = ServerListFilterCodec.encode(original)
        val restored = ServerListFilterCodec.decode(json)

        assertEquals("", restored.searchQuery)
        assertEquals(ServerStatusFilter.HIDE_DEAD, restored.statusFilter)
        assertEquals(setOf("DE", "FI"), restored.selectedCountryCodes)
        assertEquals(setOf("sub_1"), restored.selectedSubscriptionIds)
        assertEquals(setOf(EConfigType.VLESS, EConfigType.HYSTERIA2), restored.selectedProtocols)
        assertEquals(setOf("youtube", "chatgpt"), restored.requiredServiceIds)
        assertEquals(EndpointFilterMode.PASSED_ONLY, restored.endpointFilter)
        assertEquals(ServerSortOrder.PING_ASC, restored.sortOrder)

        assertEquals(ServerListFilter(), ServerListFilterCodec.decode(null))
        assertEquals(ServerListFilter(), ServerListFilterCodec.decode("{invalid json"))
    }

    @Test
    fun sortLocationsPlacesSelectedFirstAndSupportsCountAndAlphaModes() {
        val items = listOf(
            LocationFilterActivity.LocationItem("🇺🇸", 40, isSelected = false),
            LocationFilterActivity.LocationItem("🇩🇪", 10, isSelected = true),
            LocationFilterActivity.LocationItem("🇦🇹", 25, isSelected = false),
            LocationFilterActivity.LocationItem("🌐 Неизвестные", 99, isSelected = false),
            LocationFilterActivity.LocationItem("🇫🇮", 5, isSelected = true)
        )
        val names = mapOf(
            "🇺🇸" to "United States",
            "🇩🇪" to "Germany",
            "🇦🇹" to "Austria",
            "🌐 Неизвестные" to "Unknown",
            "🇫🇮" to "Finland"
        )

        val byCount = LocationFilterActivity.sortLocations(
            items,
            AppConfig.LOCATION_FILTER_SORT_COUNT
        ) { names[it.emoji] ?: it.emoji }
        assertEquals(listOf("🇩🇪", "🇫🇮", "🇺🇸", "🇦🇹", "🌐 Неизвестные"), byCount.map { it.emoji })

        val byAlpha = LocationFilterActivity.sortLocations(
            items,
            AppConfig.LOCATION_FILTER_SORT_ALPHA
        ) { names[it.emoji] ?: it.emoji }
        assertEquals(listOf("🇫🇮", "🇩🇪", "🇦🇹", "🇺🇸", "🌐 Неизвестные"), byAlpha.map { it.emoji })
    }

    @Test
    fun formatSubscriptionChipLabelPreservesServerCountForLongNames() {
        assertEquals("My Sub (12)", ServerListActivity.formatSubscriptionChipLabel("My Sub", 12))

        val longName = "VeryLongSubscriptionChannelTitleThatUsuallyHidesServerCount"
        val formatted = ServerListActivity.formatSubscriptionChipLabel(longName, 245, maxNameLength = 24)
        assertTrue("Count must remain visible: $formatted", formatted.endsWith(" (245)"))
        assertTrue("Long name must be truncated with ellipsis: $formatted", formatted.contains("…"))
    }
}
