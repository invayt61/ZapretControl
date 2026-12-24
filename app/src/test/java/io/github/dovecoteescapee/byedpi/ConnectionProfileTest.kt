package io.github.dovecoteescapee.byedpi

import io.github.dovecoteescapee.byedpi.core.ConnectionProfile
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxyUIPreferences.DesyncMethod
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionProfileTest {
    @Test
    fun argumentsContainExecutableAndProxyAddress() {
        val arguments = ConnectionProfile.Balanced.arguments("127.0.0.1", 1080)

        assertEquals("ciadpi", arguments.first())
        assertTrue(arguments.contains("--ip=127.0.0.1"))
        assertTrue(arguments.contains("--port=1080"))
        assertTrue(arguments.contains("--fake=-1"))
    }

    @Test
    fun youtubeProfileHandlesQuic() {
        assertTrue(ConnectionProfile.YouTube.arguments("127.0.0.1", 1080).contains("--udp-fake=6"))
    }

    @Test
    fun unknownProfileFallsBackToYouTube() {
        assertEquals(ConnectionProfile.YouTube, ConnectionProfile.fromId("unknown"))
        assertEquals(ConnectionProfile.YouTube, ConnectionProfile.fromId(null))
    }

    @Test
    fun customProfileDoesNotInventEngineArguments() {
        assertArrayEquals(
            arrayOf("ciadpi", "--ip=127.0.0.1", "--port=1080", "--max-conn=512", "--buf-size=16384"),
            ConnectionProfile.Custom.arguments("127.0.0.1", 1080)
        )
    }

    @Test
    fun desyncOrdinalsMatchNativeEnum() {
        assertEquals(0, DesyncMethod.None.ordinal)
        assertEquals(1, DesyncMethod.Split.ordinal)
        assertEquals(2, DesyncMethod.Disorder.ordinal)
        assertEquals(3, DesyncMethod.OOB.ordinal)
        assertEquals(4, DesyncMethod.DISOOB.ordinal)
        assertEquals(5, DesyncMethod.Fake.ordinal)
    }
}
