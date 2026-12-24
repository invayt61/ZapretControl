package io.github.dovecoteescapee.byedpi

import io.github.dovecoteescapee.byedpi.core.StoredStrategy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoredStrategyTest {
    @Test
    fun argumentsRoundTripWithoutSplittingHosts() {
        val arguments = arrayOf(
            "ciadpi",
            "--ip=127.0.0.1",
            "--port=1081",
            "--hosts=:youtubei.googleapis.com www.youtube.com",
            "--ttl=5",
        )

        assertArrayEquals(arguments, StoredStrategy.decode(StoredStrategy.encode(arguments)))
    }

    @Test
    fun storedPortIsReplacedForActualService() {
        val arguments = arrayOf("ciadpi", "--ip=127.0.0.1", "--port=1081", "--ttl=5")

        assertArrayEquals(
            arrayOf("ciadpi", "--ip=127.0.0.1", "--port=1080", "--ttl=5"),
            StoredStrategy.withProxyAddress(arguments, "127.0.0.1", 1080),
        )
        assertEquals("last_arguments_wifi", StoredStrategy.preferenceKey("wifi"))
    }

    @Test
    fun incompleteArgumentsAreRejected() {
        assertNull(StoredStrategy.decode(null))
        assertNull(StoredStrategy.decode(""))
        assertNull(StoredStrategy.decode("ciadpi\u001f--ttl=5"))
    }
}
