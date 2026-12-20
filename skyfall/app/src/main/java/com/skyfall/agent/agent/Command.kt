package com.skyfall.agent.agent

/**
 * The command grammar the model emits — one command per line, Freefall-style,
 * adapted to what an Android phone can actually do.
 *
 * Coordinates are on a 0-1000 grid over the screenshot (0,0 = top-left),
 * so the same line works at any screen resolution.
 */
sealed class Cmd {

    data class Tap(val x: Int, val y: Int) : Cmd()
    data class DoubleTap(val x: Int, val y: Int) : Cmd()
    data class LongPress(val x: Int, val y: Int) : Cmd()
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Int) : Cmd()
    data class Scroll(val x: Int, val y: Int, val dx: Int, val dy: Int) : Cmd()
    data class TypeText(val text: String) : Cmd()
    data class Press(val key: String) : Cmd()
    data class Open(val target: String) : Cmd()
    data class Wait(val ms: Int) : Cmd()
    data class Inspect(val x: Int, val y: Int, val w: Int, val h: Int) : Cmd()
    data class Say(val text: String) : Cmd()
    data class Note(val text: String) : Cmd()
    data class Done(val summary: String) : Cmd()

    /** True when the line would touch the phone (refused in Guide, logged in dry-run). */
    val mutating: Boolean
        get() = this is Tap || this is DoubleTap || this is LongPress || this is Swipe ||
            this is Scroll || this is TypeText || this is Press || this is Open

    /** Human-readable canonical form for logs and model feedback. */
    fun describe(): String = when (this) {
        is Tap -> "tap $x $y"
        is DoubleTap -> "double $x $y"
        is LongPress -> "long $x $y"
        is Swipe -> "swipe $x1 $y1 $x2 $y2"
        is Scroll -> "scroll $x $y $dx $dy"
        is TypeText -> "type ${quote(text)}"
        is Press -> "press $key"
        is Open -> "open ${quote(target)}"
        is Wait -> "wait $ms"
        is Inspect -> "inspect $x $y $w $h"
        is Say -> "say ${quote(text)}"
        is Note -> "note ${quote(text)}"
        is Done -> "done ${quote(summary)}"
    }

    companion object {
        fun quote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}

/** Result of parsing one line from the model. */
sealed class Parsed {
    data class Ok(val cmd: Cmd) : Parsed()
    data class Bad(val reason: String) : Parsed()
    object Blank : Parsed()
}
