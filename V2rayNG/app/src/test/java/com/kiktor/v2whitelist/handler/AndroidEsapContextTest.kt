package com.kiktor.v2whitelist.handler

import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.failover.PhysicalNetworkState
import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidEsapContextTest {

    @Test
    fun `resolveFromPhysicalState switches between WHITELIST and BLACKLIST and preserves on NO_INTERNET`() {
        assertEquals(
            EsapNetworkContext.BLACKLIST,
            AndroidEsapManager.resolveFromPhysicalState(PhysicalNetworkState.FULL_INTERNET)
        )
        assertEquals(EsapNetworkContext.BLACKLIST, AndroidEsapManager.resolveNetworkContext())

        assertEquals(
            EsapNetworkContext.WHITELIST,
            AndroidEsapManager.resolveFromPhysicalState(PhysicalNetworkState.WHITELIST_ONLY)
        )
        assertEquals(EsapNetworkContext.WHITELIST, AndroidEsapManager.resolveNetworkContext())

        // NO_INTERNET (и статус 2) не должен сбрасывать активный контекст БС обратно в ЧС
        assertEquals(
            EsapNetworkContext.WHITELIST,
            AndroidEsapManager.resolveFromPhysicalState(PhysicalNetworkState.NO_INTERNET)
        )
        assertEquals(EsapNetworkContext.WHITELIST, AndroidEsapManager.resolveNetworkContext(2))

        // Возврат в ЧС обновляет контекст обратно
        assertEquals(
            EsapNetworkContext.BLACKLIST,
            AndroidEsapManager.resolveFromPhysicalState(PhysicalNetworkState.FULL_INTERNET)
        )
        assertEquals(EsapNetworkContext.BLACKLIST, AndroidEsapManager.resolveNetworkContext(2))
    }
}
