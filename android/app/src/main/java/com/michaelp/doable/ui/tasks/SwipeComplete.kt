package com.michaelp.doable.ui.tasks

/** What swiping a task across does. */
enum class SwipeAction { COMPLETE, DELETE }

/**
 * Which way a swipe ticks a task off (or back on), chosen in Settings; the other way deletes it.
 * Kept on this phone only: it suits the hand you hold it in, not your account.
 */
enum class SwipeComplete(val wire: String, val label: String) {
    RIGHT("right", "Right to complete, left to delete"),
    LEFT("left", "Left to complete, right to delete"),
    OFF("off", "Off"),
    ;

    /**
     * What each of the box's two directions does, as (start to end, end to start); null does nothing.
     * "Right" is the finger moving right on screen, whatever the language's direction.
     */
    fun actions(rtl: Boolean): Pair<SwipeAction?, SwipeAction?> {
        val (right, left) = when (this) {
            OFF -> return null to null
            RIGHT -> SwipeAction.COMPLETE to SwipeAction.DELETE
            LEFT -> SwipeAction.DELETE to SwipeAction.COMPLETE
        }
        return if (rtl) left to right else right to left
    }

    companion object {
        /** Right completes and left deletes unless set otherwise, as in To Do. */
        val DEFAULT = RIGHT

        fun parse(value: String?): SwipeComplete = entries.firstOrNull { it.wire == value } ?: DEFAULT
    }
}
