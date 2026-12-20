package com.skyfall.agent.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.skyfall.agent.SkyfallApp
import com.skyfall.agent.a11y.SkyfallAccessibility
import com.skyfall.agent.net.EndpointCatalog
import com.skyfall.agent.net.LlmClient
import com.skyfall.agent.net.LlmException
import com.skyfall.agent.net.Msg
import com.skyfall.agent.overlay.CompanionOverlay
import com.skyfall.agent.screen.ScreenCapture
import com.skyfall.agent.voice.Speaker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/** One row in the chat / activity list. */
data class ChatItem(
    val id: Long,
    val kind: Kind,
    val text: String,
    val ts: Long = System.currentTimeMillis(),
) {
    enum class Kind { USER, AGENT, LOG, ERROR, SYSTEM }
}

/**
 * The on-device brain: capture frame → stream model → parse lines as they
 * arrive → safety gate → execute through the AccessibilityService → feed
 * results back → next turn. Freefall's Python brain loop, in Kotlin, with
 * the provider endpoints called straight from the phone.
 */
object AgentRuntime {

    enum class Mode { DRY_RUN, DRIVE, GUIDE }

    sealed class State {
        object Idle : State()
        data class Running(val turn: Int) : State()
        data class Confirming(val reason: String) : State()
        data class Finished(val summary: String) : State()
        data class Failed(val message: String) : State()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var pendingConfirm: CompletableDeferred<Boolean>? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ids = AtomicLong(0)

    private val _state = kotlinx.coroutines.flow.MutableStateFlow<State>(State.Idle)
    val state: kotlinx.coroutines.flow.StateFlow<State> = _state

    private val _items = kotlinx.coroutines.flow.MutableStateFlow<List<ChatItem>>(emptyList())
    val items: kotlinx.coroutines.flow.StateFlow<List<ChatItem>> = _items

    private val _mode = kotlinx.coroutines.flow.MutableStateFlow(Mode.DRY_RUN)
    val mode: kotlinx.coroutines.flow.StateFlow<Mode> = _mode

    var lastInspectedB64: String? = null
        private set

    // ---------------------------------------------------------------- public

    fun setMode(m: Mode) {
        _mode.value = m
        CompanionOverlay.setColor(modeColor(m))
        append(ChatItem.Kind.SYSTEM, "Mode: ${m.name}")
    }

    private fun modeColor(m: Mode): Int = when (m) {
        Mode.DRY_RUN -> 0xD29922.toInt() // amber — planning only
        Mode.DRIVE -> 0x3FB950.toInt()   // green — acting
        Mode.GUIDE -> 0x4C8DFF.toInt()   // blue — teaching
    }

    fun isRunning(): Boolean = job?.isActive == true

    /** Start a task. Returns false when a task is already running. */
    fun start(context: Context, task: String): Boolean {
        if (isRunning()) return false
        val appContext = context.applicationContext
        append(ChatItem.Kind.USER, task)
        job = scope.launch {
            AgentService.start(appContext)
            if (!CompanionOverlay.show(appContext, modeColor(_mode.value))) {
                append(
                    ChatItem.Kind.LOG,
                    "companion dot off — menu → Companion overlay to grant permission",
                )
            }
            try {
                runLoop(appContext, task.trim())
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.value = State.Idle
                append(ChatItem.Kind.SYSTEM, "Stopped.")
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                append(ChatItem.Kind.ERROR, "Failed: $msg")
                if (msg.contains("401") || msg.contains("auth_error") ||
                    msg.contains("CHATGPT_ACCESS_TOKEN", ignoreCase = true)
                ) {
                    append(
                        ChatItem.Kind.SYSTEM,
                        "That endpoint wants a login token. Fix: Settings → paste the token " +
                            "(CLI's CHATGPT_ACCESS_TOKEN) into API key — or switch to a keyless " +
                            "endpoint: ChatGAI (22 models), Begamob, Pollinations, Vireonix, " +
                            "MiniMax, Ergo, Toolxz. Test connection first.",
                    )
                }
                _state.value = State.Failed(msg)
            } finally {
                pendingConfirm?.complete(false)
                pendingConfirm = null
                CompanionOverlay.hide()
                AgentService.stop(appContext)
            }
        }
        return true
    }

