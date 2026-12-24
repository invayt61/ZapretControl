package io.github.dovecoteescapee.byedpi.core

object StoredStrategy {
    private const val SEPARATOR = "\u001f"

    fun preferenceKey(networkType: String): String = "last_arguments_$networkType"

    fun encode(arguments: Array<String>): String {
        require(arguments.none { it.contains(SEPARATOR) })
        return arguments.joinToString(SEPARATOR)
    }

    fun decode(value: String?): Array<String>? {
        val arguments = value?.split(SEPARATOR)?.toTypedArray() ?: return null
        return arguments.takeIf {
            it.firstOrNull() == "ciadpi" &&
                it.any { argument -> argument.startsWith("--ip=") } &&
                it.any { argument -> argument.startsWith("--port=") }
        }
    }

    fun withProxyAddress(arguments: Array<String>, ip: String, port: Int): Array<String> =
        arguments.map { argument ->
            when {
                argument.startsWith("--ip=") -> "--ip=$ip"
                argument.startsWith("--port=") -> "--port=$port"
                else -> argument
            }
        }.toTypedArray()
}
