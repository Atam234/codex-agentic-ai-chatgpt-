package dev.codexmobile

import org.json.JSONObject
import java.util.concurrent.CountDownLatch

/** The open conversation. It outlives the activity, so work goes on in the background. */
object ChatSession {
    class Approval(val title: String, val detail: String) {
        val latch = CountDownLatch(1)
        @Volatile var allowed = false
        fun answer(allow: Boolean) {
            allowed = allow
            latch.countDown()
        }
    }

    interface View {
        fun messagesChanged()
        fun streamChanged()
        fun runningChanged()
    }

    var view: View? = null
    var conversation = Conversation.create()
        private set
    var mode = Mode.CHAT
    var skill: Skill? = null
    var cancel: Cancel? = null
        private set
    var approval: Approval? = null
        private set
    var error = ""
    /** Text of the answer being written; only touched on the UI thread. */
    val stream = StringBuilder()
    var thinking = false
        private set

    /** What is happening before the answer starts, when it is not plain waiting. */
    var status = ""
        private set

    val running get() = cancel != null

    fun open(next: Conversation) {
        if (running) return
        conversation = next
        error = ""
        view?.messagesChanged()
    }

    /** Called on the UI thread. */
    fun send(text: String, task: Task? = null) {
        if (running || text.isBlank()) return
        val chat = conversation
        if (chat.title.isEmpty()) chat.title = text.lineSequence().first().take(60)
        chat.messages += JSONObject().put("role", "user").put("content", text)
        chat.save()
        launch { token ->
            Agent.run(work(chat), Settings.backend, mode, task, skill, Workspace(App.workspace), token, listener(chat, token), chat.memory)
        }
    }

    /** Folds older messages into the memory now. The messages stay on the phone. */
    fun compact() {
        val chat = conversation
        if (running) return
        launch { token ->
            compacting()
            val next = ContextWindow.compact(chat.messages.toList(), chat.memory, Settings.backend, token)
                ?: throw AiException("Nothing to compact yet.")
            Ops.log("HISTORY COMPACTED", "${next.covered} of ${chat.messages.size} messages are now a summary.")
            onUi { chat.memory = next }
        }
    }

    /** Writes a handoff file and continues from it in a new chat. */
    fun handOff(onDone: (String) -> Unit) {
        val chat = conversation
        if (running) return
        var next: Conversation? = null
        var name = ""
        launch({
            next?.let { open(it); onDone(name) }
        }) { token ->
            compacting()
            val workspace = Workspace(App.workspace)
            val text = ContextWindow.pill(chat, workspace, Settings.backend, token)
            val slug = chat.title.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(30).ifEmpty { "CHAT" }.uppercase()
            val file = generateSequence(1) { it + 1 }.map { workspace.resolve(slug + (if (it == 1) "" else "_$it") + "_HANDOFF_PILL.md") }.first { !it.exists() }
            file.writeText(text)
            Ops.log("HANDOFF WRITTEN", file.name)
            name = file.name
            next = fromPill(text)
        }
    }

    fun fromPill(text: String) = Conversation.create().apply {
        title = text.lineSequence().firstOrNull { it.startsWith("# ") }?.drop(2)?.substringBefore(": Handoff Pill")?.take(60) ?: "Handoff"
        // Read as notes by the model; a file cannot approve actions, the user still does.
        memory = Memory(ContextWindow.redact(text.take(200_000)))
        save()
    }

    private fun work(chat: Conversation) = chat.messages.toMutableList()

    private fun compacting() = App.ui.post { status = "Compacting older messages…"; view?.streamChanged() }

    private fun launch(onDone: () -> Unit = {}, job: (Cancel) -> Unit) {
        val token = Cancel()
        val chat = conversation
        cancel = token
        error = ""
        status = ""
        stream.clear()
        view?.messagesChanged()
        view?.runningChanged()
        App.pool.execute {
            val problem = try {
                job(token)
                ""
            } catch (e: Exception) {
                if (token.cancelled) "Stopped." else e.message ?: e.javaClass.simpleName
            }
            App.ui.post {
                // Keep what was already written when the answer was cut short.
                if (problem.isNotEmpty() && stream.isNotBlank()) {
                    chat.messages += JSONObject().put("role", "assistant").put("content", stream.toString())
                }
                stream.clear()
                error = problem
                cancel = null
                thinking = false
                status = ""
                chat.save()
                view?.messagesChanged()
                view?.runningChanged()
                if (problem.isEmpty()) onDone()
            }
        }
    }

    fun stop() {
        cancel?.cancel()
        approval?.answer(false)
    }

    private fun onUi(block: () -> Unit) {
        val latch = CountDownLatch(1)
        App.ui.post {
            block()
            latch.countDown()
        }
        latch.await()
    }

    private fun listener(chat: Conversation, token: Cancel) = object : Agent.Listener {
        override fun onThink(text: String) {
            App.ui.post { if (!thinking) { thinking = true; view?.streamChanged() } }
        }

        override fun onText(text: String) {
            App.ui.post { thinking = false; stream.append(text); view?.streamChanged() }
        }

        override fun onCompact() { compacting() }

        override fun onMemory(memory: Memory) = onUi {
            chat.memory = memory
            status = ""
            chat.save()
            view?.messagesChanged()
        }

        override fun onMessage(message: JSONObject) = onUi {
            chat.messages += message
            stream.clear()
            chat.save()
            view?.messagesChanged()
        }

        override fun approve(title: String, detail: String): Boolean {
            if (token.cancelled) return false
            val request = Approval(title, detail)
            onUi { approval = request; view?.messagesChanged() }
            if (token.cancelled) request.answer(false)
            request.latch.await()
            onUi { approval = null; view?.messagesChanged() }
            return request.allowed && !token.cancelled
        }
    }
}
