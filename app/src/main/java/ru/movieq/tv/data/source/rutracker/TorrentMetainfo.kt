package ru.movieq.tv.data.source.rutracker

import java.net.URLEncoder
import java.security.MessageDigest

/** Checks bencode without decoding binary pieces or allocating the file tree. */
internal object TorrentMetainfo {
    fun isValid(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty() || bytes[0] != 'd'.code.toByte()) return false
        return Scanner(bytes).validRoot()
    }

    /** BEP 3/9: hash the original info bytes, never a decoded/re-encoded dictionary. */
    fun toMagnet(bytes: ByteArray, title: String): String {
        val scanner = Scanner(bytes, collectTrackers = true)
        require(bytes.firstOrNull() == 'd'.code.toByte() && scanner.validRoot()) { "Некорректный .torrent" }
        val info = requireNotNull(scanner.infoRange)
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(bytes, info.first, info.last - info.first + 1)
        val hash = digest.digest().joinToString("") { "%02X".format(it) }
        return buildString {
            append("magnet:?xt=urn:btih:").append(hash)
            if (title.isNotBlank()) append("&dn=").append(URLEncoder.encode(title, "UTF-8"))
            scanner.trackers.forEach { append("&tr=").append(URLEncoder.encode(it, "UTF-8")) }
        }
    }

    private class Scanner(private val bytes: ByteArray, private val collectTrackers: Boolean = false) {
        private var position = 0
        var infoRange: IntRange? = null
            private set
        val trackers = linkedSetOf<String>()
        private fun peek() = bytes.getOrNull(position)?.toInt()

        fun validRoot(): Boolean {
            position++
            var infoFound = false
            while (peek() != 'e'.code) {
                val length = stringLength()
                if (length < 0) return false
                val isInfo = length == 4 && bytes[position] == 'i'.code.toByte() &&
                    bytes[position + 1] == 'n'.code.toByte() && bytes[position + 2] == 'f'.code.toByte() &&
                    bytes[position + 3] == 'o'.code.toByte()
                val isTracker = collectTrackers && length in 8..13 &&
                    String(bytes, position, length, Charsets.UTF_8) in listOf("announce", "announce-list")
                position += length
                if (isInfo) {
                    if (infoFound || peek() != 'd'.code) return false
                    infoFound = true
                }
                val start = position
                if (!skipValue(1, isTracker)) return false
                if (isInfo) infoRange = start until position
            }
            position++
            return infoFound && position == bytes.size
        }

        /** Leaves position at the payload, after validating the full payload length. */
        private fun stringLength(): Int {
            var length = 0
            var digits = 0
            while (peek() in '0'.code..'9'.code) {
                val digit = bytes[position++].toInt() - '0'.code
                if (length > (bytes.size - digit) / 10) return -1
                length = length * 10 + digit
                digits++
            }
            if (digits == 0 || peek() != ':'.code) return -1
            position++
            return if (length <= bytes.size - position) length else -1
        }

        private fun skipValue(depth: Int, captureTracker: Boolean = false): Boolean {
            if (depth > 64) return false
            return when (peek()) {
                'd'.code, 'l'.code -> {
                    val dictionary = bytes[position++].toInt() == 'd'.code
                    while (peek() != 'e'.code) {
                        if (dictionary) {
                            val length = stringLength()
                            if (length < 0) return false
                            position += length
                        }
                        if (!skipValue(depth + 1, captureTracker)) return false
                    }
                    position++
                    true
                }
                'i'.code -> {
                    position++
                    if (peek() == '-'.code) position++
                    val start = position
                    while (peek() in '0'.code..'9'.code) position++
                    if (position == start || peek() != 'e'.code) return false
                    position++
                    true
                }
                in '0'.code..'9'.code -> {
                    val length = stringLength()
                    if (length < 0) return false
                    if (captureTracker && length <= 8192 && trackers.size < 32) {
                        val tracker = String(bytes, position, length, Charsets.UTF_8)
                        if (tracker.startsWith("https://", true) || tracker.startsWith("http://", true) ||
                            tracker.startsWith("udp://", true)) trackers.add(tracker)
                    }
                    position += length
                    true
                }
                else -> false
            }
        }
    }
}
