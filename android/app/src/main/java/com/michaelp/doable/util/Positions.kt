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

    /**
     * A key after [last] that stays short however many tasks are appended (same as the
     * integration's position_after): the first digit that can grow is increased and the
     * rest dropped, so keys only get longer after 61 appends per digit.
     */
    fun after(last: String?): String {
        if (last.isNullOrEmpty()) return "V"
        for (i in last.indices) {
            val d = DIGITS.indexOf(last[i])
            if (d < 0) break
            if (d < BASE - 1) return last.substring(0, i) + DIGITS[d + 1]
        }
        return last + "1"
    }

    /**
     * A key before [first] that stays short however many tasks are put on top (same as the
     * integration's position_before): the first digit that can shrink without becoming '0'
     * is decreased and the rest dropped; a '1' becomes "0z".
     */
    fun before(first: String?): String {
        if (first.isNullOrEmpty()) return "V"
        for (i in first.indices) {
            val d = DIGITS.indexOf(first[i])
            if (d < 0) break
            if (d > 1) return first.substring(0, i) + DIGITS[d - 1]
            if (d == 1) return first.substring(0, i) + "0z"
        }
        return "0$first" // only for a key that is not one of ours
    }
}
