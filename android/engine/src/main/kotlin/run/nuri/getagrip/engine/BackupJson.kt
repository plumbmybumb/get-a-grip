// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/// One JSON value of a backup, with the only reader and writer a backup uses.
///
/// **A scanner of its own, on both platforms.** A backup is a file from somewhere else, and
/// both apps must give the same answer about a damaged one. Foundation and kotlinx do not:
/// they differ on a repeated key, on bare words and on how deep a document may nest, and the
/// kotlinx parser has no depth limit at all. `BackupJSON.swift` is this file again, rule for
/// rule, and `Fixtures/backup/cases.json` holds the two together.
///
/// Stricter than JSON in two places nothing this app writes can reach: a repeated key is an
/// error rather than a silent winner, and keys are ASCII, because Swift calls two spellings of
/// one accent the same key and Kotlin does not.
sealed interface BackupJson {
    data class Flag(val value: Boolean) : BackupJson
    data class Number(val value: Double) : BackupJson
    data class Text(val value: String) : BackupJson
    data class Items(val elements: List<BackupJson>) : BackupJson

    /// A member that was `null` is not here: null and absent mean the same thing.
    data class Object(val members: Map<String, BackupJson>) : BackupJson

    /// Byte for byte what `BlobCodec` writes for the same value — sorted keys, no spaces, a
    /// whole number without a point, `/` escaped — so a blob taken out of a backup is the
    /// blob the app would have written itself.
    val text: String get() = StringBuilder().also { write(it) }.toString()

    fun write(out: StringBuilder) {
        when (this) {
            is Flag -> out.append(value)
            is Number -> out.append(numberText(value))
            is Text -> writeText(value, out)
            is Items -> {
                out.append('[')
                elements.forEachIndexed { index, element ->
                    if (index > 0) out.append(',')
                    element.write(out)
                }
                out.append(']')
            }
            is Object -> {
                out.append('{')
                members.entries.sortedBy { it.key }.forEachIndexed { index, (key, member) ->
                    if (index > 0) out.append(',')
                    writeText(key, out)
                    out.append(':')
                    member.write(out)
                }
                out.append('}')
            }
        }
    }

    class Malformed : Exception()

    companion object {
        fun whole(value: Int): BackupJson = Number(value.toDouble())

        /// One document and nothing after it, or `Malformed`.
        fun parse(text: String): BackupJson {
            val scanner = BackupScanner(text)
            val value = scanner.value(0) ?: throw Malformed()
            scanner.end()
            return value
        }

        /// The same from a file's bytes, which must be UTF-8 throughout.
        fun parse(bytes: ByteArray, count: Int): BackupJson = try {
            parse(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, count)).toString())
        } catch (_: CharacterCodingException) {
            throw Malformed()
        }

        /// A whole number prints without its point, and minus zero as zero. `Double.toString`
        /// already has the digits; only its exponents need laying out again, and that is slow
        /// enough to skip for the hundreds of thousands of numbers in a long history.
        private fun numberText(value: Double): String {
            if (value == Math.rint(value) && kotlin.math.abs(value) < 1e16) return value.toLong().toString()
            val text = value.toString()
            return if ('E' in text) BlobCodec.number(value) else text
        }

        private fun writeText(text: String, out: StringBuilder) {
            out.append('"')
            for (character in text) {
                when (character) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '/' -> out.append("\\/")
                    '\b' -> out.append("\\b")
                    '\t' -> out.append("\\t")
                    '\n' -> out.append("\\n")
                    '\u000C' -> out.append("\\f")
                    '\r' -> out.append("\\r")
                    in '\u0000'..'\u001F' ->
                        out.append("\\u").append(character.code.toString(16).padStart(4, '0'))
                    else -> out.append(character)
                }
            }
            out.append('"')
        }
    }
}

private class BackupScanner(private val text: String) {
    private var at = 0

    private val peek: Char? get() = text.getOrNull(at)

    /// null is `null`.
    fun value(depth: Int): BackupJson? {
        skipSpace()
        return when (peek) {
            '{' -> obj(depth + 1)
            '[' -> items(depth + 1)
            '"' -> BackupJson.Text(string())
            't' -> { word("true"); BackupJson.Flag(true) }
            'f' -> { word("false"); BackupJson.Flag(false) }
            'n' -> { word("null"); null }
            else -> BackupJson.Number(number())
        }
    }

