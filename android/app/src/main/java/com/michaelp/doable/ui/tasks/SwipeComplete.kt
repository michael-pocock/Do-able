package com.michaelp.doable.ui.tasks

/**
 * Which way a swipe across a task ticks it off (or back on), chosen in Settings.
 * Kept on this phone only: it suits the hand you hold it in, not your account.
 */
enum class SwipeComplete(val wire: String, val label: String) {
    RIGHT("right", "Swipe right"),
    LEFT("left", "Swipe left"),
    OFF("off", "Off"),
    ;

    /**
     * Which of the box's two directions completes, as (start to end, end to start).
     * "Right" is the finger moving right on screen, whatever the language's direction.
     */
    fun directions(rtl: Boolean): Pair<Boolean, Boolean> = when (this) {
        OFF -> false to false
        RIGHT -> if (rtl) false to true else true to false
        LEFT -> if (rtl) true to false else false to true
    }

    companion object {
        /** Right unless set otherwise, as in To Do. */
        val DEFAULT = RIGHT

        fun parse(value: String?): SwipeComplete = entries.firstOrNull { it.wire == value } ?: DEFAULT
    }
}