    fun stop() {
        job?.cancel()
        pendingConfirm?.complete(false)
        pendingConfirm = null
        _state.value = State.Idle
    }

    /** Called by ConfirmReceiver from the notification's Approve / Deny. */
    fun answerConfirm(approve: Boolean) {
        pendingConfirm?.complete(approve)
    }

    fun clearChat() {
        synchronized(itemsLock) { _items.value = emptyList() }
    }

    fun append(kind: ChatItem.Kind, text: String) {
        if (text.isEmpty()) return
        synchronized(itemsLock) { _items.value = _items.value + ChatItem(ids.incrementAndGet(), kind, text) }
    }

    private fun updateItem(id: Long, text: String) {
        synchronized(itemsLock) {
            _items.value = _items.value.map { if (it.id == id) it.copy(text = text) else it }
        }
    }

    private val itemsLock = Any()

    // ------------------------------------------------------------ the loop

    private suspend fun runLoop(ctx: Context, task: String) = withContext(Dispatchers.Default) {
        val settings = SkyfallApp.settings.current()
        val endpoint = EndpointCatalog.byId(settings.providerId)
            ?: EndpointCatalog.all.first()
        val model = settings.modelId.ifBlank { endpoint.models.firstOrNull() ?: "" }
        if (model.isEmpty()) throw LlmException("no model selected — open Settings")

        if (!ScreenCapture.isRunning) {
            throw LlmException("screen capture is not running — tap SCREEN chip and grant it")
        }

        val llm = LlmClient()
        val gate = SafetyGate(
            mode = { _mode.value },
            confirmationsOn = { settings.confirmations },
            focusedLabel = { SkyfallAccessibility.focusedLabel() },
        )

        val history = mutableListOf<Turn>()
        var doneSeen = false
        var doneSummary = ""
        var nudge = false

        for (turn in 1..settings.maxTurns) {
            if (!isActive) return@withContext
            _state.value = State.Running(turn)
            append(ChatItem.Kind.LOG, "— turn $turn —")

            // 1. Fresh frame ------------------------------------------------
            val frame = withContext(Dispatchers.IO) { ScreenCapture.captureB64() }
                ?: throw LlmException("could not capture a frame")

            val deviceLine = PromptBuilder.deviceLine(
                ScreenCapture.width, ScreenCapture.height,
                SkyfallAccessibility.foregroundLabel(),
            )
            val intro = if (turn == 1) "Task: $task\n$deviceLine"
            else "Continue the task. $deviceLine"
            val userText = if (nudge) "$intro\n\nYour last reply had no valid command lines. Reply with command lines only." else intro

            // 2. Assemble messages (history drops old frames) ----------------
            val messages = buildMessages(history, PromptBuilder.systemPrompt(_mode.value), userText, frame)

            // 3. Stream + execute lines through a channel (Freefall's
            //    dispatch queue: the model keeps writing while we act) -------
            val assistant = StringBuilder()
            val agentItemId = ids.incrementAndGet()
            synchronized(itemsLock) {
                _items.value = _items.value + ChatItem(agentItemId, ChatItem.Kind.AGENT, "")
            }
            val lineChannel = Channel<String>(Channel.UNLIMITED)
            val results = mutableListOf<String>()
            var doneFlag = false
            var summary = ""

            val consumer = launch {
                for (line in lineChannel) {
                    val outcome = processLine(ctx, line, gate, results)
                    if (outcome is LineOutcome.Done) {
                        doneFlag = true
                        summary = outcome.summary
                        break
                    }
                }
            }

            try {
                withContext(Dispatchers.IO) {
                    llm.stream(endpoint, model, settings.apiKey, messages, settings.baseUrlOverride) { delta ->
                        assistant.append(delta)
                        updateItem(agentItemId, assistant.toString().trimEnd())
                        // Drain every complete line into the channel.
                        // (callback is not suspend — trySend; channel is UNLIMITED)
                        while (true) {
                            val nl = assistant.indexOf('\n')
                            if (nl < 0) break
                            val complete = assistant.substring(0, nl)
                            assistant.delete(0, nl + 1)
                            lineChannel.trySend(complete)
                        }
                    }
                    // Hand the trailing partial line over only if it parses
                    // as a whole command (models sometimes skip the last \n).
                    val tail = assistant.toString().trim()
                    if (tail.isNotEmpty() && LineParser.parse(tail) is Parsed.Ok) {
                        lineChannel.trySend(tail)
                    }
                }
            } finally {
                lineChannel.close()
            }
            consumer.join()

            if (doneFlag) {
                doneSeen = true
                doneSummary = summary
                break
            }

            // 4. Feedback turn ---------------------------------------------
            nudge = results.isEmpty()
            val feedback = if (results.isEmpty()) {
                "No valid commands came back. Reply with command lines only."
            } else {
                "Results:\n" + results.joinToString("\n")
            }
            history += Turn(userText = userText, assistantText = assistant.toString(), feedback = feedback)
            if (history.size > 8) history.removeAt(0)
        }

        val summary = when {
            doneSeen -> doneSummary
            else -> "stopped after ${settings.maxTurns} turns"
        }
        append(ChatItem.Kind.SYSTEM, "✓ $summary")
        _state.value = State.Finished(summary)
    }

