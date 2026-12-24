package io.github.dovecoteescapee.byedpi

import io.github.dovecoteescapee.byedpi.core.NetworkPlan
import io.github.dovecoteescapee.byedpi.core.StoredStrategy
import org.junit.Assert.*
import org.junit.Test

class NetworkPlanTest {
    @Test fun rememberedProfilesAreIndependent() {
        assertNotEquals(NetworkPlan.policyKey(NetworkPlan.WIFI), NetworkPlan.policyKey(NetworkPlan.MOBILE))
        assertNotEquals(StoredStrategy.preferenceKey(NetworkPlan.WIFI), StoredStrategy.preferenceKey(NetworkPlan.MOBILE))
    }
    @Test fun verifyAgainOnExpiryOrClockRollback() {
        val twelveHours = 43_200_000L
        assertTrue(NetworkPlan.fresh(100, 100))
        assertTrue(NetworkPlan.fresh(100 + twelveHours - 1, 100))
        assertFalse(NetworkPlan.fresh(100 + twelveHours, 100))
        assertFalse(NetworkPlan.fresh(100, 101))
        assertFalse(NetworkPlan.fresh(100, 0))
    }
}
