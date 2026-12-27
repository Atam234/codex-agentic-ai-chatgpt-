package dev.codexmobile

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = App::class)
class ContextTest {
    private val server = MockWebServer()
    private val none = JSONArray()

    @Before fun setUp() { ContextWindow.reset(); App.workspace.deleteRecursively() }
    @After fun tearDown() { server.shutdown() }

    private fun message(role: String, content: String) = JSONObject().put("role", role).put("content", content)
    private fun call(id: String, args: JSONObject) = JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(
        JSONObject().put("id", id).put("type", "function").put("function", JSONObject().put("name", "write_file").put("arguments", args.toString()))))
    private fun result(id: String, content: String) = message("tool", content).put("tool_call_id", id)

    private val filler = "The weather was discussed at some length and nothing about it was decided in the end. "
    private fun longChat(turns: Int) = List(turns) { i ->
        listOf(
            message("user", if (i == 1) "My budget for the Batanes trip is 45000 pesos." else "Question number $i about topic$i. $filler"),
            message("assistant", "Answer number $i. ${filler.repeat(3)}"),
        )
    }.flatten()

    private fun useServer(vararg replies: MockResponse) {
        val dir = System.getenv("CODEXMOBILE_HOST_BIN")
        assumeTrue(dir != null)
        RuntimeEnvironment.getApplication().applicationInfo.nativeLibraryDir = dir
        replies.forEach { server.enqueue(it) }
        Settings.baseUrl = "http://127.0.0.1:${server.port}/v1"
    }

    private fun reply(text: String, prompt: Int = 0) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
        "data: ${JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("finish_reason", "stop").put("delta", JSONObject().put("content", text))))}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":$prompt,\"completion_tokens\":5}}\n\ndata: [DONE]\n\n")

    private class Record : Agent.Listener {
        var memory: Memory? = null
        var compacted = 0
        override fun onThink(text: String) {}
        override fun onText(text: String) {}
        override fun onMessage(message: JSONObject) {}
        override fun onCompact() { compacted++ }
        override fun onMemory(memory: Memory) { this.memory = memory }
        override fun approve(title: String, detail: String) = true
    }

    @Test fun shortChatIsSentUnchanged() {
        val chat = longChat(1)
        val request = ContextWindow.prepare("sys", none, chat, Memory(), Backend.LOCAL, Cancel())
        assertEquals(chat, request.messages.drop(1))
        assertEquals("sys", request.messages[0].getString("content"))
        assertEquals(Memory(), request.memory)
    }

    @Test fun longChatFitsAndRecallsWhatLeftTheWindow() {
        val chat = longChat(20) + message("user", "How much was my Batanes budget?")
        val before = chat.map { it.toString() }
        val request = ContextWindow.prepare("sys", none, chat, Memory(), Backend.LOCAL, Cancel())
        assertTrue(request.memory.covered > 10)
        assertTrue(ContextWindow.tokens(request.messages, Backend.LOCAL) <= ContextWindow.limit(Backend.LOCAL))
        val last = request.messages.last().getString("content")
        assertTrue(last, last.contains("45000 pesos") && last.endsWith("How much was my Batanes budget?"))
        assertTrue(request.messages[0].getString("content").contains(request.memory.text))
        assertEquals("the saved history stays complete", before, chat.map { it.toString() })
        // The next turn starts from the memory and does not fold again at once.
        val next = chat + message("assistant", "45000 pesos.") + message("user", "Thanks")
        assertEquals(request.memory, ContextWindow.prepare("sys", none, next, request.memory, Backend.LOCAL, Cancel()).memory)
    }

    @Test fun everySizeFitsAndKeepsToolPairsTogether() {
        for (context in listOf(1024, 2048, 8192)) for (size in listOf(10, 900, 9000)) {
            Settings.context = context
            val chat = longChat(4).toMutableList()
            chat += message("user", "Write the files. " + "x".repeat(size))
            repeat(8) { chat += call("$it", JSONObject().put("path", "f$it.txt").put("content", "line\n".repeat(size / 5))); chat += result("$it", "y ".repeat(size / 2)) }
            val sent = ContextWindow.prepare("sys", none, chat, Memory(), Backend.LOCAL, Cancel()).messages
            assertTrue("$context/$size", ContextWindow.tokens(sent, Backend.LOCAL) <= ContextWindow.limit(Backend.LOCAL))
            assertEquals("user", sent[1].getString("role"))
            assertTrue(sent.any { it.getString("role") == "user" && it.getString("content").contains("Write the files.") })
            val calls = sent.flatMap { m -> m.optJSONArray("tool_calls")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty() }
            assertEquals(calls.map { it.getString("id") }, sent.filter { it.getString("role") == "tool" }.map { it.getString("tool_call_id") })
            calls.forEach { JSONObject(it.getJSONObject("function").getString("arguments")).getString("path") }
        }
        Settings.context = 2048
    }

    @Test fun clampKeepsEndsAndTheMatch() {
        val text = "START\n" + "a line of log\n".repeat(2000) + "NEEDLE here\n" + "a line of log\n".repeat(2000) + "END"
        for (max in listOf(200, 1000, 4096)) {
            val plain = ContextWindow.clamp(text, max)
            assertTrue(plain.startsWith("START") && plain.endsWith("END") && "left out" in plain && plain.length <= max + 40)
            assertTrue("NEEDLE" in ContextWindow.clamp(text, max, "needle"))
        }
        assertEquals("short", ContextWindow.clamp("short", 100))
    }

    @Test fun pruneKeepsNewestResultsAndErrors() {
        val list = mutableListOf(message("user", "go"))
        fun step(id: Int, path: String, content: String) { list += call("$id", JSONObject().put("path", path)); list += result("$id", content) }
        val big = "data ".repeat(50)
        step(0, "bad", "Error: No such file: $big"); step(1, "a", big); step(2, "a", big); step(3, "b", big); step(4, "c", big); step(5, "d", big)
        val out = ContextWindow.prune(list).filter { it.getString("role") == "tool" }.map { it.getString("content") }
        assertTrue(out[0].startsWith("Error: No such file"))
        assertTrue(out[1], out[1].startsWith("[Same as a later")) // the same file read twice
        assertTrue(out[2], out[2].startsWith("[Old write_file result"))
        assertEquals(List(3) { big }, out.drop(3))
        assertEquals(list.map { it.optString("tool_call_id") }, ContextWindow.prune(list).map { it.optString("tool_call_id") })
        assertTrue("Errors: Error: No such file" in ContextWindow.extract("", list, 400, Backend.LOCAL))
    }

    @Test fun bm25RanksTheRareWord() {
        val scores = ContextWindow.bm25(listOf("the cat sat", "the dog ran", "the bird flew", "the zebra slept"), "the zebra")
        assertEquals(3, scores.indexOf(scores.max()))
        assertEquals(0.0, scores[0], 0.0)
    }

    @Test fun extractKeepsRequestsAndFilesWithinBudget() {
        val chat = longChat(10) + call("1", JSONObject().put("path", "src/app.py").put("content", "x")) + result("1", "ok")
        val text = ContextWindow.extract("User: Always answer in Tagalog.", chat, 200, Backend.LOCAL)
        assertTrue(ContextWindow.tokens(text, Backend.LOCAL) <= 200)
        assertTrue(text, "write_file src/app.py" in text)
        assertEquals("", ContextWindow.extract("", emptyList(), 100, Backend.LOCAL))
    }

    @Test fun apiWritesTheSummaryAndLearnsTokenCounts() {
        useServer(reply("The user plans a trip."), reply("Done", prompt = 5000))
        Settings.apiWindow = 4096 // kept per provider, so after the server is set
        val history = (longChat(40) + message("user", "Continue")).toMutableList()
        val record = Record()
        val before = ContextWindow.tokens("x".repeat(4000), Backend.API)
        Agent.run(history, Backend.API, Mode.CHAT, null, null, Workspace(App.workspace), Cancel(), record)
        assertEquals(1, record.compacted)
        assertEquals("The user plans a trip.", record.memory!!.text)
        val summary = server.takeRequest().body.readUtf8()
        assertTrue("SESSION INTENT" in summary && "Batanes" in summary)
        assertTrue("The user plans a trip." in server.takeRequest().body.readUtf8())
        assertTrue(ContextWindow.tokens("x".repeat(4000), Backend.API) > before)
        Settings.apiWindow = 128_000
    }

    @Test fun overflowIsRetriedWithLessAndFailedSummaryFallsBack() {
        val error = { code: Int, text: String -> MockResponse().setResponseCode(code).setBody("""{"error":{"message":"$text"}}""") }
        useServer(error(400, "bad summary"), error(400, "This model's maximum context length is 1000 tokens"), reply("Shorter"), reply("Done"))
        Settings.apiWindow = 4096 // kept per provider, so after the server is set
        val history = (longChat(40) + message("user", "Continue")).toMutableList()
        val record = Record()
        Agent.run(history, Backend.API, Mode.CHAT, null, null, Workspace(App.workspace), Cancel(), record)
        assertEquals("Done", history.last().getString("content"))
        val sizes = List(server.requestCount) { server.takeRequest().bodySize }
        assertEquals(4, sizes.size) // summary (failed), request (too long), summary, shorter request
        assertTrue("$sizes", sizes.last() < sizes[1] * 2 / 3)
        assertEquals("Shorter", record.memory!!.text)
        Settings.apiWindow = 128_000
    }

    @Test fun manualCompactNeedsAnOlderTurn() {
        assertNull(ContextWindow.compact(longChat(1), Memory(), Backend.LOCAL, Cancel()))
        assertEquals(4, ContextWindow.compact(longChat(3), Memory(), Backend.LOCAL, Cancel())!!.covered)
    }

    @Test fun savedChatsKeepTheirMemoryAndAreSearchable() {
        val chat = Conversation.create().apply { title = "Trip"; messages += longChat(3); memory = Memory("notes", 4); save() }
        val loaded = Conversation.load(chat.file)
        assertEquals(chat.memory, loaded.memory)
        assertEquals(6, loaded.messages.size)
        val hits = Conversation.search("BATANES")
        assertEquals(1, hits.size)
        assertTrue(hits[0].second, hits[0].second.contains("Batanes trip"))
        // Chats saved by version 1.1 have no memory.
        chat.file.writeText(JSONObject().put("title", "old").put("messages", JSONArray(longChat(1))).toString())
        assertEquals(Memory(), Conversation.load(chat.file).memory)
    }

    @Test fun handoffCarriesContextButNoSecrets() {
        val key = "sk-proj-" + "a1B2".repeat(8)
        val chat = Conversation.create().apply {
            title = "Trip"
            messages += longChat(3) + message("user", "Use $key and password: hunter22 please") + message("assistant", "I will not store it.")
        }
        File(App.workspace, "plan.md").writeText("x")
        val pill = ContextWindow.pill(chat, Workspace(App.workspace), Backend.LOCAL, Cancel())
        assertTrue(pill, pill.startsWith("# Trip: Handoff Pill") && "pill: 2" in pill && "plan.md" in pill && "45000 pesos" in pill)
        assertFalse(pill, key in pill || "hunter22" in pill)
        val next = ChatSession.fromPill(pill)
        assertEquals("Trip", next.title)
        next.messages += message("user", "What next?")
        val sent = ContextWindow.prepare("sys", none, next.messages, next.memory, Backend.LOCAL, Cancel()).messages
        assertTrue(sent[0].getString("content").contains("Batanes"))
        assertTrue(ContextWindow.tokens(sent, Backend.LOCAL) <= ContextWindow.limit(Backend.LOCAL))
        assertTrue(ContextWindow.isPill("X_HANDOFF_PILL.md") && ContextWindow.isPill("my-handoff.md") && !ContextWindow.isPill("a.md"))
    }

    /** Real model, real server: a chat far longer than the context still gets the old fact right. */
    @Test fun localModelRemembersBeyondTheWindow() {
        val model = System.getenv("CODEXMOBILE_TEST_MODEL")
        assumeTrue(model != null)
        useServer()
        Engine.start(File(model!!))
        try {
            val deadline = System.currentTimeMillis() + 60_000
            while (Engine.state == Engine.State.STARTING && System.currentTimeMillis() < deadline) Thread.sleep(200)
            for (ai in listOf(false, true)) {
                Settings.aiMemory = ai
                val history = (longChat(16) + message("user", "What is my budget for the Batanes trip? Answer with the number only.")).toMutableList()
                val record = Record()
                Agent.run(history, Backend.LOCAL, Mode.CHAT, null, null, Workspace(App.workspace), Cancel(), record)
                println("LOCAL ai=$ai covered=${record.memory!!.covered} memory=${record.memory!!.text}\nLOCAL answer=${history.last()}")
                assertTrue(history.last().toString(), history.last().getString("content").replace(",", "").contains("45000"))
            }
        } finally {
            Settings.aiMemory = false
            Engine.stop()
        }
    }
}
