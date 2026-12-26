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
    private val list = main.column(12)
    private val scroll = ScrollView(main).apply { addView(list) }
    private val streaming = main.label("").apply { setTextIsSelectable(false) }
    private val field = main.input("Magtanong…", lines = 1).apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 5
    }
    private val send = main.button("Ipadala", true) { if (ChatSession.running) ChatSession.stop() else submit() }
    private var redrawQueued = false
    private var recorder: MediaRecorder? = null
    private val mic: TextView = main.button("Boses") { voice() }

    init {
        val top = main.row().apply { setPadding(main.dp(12), main.dp(8), main.dp(12), main.dp(4)) }
        top.add(main.label("Codex Mobile", 20f, bold = true), width = 0, weight = 1f)
        top.add(main.button("Menu") { menu() }, width = WRAP)
        view.add(top)
        view.add(android.widget.HorizontalScrollView(main).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(main.dp(12), 0, main.dp(12), main.dp(4))
            clipToPadding = false
            addView(chips)
        })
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
        fun chip(text: String, on: Boolean, click: () -> Unit) = chips.add(main.button(text, on, click).apply { textSize = 13f }, width = WRAP, start = if (chips.childCount == 0) 0 else 6)
        val local = Settings.backend == Backend.LOCAL
        chip(if (local) "Local AI" else "API: ${Settings.model}", true) {
            Settings.backend = if (local) Backend.API else Backend.LOCAL
            drawChips()
            if (ChatSession.conversation.messages.isEmpty()) messagesChanged()
        }
        chip(if (ChatSession.mode == Mode.AGENT) "Agent: ON" else "Agent: OFF", ChatSession.mode == Mode.AGENT) {
            ChatSession.mode = if (ChatSession.mode == Mode.AGENT) Mode.CHAT else Mode.AGENT
            drawChips()
        }
        ChatSession.skill?.let { skill -> chip("Skill: ${skill.name}  ✕", true) { ChatSession.skill = null; drawChips() } }
    }

    private fun submit() {
        val text = field.text.toString().trim()
        if (text.isEmpty()) return
        Ai.problem(Settings.backend)?.let { return main.toast(it) }
        field.setText("")
        ChatSession.send(text)
    }

    private fun menu() {
        val items = listOf("Bagong usapan", "Mga dating usapan", "Pumili ng skill", "Paikliin ang usapan (compact)", "Burahin ang usapang ito")
        main.choose("Menu", items) { pick ->
            if (ChatSession.running && pick != 2) return@choose main.toast("Itigil muna ang tumatakbong sagot.")
            when (pick) {
                0 -> ChatSession.open(Conversation.create())
                1 -> {
                    val chats = Conversation.files().take(100).mapNotNull { runCatching { Conversation.load(it) }.getOrNull() }
                    if (chats.isEmpty()) main.toast("Wala pang naka-save") else
                        main.choose("Mga usapan", chats.map { it.title }) { ChatSession.open(chats[it]) }
                }
                2 -> main.show(SkillsScreen(main))
                3 -> Ai.problem(Settings.backend)?.let { main.toast(it) } ?: ChatSession.compact()
                4 -> main.confirm("Burahin ang usapan?", ChatSession.conversation.title, "Burahin") {
                    ChatSession.conversation.file.delete()
                    ChatSession.open(Conversation.create())
                }
            }
        }
    }

    // region voice

    private var recording: File? = null

    private fun voice() {
        if (recorder != null) {
            val audio = stopRecording() ?: return main.toast("Masyadong maikli")
            mic.text = "…"
            main.background({
                try { Ai.transcribe(audio, Cancel()) } finally { audio.delete(); App.ui.post { mic.text = "Boses" } }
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
        Ai.problem(Backend.API)?.let { return main.toast(it) }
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
                mic.text = "Tapos na"
            } catch (e: Exception) {
                next.release()
                main.toast("Hindi magamit ang mikropono: ${e.message}")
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
            mic.text = "Boses"
        }
    }

    // endregion

    override fun runningChanged() {
        send.text = if (ChatSession.running) "Itigil" else "Ipadala"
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
            ChatSession.thinking -> "Nag-iisip…"
            Settings.backend == Backend.LOCAL -> "Binabasa ang tanong… (mas matagal sa Local AI)"
            else -> "Hinihintay ang sagot…"
        }
        if (follow) scroll.post { scroll.scrollTo(0, list.height) }
    }

    override fun messagesChanged() {
        list.removeAllViews()
        val messages = ChatSession.conversation.messages
        if (messages.isEmpty()) empty()
        messages.takeLast(80).forEach(::draw)
        if (ChatSession.running && ChatSession.approval == null) {
            list.add(streaming, top = 12)
            drawStream()
        }
        ChatSession.approval?.let(::drawApproval)
        if (ChatSession.error.isNotEmpty()) list.add(main.label(ChatSession.error, 15f, R.color.danger), top = 12)
        scroll.post { scroll.scrollTo(0, list.height) }
    }

    private fun empty() {
        list.add(main.label("Ano ang gagawin natin?", 22f, bold = true), top = 24)
        list.add(main.label(
            Ai.problem(Settings.backend) ?: "I-tap ang unang button sa itaas para lumipat sa Local AI o API. Buksan ang Agent para makabasa at makapag-edit ng files.",
            15f, R.color.muted), top = 8)
        listOf("Gumawa ng simpleng web page na calculator", "Ipaliwanag ang API sa simpleng salita", "Gawan ako ng plano sa pag-aaral ng programming").forEach { text ->
            list.add(main.button(text) { field.setText(text); field.setSelection(text.length) }, top = 10)
        }
    }

    private fun draw(message: JSONObject) {
        val content = message.optString("content")
        when (message.getString("role")) {
            "user" -> list.add(main.label(content).apply {
                background = main.box(R.color.mine)
                setPadding(main.dp(12), main.dp(10), main.dp(12), main.dp(10))
                setTextIsSelectable(true)
            }, top = 14)
            "assistant" -> {
                if (content.isNotBlank()) {
                    list.add(main.label(main.markdown(content)).apply { setTextIsSelectable(true); setLineSpacing(0f, 1.12f) }, top = 12)
                    list.add(main.row().apply {
                        fun action(name: String, run: () -> Unit) = add(main.label(name, 13f, R.color.muted, true).apply {
                            setPadding(0, main.dp(12), main.dp(20), main.dp(12))
                            setOnClickListener { run() }
                        }, width = WRAP)
                        action("Kopyahin") { main.copy(content) }
                        action("Basahin") { main.speakLocally(content) }
                        action("I-save sa Files") {
                            main.ask("I-save bilang", "pangalan ng file", "sagot.md") { name ->
                                main.background({
                                    val file = Workspace(App.workspace).resolve(name)
                                    if (file.exists()) throw java.io.IOException("May file nang ganyan ang pangalan")
                                    file.parentFile?.mkdirs()
                                    file.writeText(content)
                                }) { main.toast("Na-save sa Files") }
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
            "tool" -> detail("Resulta", content)
        }
    }

    /** One quiet line that opens the full text when tapped. */
    private fun detail(title: String, text: String) {
        val preview = text.replace(Regex("\\s+"), " ").take(70)
        list.add(main.label("$title  $preview", 13f, R.color.muted).apply {
            background = main.box(R.color.surface, 8, true)
            setPadding(main.dp(10), main.dp(10), main.dp(10), main.dp(10))
            maxLines = 2
            setOnClickListener { main.show(TextScreen(main, title, text) { main.open(0) }) }
        }, top = 6)
    }

    private fun drawApproval(request: ChatSession.Approval) {
        val card = main.column(14).apply { background = main.box(R.color.surface, 12, true) }
        card.add(main.label(request.title, 16f, bold = true))
        card.add(main.label(request.detail.take(4000), 13f).apply { typeface = android.graphics.Typeface.MONOSPACE }, top = 8)
        if (request.detail.length > 4000) {
            card.add(main.button("Tingnan ang buo") { main.show(TextScreen(main, request.title, request.detail) { main.open(0) }) }, top = 8)
        }
        val buttons = main.row()
        buttons.add(main.button("Huwag") { request.answer(false) }, width = 0, weight = 1f)
        buttons.add(main.button("Payagan", true) { request.answer(true) }, width = 0, weight = 1f, start = 8)
        card.add(buttons, top = 12)
        list.add(card, top = 12)
    }
}

/** Read-only text page. */
class TextScreen(main: MainActivity, title: String, text: String, private val onBack: () -> Unit) : Screen(main) {
    override val view: View = main.column(12).apply {
        val top = main.row()
        top.add(main.label(title, 18f, bold = true), width = 0, weight = 1f)
        top.add(main.button("Kopyahin") { main.copy(text) }, width = WRAP)
        add(top)
        add(ScrollView(main).apply {
            addView(main.label(text.take(100_000), 13f).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
        }, top = 8, height = 0, weight = 1f)
    }

    override fun back(): Boolean {
        onBack()
        return true
    }
}
