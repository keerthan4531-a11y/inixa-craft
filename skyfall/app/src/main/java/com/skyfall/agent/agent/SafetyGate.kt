package com.skyfall.agent.agent

/**
 * Safety gate — allow / confirm / deny every command before it runs.
 * A direct port of Freefall's `safety/gate.py`, slimmed for Android:
 *
 *  1. Hard deny: unsafe keys, shell-destructive text, Guide-mode mutations.
 *  2. Always confirm: multi-line typing (a newline can hit Send), opening
 *     an external link, typing into a field whose own label is risky
 *     (Delete / Send / Pay / Password — the "floor" from Freefall).
 *  3. Everything else runs without asking. Dry-run is handled by the
 *     executor, not here: the gate answers the same in every mode.
 */
class SafetyGate(
    private val mode: () -> AgentRuntime.Mode,
    private val confirmationsOn: () -> Boolean,
    private val focusedLabel: () -> String?,
) {

    enum class Verdict { ALLOW, CONFIRM, DENY }

    data class Result(val verdict: Verdict, val reason: String = "")

    companion object {
        private val SHELL_DENY = Regex(
            """(?i)\b(rm\s+-rf|mkfs|dd\s+if=|sudo\s+|format\s+[a-z]:|del\s+/[sf])"""
        )
        private val RISKY_LABEL = Regex(
            """(?i)\b(delete|remove|erase|send|submit|pay|purchase|buy|sign\s*in|log\s*in|password|otp)\b"""
        )
        private val UNSAFE_KEYS = setOf("power", "sleep", "reboot", "shutdown")
    }

    fun check(cmd: Cmd): Result {
        // 1. Hard denies -----------------------------------------------------
        if (cmd is Cmd.Press && cmd.key in UNSAFE_KEYS) {
            return Result(Verdict.DENY, "unsafe key '${cmd.key}'")
        }
        if (cmd is Cmd.TypeText && SHELL_DENY.containsMatchIn(cmd.text)) {
            return Result(Verdict.DENY, "destructive text")
        }
        if (mode() == AgentRuntime.Mode.GUIDE && cmd.mutating) {
            return Result(Verdict.DENY, "guide mode never acts")
        }

        // 2. Always-confirm rules -------------------------------------------
        if (confirmationsOn()) {
            if (cmd is Cmd.TypeText && cmd.text.contains('\n')) {
                return Result(Verdict.CONFIRM, "multi-line text can press Send mid-way")
            }
            if (cmd is Cmd.Open && (cmd.target.startsWith("http://") || cmd.target.startsWith("https://"))) {
                return Result(Verdict.CONFIRM, "opens a link outside the app")
            }
            if (cmd is Cmd.TypeText || cmd is Cmd.Tap || cmd is Cmd.DoubleTap) {
                val label = focusedLabel()
                if (label != null && RISKY_LABEL.containsMatchIn(label)) {
                    return Result(Verdict.CONFIRM, "focused control looks risky: \"$label\"")
                }
            }
        }

        // 3. Floor is empty → allow -----------------------------------------
        return Result(Verdict.ALLOW)
    }
}
