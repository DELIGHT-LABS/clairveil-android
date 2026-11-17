package io.clairveil.prover

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import org.json.JSONObject

internal object StrictJson {
    fun parseObject(source: String, label: String): JSONObject {
        try {
            Parser(source).parseDocument()
            return JSONObject(source)
        } catch (error: ClairveilException) {
            throw error
        } catch (error: Exception) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Malformed $label JSON", error)
        }
    }

    fun requireExactKeys(json: JSONObject, allowed: Set<String>, label: String) {
        val actual = json.keys().asSequence().toSet()
        val unexpected = actual - allowed
        if (unexpected.isNotEmpty()) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "$label contains unknown fields: ${unexpected.sorted().joinToString()}"
            )
        }
        val missing = allowed - actual
        if (missing.isNotEmpty()) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "$label is missing fields: ${missing.sorted().joinToString()}"
            )
        }
    }

    fun requireAllowedKeys(json: JSONObject, allowed: Set<String>, required: Set<String>, label: String) {
        val actual = json.keys().asSequence().toSet()
        val unexpected = actual - allowed
        if (unexpected.isNotEmpty()) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "$label contains unknown fields: ${unexpected.sorted().joinToString()}"
            )
        }
        val missing = required - actual
        if (missing.isNotEmpty()) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "$label is missing fields: ${missing.sorted().joinToString()}"
            )
        }
    }

    private class Parser(private val source: String) {
        private var index: Int = 0
        private var depth: Int = 0

        fun parseDocument() {
            skipWhitespace()
            parseValue()
            skipWhitespace()
            if (index != source.length) fail("trailing JSON value")
        }

        private fun parseValue() {
            if (++depth > 64) fail("JSON nesting limit exceeded")
            try {
                skipWhitespace()
                when (peek()) {
                    '{' -> parseObject()
                    '[' -> parseArray()
                    '"' -> parseString()
                    't' -> parseLiteral("true")
                    'f' -> parseLiteral("false")
                    'n' -> parseLiteral("null")
                    '-', in '0'..'9' -> parseNumber()
                    else -> fail("expected JSON value")
                }
            } finally { depth-- }
        }

        private fun parseObject() {
            expect('{')
            skipWhitespace()
            if (consume('}')) return
            val keys = mutableSetOf<String>()
            while (true) {
                skipWhitespace()
                val key = parseString()
                if (!keys.add(key)) fail("duplicate object key '$key'")
                skipWhitespace()
                expect(':')
                parseValue()
                skipWhitespace()
                if (consume('}')) return
                expect(',')
            }
        }

        private fun parseArray() {
            expect('[')
            skipWhitespace()
            if (consume(']')) return
            while (true) {
                parseValue()
                skipWhitespace()
                if (consume(']')) return
                expect(',')
            }
        }

        private fun parseString(): String {
            expect('"')
            val out = StringBuilder()
            while (index < source.length) {
                val char = source[index++]
                when (char) {
                    '"' -> return out.toString()
                    '\\' -> out.append(parseEscape())
                    else -> {
                        if (char.code < 0x20) fail("unescaped control character")
                        out.append(char)
                    }
                }
            }
            fail("unterminated string")
        }

        private fun parseEscape(): Char {
            if (index >= source.length) fail("unterminated escape")
            return when (val escaped = source[index++]) {
                '"', '\\', '/' -> escaped
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> parseUnicodeEscape()
                else -> fail("invalid escape sequence")
            }
        }

        private fun parseUnicodeEscape(): Char {
            if (index + 4 > source.length) fail("incomplete unicode escape")
            val value = source.substring(index, index + 4).toIntOrNull(16)
                ?: fail("invalid unicode escape")
            index += 4
            return value.toChar()
        }

        private fun parseLiteral(expected: String) {
            if (!source.startsWith(expected, index)) fail("invalid literal")
            index += expected.length
        }

        private fun parseNumber() {
            consume('-')
            if (consume('0')) {
                if (peek() in '0'..'9') fail("leading zero in number")
            } else {
                requireDigits()
            }
            if (consume('.')) requireDigits()
            if (peek() == 'e' || peek() == 'E') {
                index++
                if (peek() == '+' || peek() == '-') index++
                requireDigits()
            }
        }

        private fun requireDigits() {
            val start = index
            while (peek() in '0'..'9') index++
            if (index == start) fail("expected digit")
        }

        private fun skipWhitespace() {
            while (peek() == ' ' || peek() == '\n' || peek() == '\r' || peek() == '\t') index++
        }

        private fun expect(expected: Char) {
            if (!consume(expected)) fail("expected '$expected'")
        }

        private fun consume(expected: Char): Boolean {
            if (peek() != expected) return false
            index++
            return true
        }

        private fun peek(): Char = source.getOrNull(index) ?: '\u0000'

        private fun fail(message: String): Nothing = throw ClairveilException(
            ClairveilErrorCode.MALFORMED_RESPONSE,
            "Malformed JSON at byte $index: $message"
        )
    }
}
