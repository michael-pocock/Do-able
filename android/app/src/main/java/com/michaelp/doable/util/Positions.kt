package com.michaelp.doable.util

/**
 * Fractional positions: strings that sort between their neighbours, so a drag
 * writes one row. Digits sort in ASCII order (0-9, A-Z, a-z), the same order
 * SQLite uses on the server. Keys never end in '0', so there is always room above.
 */
object Positions {
    private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val BASE = 62

    private fun digit(c: Char): Int {
        val i = DIGITS.indexOf(c)
        require(i >= 0) { "Not a position digit: $c" }
        return i
    }

    /** A key strictly between [before] and [after]; null means open-ended. */
    fun between(before: String?, after: String?): String {
        val lo = before ?: ""
        if (after != null) require(lo < after) { "Positions out of order: '$lo' >= '$after'" }
        val out = StringBuilder()
        var hiActive = after != null
        var i = 0
        while (true) {
            val a = if (i < lo.length) digit(lo[i]) else 0
            val b = if (hiActive && i < after!!.length) digit(after[i]) else BASE
            if (b - a > 1) {
                out.append(DIGITS[(a + b) / 2])
                return out.toString()
            }
            out.append(DIGITS[a])
            if (b - a == 1) hiActive = false
            i++
        }
    }

    fun after(last: String?): String = between(last?.takeIf { it.isNotEmpty() }, null)

    fun before(first: String?): String =
        if (first.isNullOrEmpty()) between(null, null) else between(null, first)
}
