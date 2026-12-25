package io.github.invayt61.zapretcontrol.core

import java.net.URI

/** Convert only ordinary YouTube watch links. Drop tracking, timestamps, fragments and redirects. */
internal object YouTubeLink {
    private val id = Regex("[A-Za-z0-9_-]{11}")
    private val web = setOf("youtube.com", "www.youtube.com", "m.youtube.com")
    const val SAMPLE = "https://m.youtube.com/watch?v=4GnKKR4IqP4"

    fun mobile(value: String): String? {
        if (value.length > 2048) return null
        val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.port != -1) return null
        val path = uri.rawPath ?: return null
        val video = when {
            host == "youtu.be" && path.startsWith("/") -> path.drop(1)
            host !in web -> null
            path == "/watch" -> uri.rawQuery?.split('&')?.singleOrNull { it.startsWith("v=") }?.drop(2)
            path.startsWith("/shorts/") -> path.removePrefix("/shorts/")
            path.startsWith("/live/") -> path.removePrefix("/live/")
            else -> null
        } ?: return null
        return if (id.matches(video)) "https://m.youtube.com/watch?v=$video" else null
    }
}
