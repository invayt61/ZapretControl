package io.github.dovecoteescapee.byedpi.core

import android.content.SharedPreferences
import io.github.dovecoteescapee.byedpi.utility.getStringNotNull
import io.github.dovecoteescapee.byedpi.utility.shellSplit

sealed interface ByeDpiProxyPreferences {
    companion object {
        fun fromSharedPreferences(
            preferences: SharedPreferences,
            fakeTlsPath: String? = null,
            fakeQuicPath: String? = null,
            networkType: String? = null,
        ): ByeDpiProxyPreferences {
            if (preferences.getBoolean("byedpi_enable_cmd_settings", false)) {
                return ByeDpiProxyCmdPreferences(preferences)
            }

            val ip = preferences.getStringNotNull("byedpi_proxy_ip", "127.0.0.1")
            val port = preferences.getString("byedpi_proxy_port", null)
                ?.toIntOrNull() ?: 1080
            if (networkType != null && preferences.getBoolean("auto_strategy", true)) {
                StoredStrategy.decode(
                    preferences.getString(StoredStrategy.preferenceKey(networkType), null)
                )?.let {
                    return ByeDpiProxyCmdPreferences(
                        StoredStrategy.withProxyAddress(it, ip, port)
                    )
                }
            }

            val profile = ConnectionProfile.fromId(
                preferences.getString(ConnectionProfile.PREFERENCE_KEY, null)
            )
            if (profile == ConnectionProfile.Custom) {
                return ByeDpiProxyUIPreferences(preferences)
            }

            return ByeDpiProxyCmdPreferences(
                profile.arguments(ip, port, fakeTlsPath, fakeQuicPath)
            )
        }
    }
}

class ByeDpiProxyCmdPreferences(val args: Array<String>) : ByeDpiProxyPreferences {
    constructor(cmd: String) : this(cmdToArgs(cmd))

    constructor(preferences: SharedPreferences) : this(
        preferences.getStringNotNull(
            "byedpi_cmd_args",
            ""
        )
    )

    companion object {
        private fun cmdToArgs(cmd: String): Array<String> {
            val firstArgIndex = cmd.indexOf("-")
            val argsStr = (if (firstArgIndex > 0) cmd.substring(firstArgIndex) else cmd).trim()
            return arrayOf("ciadpi") + shellSplit(argsStr)
        }
    }
}

