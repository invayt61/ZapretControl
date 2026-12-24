package io.github.dovecoteescapee.byedpi.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ByeDpiProxy {
    companion object {
        init {
            System.loadLibrary("byedpi")
        }
    }

    private val mutex = Mutex()
    private var fd = -1

    suspend fun bind(preferences: ByeDpiProxyPreferences): Int {
        val listener = createSocket(preferences)
        check(listener >= 0) { "Не удалось запустить локальный прокси. Проверьте порт." }
        return listener
    }

    fun serve(listener: Int) = jniStartProxy(listener)

    suspend fun stopProxy(): Int {
        mutex.withLock {
            if (fd < 0) {
                throw IllegalStateException("Proxy is not running")
            }

            val result = jniStopProxy(fd)
            if (result == 0) {
                fd = -1
            }
            return result
        }
    }

    private suspend fun createSocket(preferences: ByeDpiProxyPreferences): Int =
        mutex.withLock {
            if (fd >= 0) {
                throw IllegalStateException("Proxy is already running")
            }

            val arguments = when (preferences) {
                is ByeDpiProxyCmdPreferences -> preferences.args
                is ByeDpiProxyUIPreferences -> preferences.toArguments()
            }
            val fd = jniCreateSocketWithCommandLine(arguments)
            if (fd < 0) {
                return -1
            }
            this.fd = fd
            fd
        }

    private external fun jniCreateSocketWithCommandLine(args: Array<String>): Int

    private external fun jniStartProxy(fd: Int): Int

    private external fun jniStopProxy(fd: Int): Int
}
