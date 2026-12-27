package dev.codexmobile

import android.content.Intent
import android.media.MediaRecorder
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.File

class ChatScreen(main: MainActivity) : Screen(main), ChatSession.View {
    override val view: LinearLayout = main.column()
    private val chips = main.row()
    private val skillRow = main.column().apply { setPadding(main.dp(10), 0, main.dp(10), 0) }
    private val gauge = main.column().apply { setPadding(main.dp(10), main.dp(4), main.dp(10), main.dp(4)) }
    private val list = main.column(12)
    private val scroll = ScrollView(main).apply { addView(list) }
    private val streaming = main.label("").apply { setTextIsSelectable(false) }
    private val field = main.input("Enter a message", lines = 1).apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 5
    }
    private val send = main.button("Send", true) { if (ChatSession.running) ChatSession.stop() else submit() }
    private var redrawQueued = false
    private var recorder: MediaRecorder? = null
    private val mic: TextView = main.button("Voice") { voice() }

    init {
        chips.setPadding(main.dp(10), main.dp(8), main.dp(10), main.dp(4))
        view.add(chips)
        view.add(skillRow)
        view.add(gauge)
        view.add(scroll, height = 0, weight = 1f)
        val bottom = main.row().apply {
            setPadding(main.dp(10), main.dp(8), main.dp(10), main.dp(8))
            gravity = Gravity.BOTTOM
        }
        bottom.add(field, width = 0, weight = 1f)
        bottom.add(mic, width = WRAP, start = 6)
        bottom.add(send, width = WRAP, start = 6)
        view.add(bottom)
        ChatSession.view = this
        drawChips()
        messagesChanged()
        runningChanged()
    }

    override fun closed() {
        if (ChatSession.view === this) ChatSession.view = null
        stopRecording()?.delete()
    }

    private fun drawChips() {
        chips.removeAllViews()
        skillRow.removeAllViews()
        fun pick(backend: Backend) {
            Settings.backend = backend
            drawChips()
            main.refreshStatus()
            messagesChanged()
        }
        val local = Settings.backend == Backend.LOCAL
        val agent = ChatSession.mode == Mode.AGENT
        chips.add(main.toggle("Local", local) { pick(Backend.LOCAL) }, width = 0, weight = 1f)
        chips.add(main.toggle("API", !local) { pick(Backend.API) }, width = 0, weight = 1f, start = 5)
        chips.add(main.toggle(if (agent) "Agent on" else "Agent off", agent) {
            ChatSession.mode = if (agent) Mode.CHAT else Mode.AGENT
            drawChips()
            drawGauge()
        }, width = 0, weight = 1.35f, start = 5)
        chips.add(main.button("Menu") { menu() }, width = 0, weight = 1.05f, start = 5)
        ChatSession.skill?.let { skill ->
            skillRow.add(main.toggle("Skill: ${skill.name}  ×", true) { ChatSession.skill = null; drawChips(); drawGauge() }, top = 4)
        }
    }

    private fun submit() {
        val text = field.text.toString().trim()
        if (text.isEmpty()) return
        Ai.problem(Settings.backend)?.let { return main.toast(it) }
        field.setText("")
        ChatSession.send(text)
    }

    private fun menu() {
        val items = listOf(
            "Change AI model", "New conversation", "Past conversations", "Search history", "Context window", "Hand off to a new chat", "Load a handoff file",
            "Choose a skill", "Delete this conversation",
        )
        main.choose("Menu", items) { pick ->
            if (ChatSession.running && pick != 7) return@choose main.toast("Stop the running reply first.")
            when (pick) {
                0 -> changeModel()
                1 -> ChatSession.open(Conversation.create())
                2 -> {
                    val chats = Conversation.files().take(100).mapNotNull { runCatching { Conversation.load(it) }.getOrNull() }
                    if (chats.isEmpty()) main.toast("No saved conversations yet") else
                        main.choose("Conversations", chats.map { it.title }) { ChatSession.open(chats[it]) }
                }
                3 -> searchHistory(main)
                4 -> main.show(ContextScreen(main))
                5 -> handOff(main)
                6 -> loadPill(main)
                7 -> main.show(SkillsScreen(main))
                8 -> main.confirm("Delete conversation?", ChatSession.conversation.title, "Delete") {
                    ChatSession.conversation.file.delete()
                    ChatSession.open(Conversation.create())
                }
            }
        }
    }

    /** Every AI that is ready to use: models on the phone, and providers with a key. */
    private fun changeModel() {
        val local = Models.installed()
        val online = Provider.values().filter { if (it == Provider.CUSTOM) Settings.customUrl.isNotEmpty() else Settings.hasKey(it) }
        val items = local.map { "On this phone: ${it.name.removeSuffix(".gguf")}" } + online.map { "${it.title}: ${Settings.modelOf(it).ifEmpty { "choose a model" }}" } +
            listOf("Download a free model", "Set up an online AI")
        main.choose("AI model", items) { pick ->
            when {
                pick < local.size -> main.startModel(local[pick]) { drawChips(); main.refreshStatus(); messagesChanged() }
                pick < local.size + online.size -> {
                    Settings.provider = online[pick - local.size]
                    Settings.backend = Backend.API
                    main.open(0)
                    main.pickModel { main.open(0) }
                }
                pick == items.size - 2 -> main.open(3)
                else -> main.open(4)
            }
        }
    }

    // region voice

    private var recording: File? = null

    private fun voice() {
        if (recorder != null) {
            val audio = stopRecording() ?: return main.toast("Recording too short")
            mic.text = "…"
            main.background({
                try { Ai.transcribe(audio, Cancel()) } finally { audio.delete(); App.ui.post { mic.text = "VOICE" } }
            }) { field.append(it) }
            return
        }
        if (Settings.backend == Backend.LOCAL) {
            // The phone's own speech recognition; works offline if its language pack is installed.
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fil-PH")
            main.launch(intent) { data ->
                data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { field.append(it) }
            }
            return
        }
        Ai.mediaProblem()?.let { return main.toast(it) }
        main.withMicrophone {
            val file = File(main.cacheDir, "voice.m4a")
            @Suppress("DEPRECATION")
            val next = MediaRecorder()
            try {
                next.setAudioSource(MediaRecorder.AudioSource.MIC)
                next.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                next.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                next.setAudioSamplingRate(16000)
                next.setAudioEncodingBitRate(32000)
                next.setOutputFile(file.path)
                next.prepare()
                next.start()
                recorder = next
                recording = file
                mic.text = "DONE"
            } catch (e: Exception) {
                next.release()
                main.toast("Microphone unavailable: ${e.message}")
            }
        }
    }

    private fun stopRecording(): File? {
        val active = recorder ?: return null
        recorder = null
        val file = recording
        return try {
            active.stop()
            file
        } catch (_: RuntimeException) {
            file?.delete() // stopped before any sound was recorded
            null
        } finally {
            active.release()
            mic.text = "VOICE"
        }
    }

    // endregion

    override fun engineChanged() {
        if (ChatSession.conversation.messages.isEmpty()) messagesChanged()
    }

    override fun runningChanged() {
        send.text = if (ChatSession.running) "STOP" else "SEND"
        view.keepScreenOn = ChatSession.running
    }

    override fun streamChanged() {
        if (redrawQueued) return
        redrawQueued = true
        App.ui.postDelayed({
            redrawQueued = false
            drawStream()
        }, 120) // redrawing for every token would slow the model down on this CPU
    }

    private fun drawStream() {
        val follow = scroll.scrollY + scroll.height >= list.height - main.dp(80)
        streaming.text = when {
            ChatSession.stream.isNotEmpty() -> ChatSession.stream
            ChatSession.status.isNotEmpty() -> ChatSession.status
            ChatSession.thinking -> "Thinking…"
            Settings.backend == Backend.LOCAL -> "Reading the prompt… This takes longer on Local AI."
            else -> "Waiting for the reply…"
        }
        if (follow) scroll.post { scroll.scrollTo(0, list.height) }
    }

    override fun messagesChanged() {
        list.removeAllViews()
        val messages = ChatSession.conversation.messages
        val memory = ChatSession.conversation.memory
        drawGauge()
        if (messages.isEmpty() && memory.text.isEmpty()) empty()
        if (memory.covered == 0 && memory.text.isNotEmpty()) boundary("Handoff notes loaded")
        val from = maxOf(0, messages.size - 80)
        if (memory.covered in 1..from) boundary("${memory.covered} older messages summarized")
        for (i in from until messages.size) {
            if (memory.covered > from && i == memory.covered) boundary("Above: summarized for the AI")
            draw(messages[i])
        }
        if (memory.covered > from && memory.covered == messages.size) boundary("Above: summarized for the AI")
        if (ChatSession.running && ChatSession.approval == null) {
            list.add(streaming, top = 12)
            drawStream()
        }
        ChatSession.approval?.let(::drawApproval)
        if (ChatSession.error.isNotEmpty()) list.add(main.label(ChatSession.error, 14f, tone.danger), top = 12)
        scroll.post { scroll.scrollTo(0, if (messages.isEmpty()) 0 else list.height) }
    }

    /** Marks where the messages the AI reads in full begin. */
    private fun boundary(text: String) = list.add(main.row().apply {
        add(main.rule(), width = 0, height = main.dp(1), weight = 1f)
        add(main.label(text.uppercase(), 10f, tone.accent), width = WRAP, start = 8)
        add(main.rule(), width = 0, height = main.dp(1), weight = 1f, start = 8)
        minimumHeight = main.dp(48)
        setOnClickListener { if (!ChatSession.running) main.show(ContextScreen(main)) }
    }, top = 8)

    private fun drawGauge() {
        gauge.removeAllViews()
        val usage = ContextScreen.usage()
        gauge.add(main.meter("Context window", "%,d / %,d".format(usage.used, usage.limit), usage.used.toFloat() / usage.limit))
        gauge.setOnClickListener { if (!ChatSession.running) main.show(ContextScreen(main)) }
    }

    private fun empty() {
        val api = Ai.problem(Backend.API) == null
        val files = App.workspace.walkTopDown().filter { it.isFile }.take(1000).count()
        val links = listOf("LOCAL AI" to (Engine.state == Engine.State.READY), "API" to api, "WORKSPACE" to (files > 0))
        list.add(main.label("FIELD CONSOLE / ${if (Settings.backend == Backend.LOCAL) "LOCAL AI" else "${Settings.provider.title} / ${Settings.model}".uppercase()}", 11f, tone.muted), top = 8)
        list.add(main.headline("What should we build?"), top = 4)
        list.add(main.panel("Link scanner", "${links.count { it.second }} / 3 ready") {
            add(ScannerView(main, links), top = 12, height = main.dp(190))
            val stats = main.row()
            stats.add(main.stat("Model RAM", Models.size(Engine.model?.takeIf { Engine.state == Engine.State.READY }?.length() ?: 0), "local"), width = 0, weight = 1f)
            stats.add(main.stat("Context", "%,d".format(Settings.context), "tokens"), width = 0, weight = 1f, start = 6)
            stats.add(main.stat("Files", if (files >= 1000) "1000+" else "$files", "workspace"), width = 0, weight = 1f, start = 6)
            add(stats, top = 14)
            Ai.problem(Settings.backend)?.let {
                add(main.label(it, 13f, tone.muted), top = 12)
                val row = main.row()
                row.add(main.button("Free on phone", true) { main.open(3) }, width = 0, weight = 1f)
                row.add(main.button("Free online") { if (!api) Settings.provider = Provider.OPENROUTER; main.open(4) }, width = 0, weight = 1f, start = 8)
                add(row, top = 12)
            }
        }, top = 14)
        list.add(main.panel("Quick start") {
            listOf("Build a simple calculator web page", "Explain what an API is in simple words", "Plan how I can learn programming").forEachIndexed { i, text ->
                if (i == 0) add(android.view.View(main), height = main.dp(6))
                addEntry(main.entry(text, "") { field.setText(text); field.setSelection(text.length) }, i == 0)
            }
        }, top = 12)
    }

    private fun draw(message: JSONObject) {
        val content = message.optString("content")
        when (message.getString("role")) {
            "user" -> list.add(main.column(12).apply {
                background = main.frame(Frame.PANEL)
                add(main.caps("You", 11f, tone.muted), start = 4)
                add(main.label(content).apply { setTextIsSelectable(true) }, top = 4, start = 4)
            }, top = 14)
            "assistant" -> {
                if (content.isNotBlank()) {
                    list.add(main.caps("Codex", 11f, tone.accent), top = 14)
                    list.add(main.label(markdown(content)).apply { setTextIsSelectable(true); setLineSpacing(0f, 1.15f) }, top = 4)
                    list.add(main.row().apply {
                        fun action(name: String, run: () -> Unit) = add(main.label(name.uppercase(), 11f, tone.muted).apply {
                            setPadding(0, main.dp(12), main.dp(20), main.dp(12))
                            setOnClickListener { run() }
                        }, width = WRAP)
                        action("Copy") { main.copy(content) }
                        action("Read aloud") { main.speakLocally(content) }
                        action("Save to files") {
                            main.ask("Save as", "file name", "reply.md") { name ->
                                main.background({
                                    val file = Workspace(App.workspace).resolve(name)
                                    if (file.exists()) throw java.io.IOException("A file with that name already exists")
                                    file.parentFile?.mkdirs()
                                    file.writeText(content)
                                }) { main.toast("Saved to Files") }
                            }
                        }
                    })
                }
                val calls = message.optJSONArray("tool_calls") ?: return
                for (i in 0 until calls.length()) {
                    val function = calls.getJSONObject(i).getJSONObject("function")
                    detail("Tool: ${function.getString("name")}", function.getString("arguments"))
                }
            }
            "tool" -> detail("Result", content)
        }
    }

    /** One quiet line that opens the full text when tapped. */
    private fun detail(title: String, text: String) {
        val preview = text.replace(Regex("\\s+"), " ").take(70)
        list.add(main.label("$title  $preview", 12f, tone.muted).apply {
            setPadding(main.dp(10), main.dp(10), main.dp(10), main.dp(10))
            maxLines = 2
            pressable(main.frame(Frame.PLAIN)) { main.show(TextScreen(main, title, text) { main.open(0) }) }
        }, top = 6)
    }

    private fun drawApproval(request: ChatSession.Approval) {
        val card = main.panel("Approval required") {}
        card.add(main.label(request.title, 14f, tone.accent), top = 8)
        card.add(main.label(request.detail.take(4000), 12f), top = 8)
        if (request.detail.length > 4000) {
            card.add(main.button("View all") { main.show(TextScreen(main, request.title, request.detail) { main.open(0) }) }, top = 8)
        }
        val buttons = main.row()
        buttons.add(main.button("Deny") { request.answer(false) }, width = 0, weight = 1f)
        buttons.add(main.button("Allow", true) { request.answer(true) }, width = 0, weight = 1f, start = 8)
        card.add(buttons, top = 12)
        list.add(card, top = 12)
    }
}

/** Read-only text page. */
class TextScreen(main: MainActivity, title: String, text: String, private val onBack: () -> Unit) : Screen(main) {
    override val view: View = main.column(12).apply {
        val top = main.row()
        top.add(main.caps(title), width = 0, weight = 1f)
        top.add(main.button("Copy") { main.copy(text) }, width = WRAP)
        add(top)
        add(ScrollView(main).apply {
            addView(main.label(text.take(100_000), 12f).apply { setTextIsSelectable(true) })
        }, top = 8, height = 0, weight = 1f)
    }

    override fun back(): Boolean {
        onBack()
        return true
    }
}