class ByeDpiProxyUIPreferences(
    ip: String? = null,
    port: Int? = null,
    maxConnections: Int? = null,
    bufferSize: Int? = null,
    defaultTtl: Int? = null,
    noDomain: Boolean? = null,
    desyncHttp: Boolean? = null,
    desyncHttps: Boolean? = null,
    desyncUdp: Boolean? = null,
    desyncMethod: DesyncMethod? = null,
    splitPosition: Int? = null,
    splitAtHost: Boolean? = null,
    fakeTtl: Int? = null,
    fakeSni: String? = null,
    oobChar: String? = null,
    hostMixedCase: Boolean? = null,
    domainMixedCase: Boolean? = null,
    hostRemoveSpaces: Boolean? = null,
    tlsRecordSplit: Boolean? = null,
    tlsRecordSplitPosition: Int? = null,
    tlsRecordSplitAtSni: Boolean? = null,
    hostsMode: HostsMode? = null,
    hosts: String? = null,
    tcpFastOpen: Boolean? = null,
    udpFakeCount: Int? = null,
    dropSack: Boolean? = null,
    byedpiFakeOffset: Int? = null,
) : ByeDpiProxyPreferences {
    val ip: String = ip ?: "127.0.0.1"
    val port: Int = port ?: 1080
    val maxConnections: Int = maxConnections ?: 512
    val bufferSize: Int = bufferSize ?: 16384
    val defaultTtl: Int = defaultTtl ?: 0
    val customTtl: Boolean = defaultTtl != null
    val noDomain: Boolean = noDomain ?: false
    val desyncHttp: Boolean = desyncHttp ?: true
    val desyncHttps: Boolean = desyncHttps ?: true
    val desyncUdp: Boolean = desyncUdp ?: false
    val desyncMethod: DesyncMethod = desyncMethod ?: DesyncMethod.Disorder
    val splitPosition: Int = splitPosition ?: 1
    val splitAtHost: Boolean = splitAtHost ?: false
    val fakeTtl: Int = fakeTtl ?: 8
    val fakeSni: String = fakeSni ?: "www.iana.org"
    val oobChar: Byte = (oobChar ?: "a")[0].code.toByte()
    val hostMixedCase: Boolean = hostMixedCase ?: false
    val domainMixedCase: Boolean = domainMixedCase ?: false
    val hostRemoveSpaces: Boolean = hostRemoveSpaces ?: false
    val tlsRecordSplit: Boolean = tlsRecordSplit ?: false
    val tlsRecordSplitPosition: Int = tlsRecordSplitPosition ?: 0
    val tlsRecordSplitAtSni: Boolean = tlsRecordSplitAtSni ?: false
    val hostsMode: HostsMode =
        if (hosts?.isBlank() != false) HostsMode.Disable
        else hostsMode ?: HostsMode.Disable
    val hosts: String? =
        if (this.hostsMode == HostsMode.Disable) null
        else hosts?.trim()
    val tcpFastOpen: Boolean = tcpFastOpen ?: false
    val udpFakeCount: Int = udpFakeCount ?: 0
    val dropSack: Boolean = dropSack ?: false
    val fakeOffset: Int = byedpiFakeOffset ?: 0

    constructor(preferences: SharedPreferences) : this(
        ip = preferences.getString("byedpi_proxy_ip", null),
        port = preferences.getString("byedpi_proxy_port", null)?.toIntOrNull(),
        maxConnections = preferences.getString("byedpi_max_connections", null)?.toIntOrNull(),
        bufferSize = preferences.getString("byedpi_buffer_size", null)?.toIntOrNull(),
        defaultTtl = preferences.getString("byedpi_default_ttl", null)?.toIntOrNull(),
        noDomain = preferences.getBoolean("byedpi_no_domain", false),
        desyncHttp = preferences.getBoolean("byedpi_desync_http", true),
        desyncHttps = preferences.getBoolean("byedpi_desync_https", true),
        desyncUdp = preferences.getBoolean("byedpi_desync_udp", false),
        desyncMethod = preferences.getString("byedpi_desync_method", null)
            ?.let { DesyncMethod.fromName(it) },
        splitPosition = preferences.getString("byedpi_split_position", null)?.toIntOrNull(),
        splitAtHost = preferences.getBoolean("byedpi_split_at_host", false),
        fakeTtl = preferences.getString("byedpi_fake_ttl", null)?.toIntOrNull(),
        fakeSni = preferences.getString("byedpi_fake_sni", null),
        oobChar = preferences.getString("byedpi_oob_data", null),
        hostMixedCase = preferences.getBoolean("byedpi_host_mixed_case", false),
        domainMixedCase = preferences.getBoolean("byedpi_domain_mixed_case", false),
        hostRemoveSpaces = preferences.getBoolean("byedpi_host_remove_spaces", false),
        tlsRecordSplit = preferences.getBoolean("byedpi_tlsrec_enabled", false),
        tlsRecordSplitPosition = preferences.getString("byedpi_tlsrec_position", null)
            ?.toIntOrNull(),
        tlsRecordSplitAtSni = preferences.getBoolean("byedpi_tlsrec_at_sni", false),
        hostsMode = preferences.getString("byedpi_hosts_mode", null)
            ?.let { HostsMode.fromName(it) },
        hosts = preferences.getString("byedpi_hosts_mode", null)?.let {
            when (HostsMode.fromName(it)) {
                HostsMode.Blacklist -> preferences.getString("byedpi_hosts_blacklist", null)
                HostsMode.Whitelist -> preferences.getString("byedpi_hosts_whitelist", null)
                else -> null
            }
        },
        tcpFastOpen = preferences.getBoolean("byedpi_tcp_fast_open", false),
        udpFakeCount = preferences.getString("byedpi_udp_fake_count", null)?.toIntOrNull(),
        dropSack = preferences.getBoolean("byedpi_drop_sack", false),
        byedpiFakeOffset = preferences.getString("byedpi_fake_offset", null)?.toIntOrNull(),
    )

    fun toArguments(): Array<String> = buildList {
        add("ciadpi")
        add("--ip=$ip")
        add("--port=$port")
        add("--max-conn=$maxConnections")
        add("--buf-size=$bufferSize")
        if (customTtl) add("--def-ttl=$defaultTtl")
        if (noDomain) add("--no-domain")
        if (tcpFastOpen) add("--tfo")

        val protocols = buildList {
            if (desyncHttps) add("tls")
            if (desyncHttp) add("http")
            if (desyncUdp) add("udp")
        }
        if (protocols.isNotEmpty()) add("--proto=${protocols.joinToString(",")}")

        when (hostsMode) {
            HostsMode.Blacklist -> add("--hosts=:$hosts")
            HostsMode.Whitelist -> {
                add("--hosts=:$hosts")
                add("--auto=none")
            }
            HostsMode.Disable -> Unit
        }

        val offset = when {
            !splitAtHost -> ""
            desyncHttps -> "+s"
            else -> "+h"
        }
        when (desyncMethod) {
            DesyncMethod.None -> Unit
            DesyncMethod.Split -> add("--split=$splitPosition$offset")
            DesyncMethod.Disorder -> add("--disorder=$splitPosition$offset")
            DesyncMethod.Fake -> add("--fake=$splitPosition$offset")
            DesyncMethod.OOB -> add("--oob=$splitPosition$offset")
            DesyncMethod.DISOOB -> add("--disoob=$splitPosition$offset")
        }
        if (desyncMethod == DesyncMethod.Fake) {
            add("--ttl=$fakeTtl")
            add("--fake-sni=$fakeSni")
            if (fakeOffset != 0) add("--fake-offset=$fakeOffset")
        }
        if (desyncMethod == DesyncMethod.OOB || desyncMethod == DesyncMethod.DISOOB) {
            add("--oob-data=${oobChar.toInt().toChar()}")
        }
        if (dropSack) add("--drop-sack")
        if (udpFakeCount > 0) add("--udp-fake=$udpFakeCount")

        val httpMods = buildList {
            if (hostMixedCase) add("h")
            if (domainMixedCase) add("d")
            if (hostRemoveSpaces) add("r")
        }
        if (httpMods.isNotEmpty()) add("--mod-http=${httpMods.joinToString(",")}")
        if (tlsRecordSplit) {
            add("--tlsrec=$tlsRecordSplitPosition${if (tlsRecordSplitAtSni) offset else ""}")
        }
    }.toTypedArray()

    enum class DesyncMethod {
        None,
        Split,
        Disorder,
        OOB,
        DISOOB,
        Fake;

        companion object {
            fun fromName(name: String): DesyncMethod {
                return when (name) {
                    "none" -> None
                    "split" -> Split
                    "disorder" -> Disorder
                    "fake" -> Fake
                    "oob" -> OOB
                    "disoob" -> DISOOB
                    else -> throw IllegalArgumentException("Unknown desync method: $name")
                }
            }
        }
    }

    enum class HostsMode {
        Disable,
        Blacklist,
        Whitelist;

        companion object {
            fun fromName(name: String): HostsMode {
                return when (name) {
                    "disable" -> Disable
                    "blacklist" -> Blacklist
                    "whitelist" -> Whitelist
                    else -> throw IllegalArgumentException("Unknown hosts mode: $name")
                }
            }
        }
    }
}