    // ------------------------------------------------------- line handling

    private sealed class LineOutcome {
        object Ok : LineOutcome()
        data class Done(val summary: String) : LineOutcome()
        data class Stopped(val why: String) : LineOutcome()
    }

    private suspend fun processLine(
        ctx: Context,
        rawLine: String,
        gate: SafetyGate,
        results: MutableList<String>,
    ): LineOutcome {
        val parsed = LineParser.parse(rawLine)
        when (parsed) {
            is Parsed.Blank -> return LineOutcome.Ok
            is Parsed.Bad -> {
                append(ChatItem.Kind.LOG, "✗ ${parsed.reason}")
                results += "`${rawLine.trim()}` → rejected: ${parsed.reason}"
                return LineOutcome.Ok
            }
            is Parsed.Ok -> { /* fall through */ }
        }
        val cmd = (parsed as Parsed.Ok).cmd

        // Safety gate -------------------------------------------------------
        val verdict = gate.check(cmd)
        when (verdict.verdict) {
            SafetyGate.Verdict.DENY -> {
                append(ChatItem.Kind.LOG, "⛔ ${cmd.describe()} — ${verdict.reason}")
                results += "${cmd.describe()} → denied: ${verdict.reason}"
                return LineOutcome.Ok
            }
            SafetyGate.Verdict.CONFIRM -> {
                if (_mode.value == Mode.DRY_RUN) {
                    // Freefall parity: dry-run reports "would ask" and moves on.
                    append(ChatItem.Kind.LOG, "would confirm in drive mode: ${verdict.reason}")
                } else {
                    val approved = askConfirmation(verdict.reason)
                    if (!approved) {
                        append(ChatItem.Kind.LOG, "🚫 ${cmd.describe()} — denied at confirm")
                        results += "${cmd.describe()} → denied at confirmation"
                        return LineOutcome.Ok
                    }
                }
            }
            SafetyGate.Verdict.ALLOW -> Unit
        }

        // Companion dot: glide to the target and pulse (dry-run included —
        // this is where it WOULD act).
        val target = when (cmd) {
            is Cmd.Tap -> cmd.x to cmd.y
            is Cmd.DoubleTap -> cmd.x to cmd.y
            is Cmd.LongPress -> cmd.x to cmd.y
            is Cmd.Swipe -> cmd.x1 to cmd.y1
            is Cmd.Scroll -> cmd.x to cmd.y
            else -> null
        }
        target?.let { (x, y) ->
            CompanionOverlay.moveTo(x, y)
            CompanionOverlay.pulse()
        }

        // Local-only verbs run in every mode -------------------------------
        when (cmd) {
            is Cmd.Say -> {
                append(ChatItem.Kind.AGENT, cmd.text)
                if (SkyfallApp.settings.current().speakReplies) Speaker.say(ctx, cmd.text)
                results += "${cmd.describe()} → ok"
                return LineOutcome.Ok
            }
            is Cmd.Note -> {
                append(ChatItem.Kind.SYSTEM, "note: ${cmd.text}")
                results += "${cmd.describe()} → saved"
                return LineOutcome.Ok
            }
            is Cmd.Done -> {
                results += "${cmd.describe()} → ok"
                return LineOutcome.Done(cmd.summary)
            }
            is Cmd.Wait -> {
                delay(cmd.ms.toLong().coerceIn(0, 10_000))
                results += "${cmd.describe()} → ok"
                return LineOutcome.Ok
            }
            is Cmd.Inspect -> {
                lastInspectedB64 = withContext(Dispatchers.IO) {
                    ScreenCapture.cropB64(cmd.x, cmd.y, cmd.w, cmd.h)
                }
                append(
                    ChatItem.Kind.LOG,
                    if (lastInspectedB64 != null) "🔍 inspected ${cmd.x},${cmd.y} ${cmd.w}×${cmd.h}"
                    else "✗ inspect failed"
                )
                results += "${cmd.describe()} → ${if (lastInspectedB64 != null) "ok" else "no frame"}"
                return LineOutcome.Ok
            }
            else -> Unit
        }

        // Dry-run: plan, don't touch the phone -----------------------------
        if (_mode.value == Mode.DRY_RUN && cmd.mutating) {
            append(ChatItem.Kind.LOG, "DRY-RUN ${cmd.describe()}")
            results += "${cmd.describe()} → dry-run (not executed)"
            return LineOutcome.Ok
        }

        // Execute through the AccessibilityService (binder calls, IO thread) --
        val result = withContext(Dispatchers.IO) { execute(cmd) }
        append(ChatItem.Kind.LOG, (if (result.startsWith("ok")) "▸ " else "✗ ") + cmd.describe() + (if (result == "ok") "" else " — $result"))
        results += "${cmd.describe()} → $result"
        return LineOutcome.Ok
    }

