package com.niefigger.wptoolkit.generator.proton

/** Validation of the subset of AmneziaWG parameters exported by WP Toolkit.
 * Limits for packet sizes/counts are application bounds, not protocol maxima. */
internal object ProtonAwgValidation {
    fun padding(value: String, field: String): String {
        val number = value.toIntOrNull()
        require(value.matches(Regex("[0-9]{1,5}")) && number != null && number in 0..65535) {
            "Invalid $field padding"
        }
        return number.toString()
    }

    fun header(value: String, field: String): LongRange {
        val parts = value.split('-')
        require(parts.size in 1..2 && parts.all { it.matches(Regex("[0-9]{1,10}")) }) {
            "Invalid $field header"
        }
        val numbers = parts.map { it.toLong() }
        require(numbers.all { it in 1L..4294967295L } && numbers.first() <= numbers.last()) {
            "Invalid $field header range"
        }
        return numbers.first()..numbers.last()
    }

    fun signature(value: String, field: String): String {
        val text = value.trim()
        require(text.isNotEmpty() && text.length <= 400000 && text.none { it.isISOControl() }) {
            "Invalid $field signature"
        }
        val tags = Regex("<(?:b 0x[0-9a-fA-F]+|r [0-9]+|rd [0-9]+|rc [0-9]+|t)>")
        var cursor = 0
        var size = 0L
        for (match in tags.findAll(text)) {
            require(text.substring(cursor, match.range.first).all { it == ' ' }) {
                "Invalid $field signature tag"
            }
            val tag = match.value
            val count = when {
                tag.startsWith("<b ") -> {
                    val hex = tag.substring(5, tag.length - 1)
                    require(hex.length % 2 == 0) { "$field requires complete hexadecimal bytes" }
                    hex.length.toLong() / 2
                }
                tag == "<t>" -> 4L
                else -> requireNotNull(tag.substringAfter(' ').dropLast(1).toLongOrNull()) {
                    "Invalid $field signature length"
                }
            }
            require(count in 1L..65535L && size + count <= 65535L) { "$field signature is too large" }
            size += count
            cursor = match.range.last + 1
        }
        require(size > 0 && text.substring(cursor).all { it == ' ' }) { "Invalid $field signature" }
        return text
    }

    fun staticHex(value: String): String {
        val signature = signature(value, "I1")
        val tags = Regex("<b 0x([0-9a-fA-F]+)>").findAll(signature).toList()
        require(tags.isNotEmpty() &&
            Regex("<b 0x[0-9a-fA-F]+>").replace(signature, "").isBlank()) {
            "Xray requires static hexadecimal I1 packets"
        }
        return tags.joinToString("") { it.groupValues[1] }
    }
}
