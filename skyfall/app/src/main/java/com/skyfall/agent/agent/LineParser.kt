package com.skyfall.agent.agent

/**
 * Line grammar parser — the Kotlin port of Freefall's `commands.py`
 * (verbs, aliases, the 0-1000 grid, quoted strings) for the Android verb set.
 */
object LineParser {

    const val GRID = 1000
    const val MAX_WAIT_MS = 10_000
    const val MAX_TYPE_CHARS = 2_000
    const val MAX_TEXT_CHARS = 400

    private val ALIASES = mapOf(
        "click" to "tap", "singleclick" to "tap", "tap_at" to "tap", "press_at" to "tap",
        "dblclick" to "double", "doubleclick" to "double", "double_click" to "double",
        "longclick" to "long", "long_click" to "long", "long_press" to "long",
        "fling" to "swipe", "drag" to "swipe",
        "write" to "type", "enter_text" to "type",
        "key" to "press", "keypress" to "press", "hotkey" to "press",
        "sleep" to "wait", "pause" to "wait",
        "finish" to "done", "complete" to "done",
        "app" to "open", "launch" to "open", "switch" to "open",
    )

    private val KEYS = setOf(
        "back", "home", "recents", "enter", "tab", "delete", "backspace",
        "escape", "space", "menu", "page_up", "page_down",
        "volume_up", "volume_down",
    )

    fun parse(rawLine: String): Parsed {
        val line = rawLine.trim()
        if (line.isEmpty()) return Parsed.Blank

        // Strip a leading "- " / "1. " numbering a sloppy model may add.
        val cleaned = line.replace(Regex("^[-*]\\s+"), "").replace(Regex("^\\d+[.)]\\s+"), "")
        val verbRaw = cleaned.substringBefore(' ', missingDelimiterValue = "").lowercase()
        if (verbRaw.isEmpty()) return Parsed.Blank

        val verb = ALIASES[verbRaw] ?: verbRaw
        val rest = cleaned.substringAfter(' ', missingDelimiterValue = "").trim()

        return when (verb) {
            "tap" -> coords(rest, 2)?.let { Parsed.Ok(Cmd.Tap(it[0], it[1])) }
                ?: Parsed.Bad("tap needs X Y")

            "double" -> coords(rest, 2)?.let { Parsed.Ok(Cmd.DoubleTap(it[0], it[1])) }
                ?: Parsed.Bad("double needs X Y")

            "long" -> coords(rest, 2)?.let { Parsed.Ok(Cmd.LongPress(it[0], it[1])) }
                ?: Parsed.Bad("long needs X Y")

            "swipe" -> {
                val c = coords(rest, 4) ?: return Parsed.Bad("swipe needs X1 Y1 X2 Y2")
                val duration = rest.trim().split(Regex("\\s+")).getOrNull(4)?.toIntOrNull()
                    ?: 300
                Parsed.Ok(Cmd.Swipe(c[0], c[1], c[2], c[3], duration.coerceIn(50, 5_000)))
            }

            "scroll" -> coords(rest, 4)?.let { Parsed.Ok(Cmd.Scroll(it[0], it[1], it[2], it[3])) }
                ?: Parsed.Bad("scroll needs X Y DX DY")

            "type" -> quoted(rest)?.let { text ->
                if (text.length > MAX_TYPE_CHARS) Parsed.Bad("type text longer than $MAX_TYPE_CHARS chars")
                else Parsed.Ok(Cmd.TypeText(text))
            } ?: Parsed.Bad("type needs one quoted string")

            "press" -> {
                val key = rest.lowercase().removePrefix("+")
                when {
                    key.isEmpty() -> Parsed.Bad("press needs a key name")
                    key.contains('+') -> Parsed.Bad("single key per line: press back | home | enter | …")
                    key !in KEYS -> Parsed.Bad("unknown key '$key' (allowed: ${KEYS.joinToString()})")
                    else -> Parsed.Ok(Cmd.Press(key))
                }
            }

            "open" -> quoted(rest)?.let {
                if (it.isEmpty() || it.length > MAX_TEXT_CHARS) Parsed.Bad("open needs an app name")
                else Parsed.Ok(Cmd.Open(it))
            } ?: Parsed.Bad("open needs one quoted string")

            "wait" -> {
                val ms = rest.toIntOrNull()
                if (ms == null || ms < 0 || ms > MAX_WAIT_MS) Parsed.Bad("wait must be 0-$MAX_WAIT_MS ms")
                else Parsed.Ok(Cmd.Wait(ms))
            }

            "inspect" -> {
                val c = coords(rest, 4) ?: return Parsed.Bad("inspect needs X Y W H")
                if (c[2] < 1 || c[3] < 1) Parsed.Bad("inspect needs positive W H")
                else Parsed.Ok(Cmd.Inspect(c[0], c[1], c[2], c[3]))
            }

            "say" -> quoted(rest)?.let {
                if (it.isBlank()) Parsed.Bad("say needs text") else Parsed.Ok(Cmd.Say(it))
            } ?: Parsed.Bad("say needs one quoted string")

            "note" -> quoted(rest)?.let {
                if (it.isBlank()) Parsed.Bad("note needs text") else Parsed.Ok(Cmd.Note(it))
            } ?: Parsed.Bad("note needs one quoted string")

            "done" -> {
                val summary = quoted(rest) ?: rest.ifBlank { "done" }
                Parsed.Ok(Cmd.Done(summary))
            }

            else -> Parsed.Bad("unknown command '$verbRaw'")
        }
    }

    /** N integers, clamped to the 0-1000 grid (skipped for W/H-like sizes). */
    private fun coords(rest: String, count: Int): List<Int>? {
        if (rest.isEmpty()) return null
        val nums = rest.trim().split(Regex("\\s+")).map { it.toIntOrNull() ?: return null }
        if (nums.size < count) return null
        return nums.take(count).map { it.coerceIn(0, GRID) }
    }

    /**
     * One double-quoted string with \n \\ \" escapes; returns null when the
     * line is not exactly `quoted text` (trailing words are ignored).
     */
    fun quoted(rest: String): String? {
        val s = rest.trim()
        if (!s.startsWith("\"")) return null
        val sb = StringBuilder()
        var i = 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length -> {
                    when (s[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        else -> sb.append(s[i + 1])
                    }
                    i += 2
                }
                c == '"' -> return sb.toString()
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return null // unterminated quote
    }
}
