package io.github.invayt61.zapretcontrol.core

import java.net.InetSocketAddress
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

/** Per-process rolling budget. Network callbacks and repeated starts must not cause a loop. */
internal class CheckBudget {
    private val starts = mutableMapOf<String, ArrayDeque<Long>>()

    @Synchronized fun reserve(type: String, now: Long): Boolean {
        val history = starts.getOrPut(type) { ArrayDeque() }
        while (history.isNotEmpty() && now - history.first >= 600_000L) history.removeFirst()
        if (history.size >= 2) return false
        history.addLast(now)
        return true
    }
}

internal object DiscordCheck {
    private const val HOST = "discord.com"
    private val budget = CheckBudget()

    suspend fun run(relay: Relay, type: String, resolver: InetSocketAddress?) = coroutineScope {
        if (!relay.adaptive) return@coroutineScope
        if (!budget.reserve(type, TimeUnit.NANOSECONDS.toMillis(System.nanoTime()))) {
            relay.discordStatus = "пауза для экономии трафика"
            return@coroutineScope
        }
        relay.discordStatus = "подбор адреса…"
        val answer = PageProbe.resolve(HOST, resolver)
        ensureActive()
        val candidates = PageProbe.candidates(answer)
        if (candidates.isEmpty() || !relay.adaptive) {
            relay.discordStatus = "нет адресов для сравнения"
            return@coroutineScope
        }
        relay.resolved(HOST, candidates, answer.ttlMillis)
        // The first complete sample is usable immediately, even while other sockets time out.
        val accepted = java.util.concurrent.atomic.AtomicBoolean()
        val results = candidates.take(5).map { ip ->
            async {
                ensureActive()
                val good = try {
                    relay.connect(InetSocketAddress(ip, 443), true).use { socket ->
                        ensureActive()
                        val result = PageProbe.checkTls(socket, HOST, "/") {}
                        result.status == 200 && result.bytes >= DownloadCheck.LIMIT
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { false }
                ensureActive()
                if (good && relay.adaptive && accepted.compareAndSet(false, true)) {
                    relay.measured(HOST, ip, true)
                    relay.discordStatus = "получено 64 КБ, адрес выбран"
                }
                good
            }
        }.awaitAll()
        if (results.none { it }) relay.discordStatus = "нет ответа размером 64 КБ"
    }
}
