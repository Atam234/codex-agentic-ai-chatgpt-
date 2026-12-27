package dev.codexmobile

import android.view.View

fun searchHistory(main: MainActivity) = main.ask("Search history", "word or phrase", "") { query ->
    if (query.isBlank()) return@ask
    main.background({ Conversation.search(query.trim()).take(100) }) { hits ->
        if (hits.isEmpty()) return@background main.toast("Nothing found")
        main.choose("Found in ${hits.size}", hits.map { (chat, text) -> if (text.isEmpty()) chat.title else "${chat.title}\n$text" }) {
            if (ChatSession.running) return@choose main.toast("Stop the running reply first.")
            ChatSession.open(hits[it].first)
            main.open(0)
        }
    }
}

fun handOff(main: MainActivity) {
    if (ChatSession.conversation.messages.isEmpty()) return main.toast("This chat is empty.")
    main.open(0)
    ChatSession.handOff { main.toast("Continued in a new chat. Saved $it in Files.") }
}

fun loadPill(main: MainActivity) {
    val workspace = Workspace(App.workspace)
    val files = workspace.textFiles().filter { ContextWindow.isPill(it.name) }.sortedByDescending { it.lastModified() }
    if (files.isEmpty()) return main.toast("No handoff file found. Import one in the Files tab; its name ends in _PILL.md.")
    main.choose("Handoff files", files.map(workspace::relative)) {
        ChatSession.open(ChatSession.fromPill(files[it].readText()))
        main.open(0)
    }
}

/** Shows how the context is used, and what the AI remembers of older messages. */
class ContextScreen(main: MainActivity) : Screen(main) {
    private val chat = ChatSession.conversation
    override val view: View = main.page("Chat / history", "Context window.") {
        val usage = usage()
        val memory = chat.memory
        add(main.panel("Token budget", "${usage.used * 100 / usage.limit}% used") {
            fun part(name: String, tokens: Int) = add(main.meter(name, "%,d".format(tokens), tokens.toFloat() / usage.limit), top = 12)
            part("Instructions and tools", usage.instructions)
            part("Summary", usage.memory)
            part("Recent messages", usage.recent)
            add(main.label(
                "Limit %,d tokens. %,d more are kept free for the answer. Figures are estimates.".format(usage.limit, usage.total - usage.limit), 12f, tone.muted,
            ), top = 12)
        }, top = 14)
        add(main.panel("History", "${chat.messages.size} messages") {
            val stats = main.row()
            stats.add(main.stat("In window", "${chat.messages.size - memory.covered}", "sent to the AI"), width = 0, weight = 1f)
            stats.add(main.stat("Summarized", "${memory.covered}", "kept on phone"), width = 0, weight = 1f, start = 6)
            add(stats, top = 12)
            add(main.label("When the window is full, the oldest messages become a summary. Quotes that match your question are added back.", 12f, tone.muted), top = 12)
            val row = main.row()
            row.add(main.button("Compact now", true) {
                if (chat.messages.size < 2) main.toast("Nothing to compact yet.") else { main.open(0); ChatSession.compact() }
            }, width = 0, weight = 1f)
            row.add(main.button("Hand off") { handOff(main) }, width = 0, weight = 1f, start = 8)
            add(row, top = 12)
            add(main.button("Search history") { searchHistory(main) }, top = 8)
        }, top = 12)
        add(main.panel("Summary", if (memory.text.isEmpty()) "empty" else "in use") {
            add(main.label(memory.text.ifEmpty { "Nothing is summarized yet." }.take(20_000), 12f).apply { setTextIsSelectable(true) }, top = 10)
            if (memory.text.isNotEmpty()) add(main.button("Clear summary") {
                main.confirm("Clear summary?", "The AI forgets the summary. Your messages stay on the phone and count in full again.", "Clear") {
                    chat.memory = Memory()
                    chat.save()
                    main.show(ContextScreen(main))
                }
            }, top = 12)
        }, top = 12)
    }

    override fun back(): Boolean {
        main.open(0)
        return true
    }

    companion object {
        fun usage(): ContextWindow.Usage {
            val backend = Settings.backend
            return ContextWindow.usage(
                ChatSession.conversation, Agent.systemPrompt(backend, ChatSession.mode, null, ChatSession.skill),
                Agent.tools(backend, ChatSession.mode, null, ChatSession.skill), backend,
            )
        }
    }
}
