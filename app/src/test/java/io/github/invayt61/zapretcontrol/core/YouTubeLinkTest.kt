package io.github.invayt61.zapretcontrol.core

import org.junit.Assert.*
import org.junit.Test

class YouTubeLinkTest {
    @Test fun canonicalizesWatchAndShortLinksWithoutSharingParameters() {
        for (link in listOf(
            "https://youtu.be/4GnKKR4IqP4?si=abc",
            " https://www.youtube.com/watch?x=1&v=4GnKKR4IqP4&list=2#t=10 ",
            "https://youtube.com/shorts/4GnKKR4IqP4",
            "https://M.YouTube.com/live/4GnKKR4IqP4",
            YouTubeLink.SAMPLE
        )) assertEquals(YouTubeLink.SAMPLE, YouTubeLink.mobile(link))
    }

    @Test fun rejectsLookalikesCredentialsRedirectsAndInvalidIds() {
        for (link in listOf(
            "http://youtu.be/4GnKKR4IqP4",
            "https://youtube.com.example.org/watch?v=4GnKKR4IqP4",
            "https://example.org@youtu.be/4GnKKR4IqP4",
            "https://youtu.be:9000/4GnKKR4IqP4",
            "https://youtu.be/4GnKKR4IqP4/other",
            "https://youtube.com/watch?v=4GnKKR4IqP4&v=4GnKKR4IqP4",
            "https://www.youtube.com/redirect?q=https://example.com",
            "https://www.youtube.com/watch?v=a%2Fb",
            "intent://youtu.be/4GnKKR4IqP4",
            "x".repeat(2200), ""
        )) assertNull(link, YouTubeLink.mobile(link))
    }
}
