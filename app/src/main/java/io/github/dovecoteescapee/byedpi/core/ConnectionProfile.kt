package io.github.dovecoteescapee.byedpi.core

enum class ConnectionProfile(
    val id: String,
    private val engineArguments: List<String>,
) {
    Balanced(
        id = "balanced",
        engineArguments = listOf(
            "--disoob=3+s",
            "--auto=torst",
            "--fake=-1",
            "--ttl=3",
        ),
    ),
    YouTube(
        id = "youtube",
        engineArguments = listOf(
            "--timeout=3",
            "--fake=-1",
            "--ttl=5",
            "--auto=torst",
            "--fake=-1",
            "--ttl=3",
            "--auto=torst",
            "--disoob=3+s",
        ),
    ),
    Split(
        id = "split",
        engineArguments = listOf(
            "--split=1+s",
            "--tlsrec=1+s",
            "--auto=torst",
            "--disorder=1",
        ),
    ),
    Automatic(
        id = "automatic",
        engineArguments = listOf(
            "--timeout=3",
            "--auto=torst",
            "--disorder=1",
            "--auto=torst",
            "--fake=-1",
            "--ttl=8",
        ),
    ),
    Custom(
        id = "custom",
        engineArguments = emptyList(),
    );

    fun arguments(
        ip: String,
        port: Int,
        fakeTlsPath: String? = null,
        fakeQuicPath: String? = null,
    ): Array<String> = buildList {
        add("ciadpi")
        add("--ip=$ip")
        add("--port=$port")
        add("--max-conn=512")
        add("--buf-size=16384")

        if (this@ConnectionProfile == YouTube) {
            add("--proto=udp")
            fakeQuicPath?.let { add("--fake-data=$it") }
            add("--udp-fake=6")
            add("--ttl=3")
            add("--auto=none")
        }

        if (this@ConnectionProfile == Balanced || this@ConnectionProfile == YouTube ||
            this@ConnectionProfile == Split
        ) {
            add("--proto=tls,http")
        }
        if (this@ConnectionProfile == Balanced || this@ConnectionProfile == YouTube) {
            if (fakeTlsPath != null) add("--fake-data=$fakeTlsPath")
            else add("--fake-sni=www.google.com")
        }
        addAll(engineArguments)
    }.toTypedArray()

    companion object {
        const val PREFERENCE_KEY = "connection_profile"
        const val DEFAULT_ID = "youtube"

        fun fromId(id: String?): ConnectionProfile =
            entries.firstOrNull { it.id == id } ?: YouTube
    }
}
