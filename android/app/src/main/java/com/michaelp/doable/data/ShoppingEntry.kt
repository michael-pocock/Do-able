package com.michaelp.doable.data

/**
 * Quick entry for shopping lists: "milk 2", "2 milk", "milk x2", "16 oz milk" and "Milk (16 oz)" give
 * a name and a quantity. Quantities are free text; a whole number gets + and − in the list.
 *
 * The server has the same rules in quantity.py, for items added in Home Assistant, by voice or in
 * Microsoft To Do. Both are tested with tests/shopping_entry_cases.json: change the two together.
 */
object ShoppingEntry {
    private val words = listOf(
        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
    ).withIndex().associate { (i, word) -> word to "${i + 1}" }
    private val word = words.keys.joinToString("|")
    private const val UNIT =
        """(?:oz|ounces?|lbs?|pounds?(?!\s+cake)|g|grams?|kg|mg|ml|l|cl|dl|lit(?:er|re)s?|gal|gallons?|qt|quarts?""" +
            """|pt|pints?|packs?|pks?|pkgs?|packages?|packets?|bags?|box|boxes|cans?|jars?|bottles?|cartons?|dozen|doz""" +
            """|bunch|bunches|loaf|loaves|pcs?|pieces?|rolls?|ct|count)\.?"""
    private const val AMOUNT = """\d+/\d+|\d+(?:[.,]\d+)?"""

    private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val bracketed = Regex("""^(.*\S)\s*\(([^()]{1,32})\)$""")

    /** "Milk x2", "milk 2x", "eggsx6". */
    private val timesAfter = re("""(.+?)(?:\s+[x×]\s*|(?<=[a-z]{3})[x×])(\d+)""")
    private val afterTimes = re("""(.+?)\s+(\d+)\s?[x×]""")

    /** "2x milk", "2 x milk", "x2 milk". */
    private val timesBefore = re("""(?:(\d+)\s*[x×]|[x×]\s*(\d+))\s+(.+)""")

    /** "16 oz milk", "3lbs butter", "two bags of rice"; "a dozen eggs", "a bag of rice". */
    private val unitBefore = re("""(?:($AMOUNT)\s*|($word)\s+)($UNIT)\s+(?:of\s+)?(.+)""")
    private val oneUnitBefore = re("""(?:(?:an?\s+)?(dozen)\s+(?:of\s+)?|an?\s+($UNIT)\s+of\s+)(.+)""")

    /** "2 milk", "two milk". */
    private val before = re("""(?:(\d+(?:[.,]\d+)?)|($word))\s+(.+)""")

    /** "Milk 16 oz", "ground beef 2lbs". */
    private val unitAfter = re("""(.+?)[\s,:–-]*\s(?:($AMOUNT)\s*|($word)\s+)($UNIT)""")

    /** "Milk 2", "milk, 2", "milk two", "Butter2". */
    private val after = re("""(.+?)(?:[\s,:–-]*\s|(?<=[a-z]{3}))([1-9]\d?)|(.+?)[\s,:–-]*\s($word)""")

    /** A number that starts a name or a size: "7 up", "five spice", "36 inch laces", "1 1/2 inch screws". */
    private val nameStart = re(
        """(?:(?:7|seven)\s+up\b|(?:5|five)\s+spice\b|(?:3|three)\s+bean\b|(?:4|four)\s+cheese\s""" +
            """|\S+\s+(?:\d+/\d|(?:inch(?:es)?|in|ft|foot|feet|yds?|yards?|mm|cm|grain|ply|way|grit|gauge|amp|watt|volt)\b)).*""",
    )

    /** A number after one of these belongs to the name: "diapers size 3", "Omega 3", "snacks for 30". */
    private val nameEnd = re(
        """(?:.*[^\w])?(?:sizes?|stage|for|and|or|to|no|number|nr|type|model|grade|step|part|page|ages?|over|under""" +
            """|least|most|about|omega|wd|spf|factor|formula|heinz|vitamin|b|v|x|\d\S*)\.?|.*[#$€£+&/=×]""",
    )
    private val bareNumber = Regex("""^\d+(?:\s|$)""")
    private val unitOnly = re(UNIT)
    private val timesWord = re("""^[x×]\s""")

    fun parse(text: String): Pair<String, String?> {
        val t = text.trim()
        bracketed.matchEntire(t)?.let { return it.groupValues[1].trim() to it.groupValues[2].trim().ifEmpty { null } }
        return times(t) ?: leading(t) ?: trailing(t) ?: (t to null)
    }

    private fun digits(number: String, spelled: String) = number.ifEmpty { words.getValue(spelled.lowercase()) }

    private fun times(t: String): Pair<String, String>? {
        (timesAfter.matchEntire(t) ?: afterTimes.matchEntire(t))?.destructured?.let { (name, n) ->
            if (!nameEnd.matches(name)) return name to n
        }
        timesBefore.matchEntire(t)?.destructured?.let { (n, m, name) ->
            if (!bareNumber.containsMatchIn(name)) return name to n.ifEmpty { m }
        }
        return null
    }

    private fun leading(t: String): Pair<String, String>? {
        unitBefore.matchEntire(t)?.destructured?.let { (n, spelled, unit, name) -> return name to "${digits(n, spelled)} $unit" }
        oneUnitBefore.matchEntire(t)?.destructured?.let { (dozen, unit, name) -> return name to "1 ${dozen.ifEmpty { unit }}" }
        val (n, spelled, name) = before.matchEntire(t)?.destructured ?: return null
        // "One a day vitamins" is a name; "2 kg" and "2 x 4 board" have no item of their own to count.
        val isName = nameStart.matches(t) || spelled.lowercase() == "one" || unitOnly.matches(name) || timesWord.containsMatchIn(name)
        return if (isName) null else name to digits(n, spelled)
    }

    private fun trailing(t: String): Pair<String, String>? {
        unitAfter.matchEntire(t)?.destructured?.let { (name, n, spelled, unit) ->
            if (!nameEnd.matches(name)) return name to "${digits(n, spelled)} $unit"
        }
        after.matchEntire(t)?.destructured?.let { (name, n, name2, spelled) ->
            if (!nameEnd.matches(name.ifEmpty { name2 })) return name.ifEmpty { name2 } to digits(n, spelled)
        }
        return null
    }

    private val counted = Regex("""^(\d{1,4})(?:\s*([^\d.,/].*))?$""")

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
