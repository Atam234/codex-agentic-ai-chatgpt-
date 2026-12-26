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
            Agent.run(work(chat), Settings.backend, mode, task, skill, Workspace(App.workspace), token, listener(chat, token))
        }
    }

    /** Replaces the conversation with a summary, using Codex's compaction prompt. */
    fun compact() {
        val chat = conversation
        if (running || chat.messages.size < 2) return
        launch { token ->
            val backend = Settings.backend
            val budget = if (backend == Backend.LOCAL) Settings.context * 2 - 1500 else 400_000
            val list = org.json.JSONArray()
            Agent.trim(chat.messages.toList(), budget).forEach { list.put(it) }
            list.put(JSONObject().put("role", "user").put("content", App.asset("prompts/compact.md")))
            val reply = Ai.chat(backend, list, null, token, {}, { App.ui.post { stream.append(it); view?.streamChanged() } })
            if (reply.text.isBlank()) throw AiException("The model returned no summary.")
            onUi {
                chat.messages.clear()
                chat.messages += JSONObject().put("role", "user").put("content", "Summary of the earlier conversation:\n\n${reply.text}")
                chat.messages += JSONObject().put("role", "assistant").put("content", "Understood. We can continue from here.")
                stream.clear()
                view?.messagesChanged()
            }
        }
    }

    private fun work(chat: Conversation) = chat.messages.toMutableList()

    private fun launch(job: (Cancel) -> Unit) {
        val token = Cancel()
        val chat = conversation
        cancel = token
        error = ""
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
                chat.save()
                view?.messagesChanged()
                view?.runningChanged()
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
