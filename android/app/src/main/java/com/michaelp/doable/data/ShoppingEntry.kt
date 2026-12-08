package com.michaelp.doable.data

/**
 * Quick entry for shopping lists: "2 milk", "milk x2", "16 oz milk" and "Milk (16 oz)" give a
 * name and a quantity. Quantities are free text; a whole number gets + and − in the list.
 */
object ShoppingEntry {
    private val units = setOf(
        "oz", "lb", "lbs", "g", "kg", "mg", "ml", "l", "cl", "dl", "gal", "qt", "pt", "pint", "pints",
        "pack", "packs", "pk", "bag", "bags", "box", "boxes", "can", "cans", "jar", "jars", "bottle", "bottles",
        "dozen", "doz", "bunch", "bunches", "loaf", "loaves", "pc", "pcs", "piece", "pieces", "roll", "rolls",
    )
    private val bracketed = Regex("""^(.*\S)\s*\(([^()]{1,32})\)$""")
    private val leading = Regex("""^(\d+(?:[.,]\d+)?)(?:\s*[x×]\s+|\s+)(.+)$""", RegexOption.IGNORE_CASE)
    private val trailingTimes = Regex("""^(.+?)\s+[x×]\s*(\d+)$""", RegexOption.IGNORE_CASE)

    fun parse(text: String): Pair<String, String?> {
        val t = text.trim()
        bracketed.matchEntire(t)?.let { return it.groupValues[1].trim() to it.groupValues[2].trim() }
        trailingTimes.matchEntire(t)?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.isNotEmpty() && !name.last().isDigit()) return name to m.groupValues[2]
        }
        leading.matchEntire(t)?.let { m ->
            val number = m.groupValues[1]
            val rest = m.groupValues[2].trim()
            val words = rest.split(Regex("""\s+"""), limit = 2)
            if (words.size == 2 && words[0].lowercase().trimEnd('.') in units) return words[1] to "$number ${words[0]}"
            if (rest.isNotEmpty() && rest.lowercase().trimEnd('.') !in units) return rest to number
        }
        return t to null
    }

    private val counted = Regex("""^(\d{1,4})(?:\s*([^\d.,].*))?$""")

    /** The whole number at the start of a quantity, as in "3" or "1 gal" (for + and −). */
    fun count(quantity: String?): Int? = quantity?.trim()?.let { counted.matchEntire(it) }?.groupValues?.get(1)?.toInt()

    /** The unit after the number, as in "gal" for "1 gal"; null for a bare number. */
    fun unit(quantity: String?): String? =
        quantity?.trim()?.let { counted.matchEntire(it) }?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }

    /** The quantity with its number changed by delta, keeping the unit; null below 1 (no quantity). */
    fun step(quantity: String?, delta: Int): String? {
        val n = (count(quantity) ?: return quantity) + delta
        if (n < 1) return null
        return unit(quantity)?.let { "$n $it" } ?: "$n"
    }
}