    fun end() {
        skipSpace()
        if (at != text.length) throw BackupJson.Malformed()
    }

    private fun skipSpace() {
        while (true) {
            when (peek) {
                ' ', '\n', '\r', '\t' -> at += 1
                else -> return
            }
        }
    }

    private fun take(character: Char) {
        if (peek != character) throw BackupJson.Malformed()
        at += 1
    }

    private fun word(word: String) {
        if (!text.startsWith(word, at)) throw BackupJson.Malformed()
        at += word.length
    }

    private fun obj(depth: Int): BackupJson {
        if (depth > BackupFormat.maxNesting) throw BackupJson.Malformed()
        val members = HashMap<String, BackupJson>()
        val nulls = HashSet<String>()
        take('{')
        skipSpace()
        if (peek == '}') { at += 1; return BackupJson.Object(members) }
        while (true) {
            skipSpace()
            if (peek != '"') throw BackupJson.Malformed()
            val key = string()
            if (key.any { it.code >= 0x80 } || key in members || key in nulls) throw BackupJson.Malformed()
            skipSpace()
            take(':')
            val member = value(depth)
            if (member != null) members[key] = member else nulls.add(key)
            skipSpace()
            if (peek == '}') { at += 1; return BackupJson.Object(members) }
            take(',')
        }
    }

    private fun items(depth: Int): BackupJson {
        if (depth > BackupFormat.maxNesting) throw BackupJson.Malformed()
        val elements = ArrayList<BackupJson>()
        take('[')
        skipSpace()
        if (peek == ']') { at += 1; return BackupJson.Items(elements) }
        while (true) {
            elements.add(value(depth) ?: throw BackupJson.Malformed())
            skipSpace()
            if (peek == ']') { at += 1; return BackupJson.Items(elements) }
            take(',')
        }
    }

    private fun string(): String {
        take('"')
        val start = at
        while (true) {
            val character = peek ?: throw BackupJson.Malformed()
            if (character == '"') return text.substring(start, at).also { at += 1 }
            if (character == '\\') break
            if (character < ' ') throw BackupJson.Malformed()
            at += 1
        }
        val out = StringBuilder(text.substring(start, at))
        while (true) {
            val character = peek ?: throw BackupJson.Malformed()
            at += 1
            when {
                character == '"' -> return out.toString()
                character == '\\' -> escape(out)
                character < ' ' -> throw BackupJson.Malformed()
                else -> out.append(character)
            }
        }
    }

    private fun escape(out: StringBuilder) {
        val character = peek ?: throw BackupJson.Malformed()
        at += 1
        when (character) {
            '"', '\\', '/' -> out.append(character)
            'b' -> out.append('\b')
            'f' -> out.append('\u000C')
            'n' -> out.append('\n')
            'r' -> out.append('\r')
            't' -> out.append('\t')
            'u' -> {
                val code = hex4()
                // Half a pair is not a character, and Swift could not hold one.
                if (code.isLowSurrogate()) throw BackupJson.Malformed()
                out.append(code)
                if (code.isHighSurrogate()) {
                    take('\\')
                    take('u')
                    val low = hex4()
                    if (!low.isLowSurrogate()) throw BackupJson.Malformed()
                    out.append(low)
                }
            }
            else -> throw BackupJson.Malformed()
        }
    }

    private fun hex4(): Char {
        var code = 0
        repeat(4) {
            val digit = when (val character = peek) {
                in '0'..'9' -> character!! - '0'
                in 'a'..'f' -> character!! - 'a' + 10
                in 'A'..'F' -> character!! - 'A' + 10
                else -> throw BackupJson.Malformed()
            }
            code = code shl 4 or digit
            at += 1
        }
        return code.toChar()
    }

    private fun number(): Double {
        val start = at
        if (peek == '-') at += 1
        if (peek == '0') at += 1 else digits()
        if (peek == '.') { at += 1; digits() }
        if (peek == 'e' || peek == 'E') {
            at += 1
            if (peek == '+' || peek == '-') at += 1
            digits()
        }
        if (at - start > BackupFormat.maxNumberLength) throw BackupJson.Malformed()
        // A number too large to hold reads as infinity.
        val value = text.substring(start, at).toDouble()
        if (!value.isFinite()) throw BackupJson.Malformed()
        return value
    }

    private fun digits() {
        val start = at
        while (at < text.length && text[at] in '0'..'9') at += 1
        if (at == start) throw BackupJson.Malformed()
    }
}
