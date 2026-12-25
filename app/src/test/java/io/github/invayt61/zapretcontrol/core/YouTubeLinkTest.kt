package io.github.invayt61.zapretcontrol.core

import org.junit.Assert.*
import org.junit.Test

class YouTubeLinkTest {
    @Test fun canonicalizesWatchAndShortLinksWithoutSharingParameters() {
        for (link in listOf(
            "https://youtu.be/apNh9EhCZQs?si=abc",
            " https://www.youtube.com/watch?x=1&v=apNh9EhCZQs&list=2#t=10 ",
            "https://youtube.com/shorts/apNh9EhCZQs",
            "https://M.YouTube.com/live/apNh9EhCZQs",
            YouTubeLink.SAMPLE
        )) assertEquals(YouTubeLink.SAMPLE, YouTubeLink.mobile(link))
    }

    @Test fun rejectsLookalikesCredentialsRedirectsAndInvalidIds() {
        for (link in listOf(
            "http://youtu.be/apNh9EhCZQs",
            "https://youtube.com.example.org/watch?v=apNh9EhCZQs",
            "https://example.org@youtu.be/apNh9EhCZQs",
            "https://youtu.be:9000/apNh9EhCZQs",
            "https://youtu.be/apNh9EhCZQs/other",
            "https://youtube.com/watch?v=apNh9EhCZQs&v=apNh9EhCZQs",
            "https://www.youtube.com/redirect?q=https://example.com",
            "https://www.youtube.com/watch?v=a%2Fb",
            "intent://youtu.be/apNh9EhCZQs",
            "x".repeat(2200), ""
        )) assertNull(link, YouTubeLink.mobile(link))
    }
}
