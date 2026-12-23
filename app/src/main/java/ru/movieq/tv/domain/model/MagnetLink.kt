package ru.movieq.tv.domain.model

import java.net.URLDecoder
import java.util.Locale
import java.util.regex.Pattern

object MagnetLink {
    private const val MAGNET_PREFIX = "magnet:?xt=urn:btih:"
    private val MAGNET_XT_PATTERN = Pattern.compile("(?:^|[?&])xt=([^&]+)", Pattern.CASE_INSENSITIVE)
    private val HEX_HASH = Regex("(?i)[0-9a-f]{40}")
    private val BASE32_HASH = Regex("(?i)[a-z2-7]{32}")
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** Compare BTIH values in hex without changing the player's link or its tracker hints. */
    fun identity(value: String): String {
        val bare = normalize(value).substringBefore('&')
        val hash = bare.removePrefix(MAGNET_PREFIX)
        if (hash.length == 40) return bare
        // Eight Base32 digits represent exactly ten hex digits, including leading zeroes.
        return MAGNET_PREFIX + hash.chunked(8).joinToString("") { block ->
            val bits = block.fold(0L) { acc, digit -> (acc shl 5) or BASE32_ALPHABET.indexOf(digit).toLong() }
            bits.toString(16).padStart(10, '0').uppercase(Locale.ROOT)
        }
    }

    fun normalize(value: String?): String {
        if (value.isNullOrEmpty() || value.length > 65536 || value.any { it.code < 32 } || !value.lowercase(Locale.ROOT).startsWith("magnet:?")) {
            throw IllegalStateException("Некорректная magnet-ссылка")
        }
        val matcher = MAGNET_XT_PATTERN.matcher(value)
        while (matcher.find()) {
            val xt = URLDecoder.decode(matcher.group(1), "UTF-8")
            if (xt.lowercase(Locale.ROOT).startsWith("urn:btih:")) {
                val hash = xt.substring("urn:btih:".length)
                if (hash.matches(HEX_HASH) || hash.matches(BASE32_HASH)) {
                    // Canonical identity must not discard tracker hints needed by the player.
                    val extras = value.substringAfter('?').split('&').filter {
                        it.isNotBlank() && !it.substringBefore('=').equals("xt", ignoreCase = true)
                    }
                    return MAGNET_PREFIX + hash.uppercase(Locale.ROOT) + extras.joinToString("") { "&$it" }
                }
            }
        }
        throw IllegalStateException("В magnet-ссылке не найден infohash")
    }
}