    private suspend fun askConfirmation(reason: String): Boolean {
        append(ChatItem.Kind.LOG, "⚠ confirm: $reason — approve in the notification")
        _state.value = State.Confirming(reason)
        CompanionOverlay.setColor(0xF85149.toInt()) // red while waiting
        ConfirmNotifier.post(SkyfallApp.instance, reason)
        val deferred = CompletableDeferred<Boolean>()
        pendingConfirm = deferred
        val answer = withTimeoutOrNull(60_000) { deferred.await() } ?: false
        pendingConfirm = null
        ConfirmNotifier.cancel(SkyfallApp.instance)
        CompanionOverlay.setColor(modeColor(_mode.value))
        _state.value = State.Running(0)
        return answer
    }

    private fun execute(cmd: Cmd): String = when (cmd) {
        is Cmd.Tap -> SkyfallAccessibility.tap(cmd.x, cmd.y)
        is Cmd.DoubleTap -> SkyfallAccessibility.doubleTap(cmd.x, cmd.y)
        is Cmd.LongPress -> SkyfallAccessibility.longPress(cmd.x, cmd.y)
        is Cmd.Swipe -> SkyfallAccessibility.swipe(cmd.x1, cmd.y1, cmd.x2, cmd.y2, cmd.durationMs)
        is Cmd.Scroll -> SkyfallAccessibility.scroll(cmd.x, cmd.y, cmd.dx, cmd.dy)
        is Cmd.TypeText -> SkyfallAccessibility.typeText(cmd.text)
        is Cmd.Press -> SkyfallAccessibility.press(cmd.key)
        is Cmd.Open -> SkyfallAccessibility.openApp(cmd.target)
        else -> "ok" // local verbs handled above
    }

    // ----------------------------------------------------------- messages

    private data class Turn(val userText: String, val assistantText: String, val feedback: String)

    private fun buildMessages(
        history: List<Turn>,
        system: String,
        userText: String,
        frameB64: String,
    ): List<Msg> {
        val out = mutableListOf(Msg("system", system))
        for (t in history) {
            out += Msg("user", t.userText)
            out += Msg("assistant", t.assistantText)
            out += Msg("user", t.feedback)
        }
        val images = buildList {
            add(frameB64)
            lastInspectedB64?.let {
                add(it)
                // Only attach the zoom once; the next turn gets a fresh frame.
            }
        }
        val text = if (lastInspectedB64 != null) {
            lastInspectedB64 = null
            "$userText\nAn extra zoomed region is attached."
        } else userText
        out += Msg("user", text, images)
        return out
    }
}
