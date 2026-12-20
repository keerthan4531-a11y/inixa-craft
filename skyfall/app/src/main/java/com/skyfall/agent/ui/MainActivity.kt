package com.skyfall.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.skyfall.agent.R
import com.skyfall.agent.SkyfallApp
import com.skyfall.agent.agent.AgentRuntime
import com.skyfall.agent.a11y.SkyfallAccessibility
import com.skyfall.agent.databinding.ActivityMainBinding
import com.skyfall.agent.screen.ScreenCapture
import com.skyfall.agent.screen.ScreenCaptureService
import com.skyfall.agent.voice.VoiceInput
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ChatAdapter
    private var voice: VoiceInput? = null
    private var pendingTask: String? = null

    /** True between launching the capture consent dialog and its callback. */
    private var captureFlow = false

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                captureFlow = true
                ScreenCaptureService.start(this, result.resultCode, result.data!!)
                // The service sets isRunning asynchronously; resume the task
                // once the projection is actually up (never re-prompt).
                binding.root.postDelayed({
                    captureFlow = false
                    refreshChips()
                    if (ScreenCapture.isRunning) {
                        pendingTask?.let { task ->
                            pendingTask = null
                            startTask(task)
                        }
                    } else {
                        Toast.makeText(this, "Screen capture failed to start", Toast.LENGTH_SHORT).show()
                    }
                }, 800)
            } else {
                captureFlow = false
                pendingTask = null
                Toast.makeText(this, "Screen capture cancelled", Toast.LENGTH_SHORT).show()
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
            if (perms[Manifest.permission.RECORD_AUDIO] != true) {
                Toast.makeText(this, "Mic off — type instead, or grant it in Settings", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = ChatAdapter()
        binding.chatList.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.chatList.adapter = adapter

        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java)); true
                }
                R.id.action_a11y -> {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); true
                }
                R.id.action_overlay -> {
                    if (Settings.canDrawOverlays(this)) {
                        Toast.makeText(this, "Companion overlay is on", Toast.LENGTH_SHORT).show()
                    } else {
                        // Freefall-style floating dot: grant "Display over other apps".
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:$packageName"),
                            )
                        )
                    }
                    true
                }
                R.id.action_clear -> {
                    AgentRuntime.clearChat(); true
                }
                else -> false
            }
        }
        binding.toolbar.inflateMenu(R.menu.menu_main)

        binding.modeChip.setOnClickListener { cycleMode() }
        binding.chipScreen.setOnClickListener { requestCapture() }
        binding.chipA11y.setOnClickListener {
            Toast.makeText(this, "Enable Skyfall in the Accessibility list", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.chipModel.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnSend.setOnClickListener { sendFromInput() }
        binding.btnStop.setOnClickListener { AgentRuntime.stop() }
        binding.inputField.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendFromInput(); true
            } else false
        }

        setupMic()
        observeRuntime()
        requestMissingPermissions()
        offerFirstRun()
    }

    override fun onResume() {
        super.onResume()
        refreshChips()
        if (captureFlow) return // consent dialog / service still starting
        // A pending task resumes once permissions land.
        pendingTask?.let { task ->
            when {
                !ScreenCapture.isRunning -> requestCapture(task)
                !SkyfallAccessibility.enabled() -> {
                    Toast.makeText(this, "Turn on Skyfall in Accessibility, then send again", Toast.LENGTH_LONG).show()
                    pendingTask = null
                }
                else -> {
                    pendingTask = null
                    startTask(task)
                }
            }
        }
    }

    override fun onDestroy() {
        voice?.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------ send flow

    private fun sendFromInput() {
        val task = binding.inputField.text?.toString()?.trim().orEmpty()
        if (task.isEmpty()) return
        binding.inputField.setText("")
        startTask(task)
    }

    private fun startTask(task: String) {
        when {
            !ScreenCapture.isRunning -> {
                pendingTask = task
                requestCapture(task)
            }
            !SkyfallAccessibility.enabled() -> {
                pendingTask = task
                Toast.makeText(this, "Enable Skyfall in Accessibility first", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            else -> {
                pendingTask = null
                if (!AgentRuntime.start(this, task)) {
                    Toast.makeText(this, "A task is already running — press Stop first", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun requestCapture(task: String? = null) {
        if (ScreenCapture.isRunning) {
            Toast.makeText(this, "Screen capture is on", Toast.LENGTH_SHORT).show()
            refreshChips()
            return
        }
        pendingTask = task ?: pendingTask
        val mpm = getSystemService(MediaProjectionManager::class.java)
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun cycleMode() {
        val next = when (AgentRuntime.mode.value) {
            AgentRuntime.Mode.DRY_RUN -> AgentRuntime.Mode.DRIVE
            AgentRuntime.Mode.DRIVE -> AgentRuntime.Mode.GUIDE
            AgentRuntime.Mode.GUIDE -> AgentRuntime.Mode.DRY_RUN
        }
        AgentRuntime.setMode(next)
        renderMode(next)
    }

    private fun renderMode(mode: AgentRuntime.Mode) {
        binding.modeChip.text = "Mode: ${mode.name}"
        binding.modeChip.setTextColor(
            ContextCompat.getColor(
                this,
                when (mode) {
                    AgentRuntime.Mode.DRY_RUN -> R.color.warn
                    AgentRuntime.Mode.DRIVE -> R.color.ok
                    AgentRuntime.Mode.GUIDE -> R.color.brand
                }
            )
        )
    }

    // --------------------------------------------------------------- voice

    private fun setupMic() {
        val locale = SkyfallApp.settings.current().speechLocale
        voice = VoiceInput(this, locale)

        binding.btnMic.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    if (!voice!!.isAvailable()) {
                        Toast.makeText(this, "Speech recognition not available", Toast.LENGTH_SHORT).show()
                        true
                    } else {
                        Toast.makeText(this, getString(R.string.talk), Toast.LENGTH_SHORT).show()
                        voice!!.start(
                            onPartial = { text -> binding.inputField.setText(text) },
                            onFinal = { text ->
                                binding.inputField.setText(text)
                                sendFromInput()
                            },
                            onError = { msg ->
                                if (msg != "no match — try again") {
                                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    voice?.cancel()
                    true
                }
                else -> false
            }
        }
    }

    // -------------------------------------------------------------- runtime

    private fun observeRuntime() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AgentRuntime.items.collect { list ->
                        val atBottom = isNearBottom()
                        adapter.submitList(list) {
                            if (atBottom || list.lastOrNull()?.kind == com.skyfall.agent.agent.ChatItem.Kind.USER) {
                                binding.chatList.scrollToPosition(adapter.itemCount - 1)
                            }
                        }
                    }
                }
                launch {
                    AgentRuntime.state.collect { state ->
                        when (state) {
                            is AgentRuntime.State.Confirming ->
                                Toast.makeText(
                                    this@MainActivity,
                                    "Waiting for approval: ${state.reason}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            is AgentRuntime.State.Failed ->
                                Toast.makeText(this@MainActivity, state.message, Toast.LENGTH_LONG).show()
                            else -> Unit
                        }
                        refreshChips()
                    }
                }
                launch {
                    AgentRuntime.mode.collect { renderMode(it) }
                }
            }
        }
    }

    private fun isNearBottom(): Boolean {
        val lm = binding.chatList.layoutManager as LinearLayoutManager
        return lm.findLastVisibleItemPosition() >= adapter.itemCount - 2
    }

    private fun refreshChips() {
        val screenOn = ScreenCapture.isRunning
        binding.chipScreen.text = if (screenOn) "SCREEN ✓" else "SCREEN ✗"
        binding.chipScreen.setTextColor(
            ContextCompat.getColor(this, if (screenOn) R.color.ok else R.color.err)
        )

        val a11yOn = SkyfallAccessibility.enabled()
        binding.chipA11y.text = if (a11yOn) "CONTROL ✓" else "CONTROL ✗"
        binding.chipA11y.setTextColor(
            ContextCompat.getColor(this, if (a11yOn) R.color.ok else R.color.err)
        )

        val s = SkyfallApp.settings.current()
        binding.chipModel.text = "MODEL ${s.modelId}"
        renderMode(AgentRuntime.mode.value)
    }

    private fun requestMissingPermissions() {
        val wanted = buildList {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.RECORD_AUDIO)
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (wanted.isNotEmpty()) permissionLauncher.launch(wanted.toTypedArray())
    }

    private fun offerFirstRun() {
        val s = SkyfallApp.settings.current()
        if (s.firstRun) {
            AgentRuntime.append(
                com.skyfall.agent.agent.ChatItem.Kind.SYSTEM,
                "Welcome to Skyfall. 1) Settings → pick an endpoint — keyless picks: ChatGAI " +
                    "(22 models), Begamob, Pollinations — then Test connection. " +
                    "2) Tap SCREEN and grant capture. 3) Enable Skyfall in Accessibility. " +
                    "4) Menu → Companion overlay for the floating dot (App info → ⋮ → Allow " +
                    "restricted settings first). 5) Type a task and hit send. Mode starts in " +
                    "DRY-RUN — nothing is touched until you switch to DRIVE.",
            )
            SkyfallApp.settings.update(s.copy(firstRun = false))
        }
    }
}
