package io.nekohasekai.sagernet.generator.warp

/** No native library is required to admit EXE arguments. Only explicit
 * strategy options are permitted; every value is attached to its option
 * before the actual upstream parser runs in the child process. */
internal object WindowsCiadpiArguments {
    private val names = mapOf(
        's' to "split", 'd' to "disorder", 'o' to "oob", 'q' to "disoob",
        'f' to "fake", 'r' to "tlsrec", 'm' to "tlsminor", 't' to "ttl",
        'g' to "def-ttl", 'O' to "fake-offset", 'Q' to "fake-tls-mod",
        'n' to "fake-sni", 'e' to "oob-data", 'M' to "mod-http",
        'A' to "auto", 'L' to "auto-mode", 'u' to "cache-ttl",
        'K' to "proto", 'V' to "pf", 'R' to "round", 'a' to "udp-fake",
        'z' to "await-int"
    )

    fun error(tokens: List<String>): String? = try {
        normalize(tokens)
        null
    } catch (e: IllegalArgumentException) {
        e.message ?: "Invalid strategy arguments."
    }

    fun normalize(tokens: List<String>): List<String> {
        require(tokens.size <= 256 && tokens.sumOf { it.length + 1 } <= 16384) {
            "Strategy exceeds argument limits."
        }
        require(tokens.all { token ->
            token.isNotEmpty() && token.length <= 2048 && token.all { it in ' '..'~' }
        }) { "Use nonempty ASCII argument tokens." }
        val result = mutableListOf<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index++]
            val name: String
            val attached: String?
            if (token.startsWith("--")) {
                name = token.substring(2).substringBefore('=')
                attached = if ('=' in token) token.substringAfter('=') else null
                require(name in names.values) { "Unsupported or restricted argument: ${token.take(72)}." }
            } else {
                require(token.startsWith("-") && token.length >= 2) { "Expected a strategy option." }
                name = requireNotNull(names[token[1]]) { "Unsupported or restricted argument: ${token.take(72)}." }
                attached = token.substring(2).takeIf(String::isNotEmpty)
            }
            var value = attached ?: tokens.getOrNull(index++) ?: throw IllegalArgumentException("Missing value for --$name.")
            require(value.isNotEmpty() && !value.startsWith("--")) { "Missing value for --$name." }
            if (name == "fake-sni") {
                if (value == "{sni}") value = "google.com"
                require(value.length <= 253 && value.split('.').all { label ->
                    label.length in 1..63 && label.first() != '-' && label.last() != '-' &&
                        label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
                }) { "Fake SNI requires a DNS name." }
            }
            if (name == "cache-ttl" || name == "await-int") {
                val max = if (name == "cache-ttl") 604800 else 1000
                require(value.toIntOrNull()?.let { it in 1..max } == true) { "Invalid --$name value." }
            }
            result += "--$name=$value"
        }
        return result
    }
}
