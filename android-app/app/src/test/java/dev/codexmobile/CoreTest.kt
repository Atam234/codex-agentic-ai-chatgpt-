package dev.codexmobile

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * CODEXMOBILE_HOST_BIN may name a folder with host builds of the native programs;
 * the tests that execute them are skipped without it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = App::class)
class CoreTest {
    private lateinit var workspace: Workspace
    private val server = MockWebServer()

    @Before fun setUp() {
        App.workspace.deleteRecursively()
        workspace = Workspace(App.workspace)
    }

    @After fun tearDown() { server.shutdown() }

    private fun useHostPrograms() {
        val dir = System.getenv("CODEXMOBILE_HOST_BIN")
        assumeTrue(dir != null)
        RuntimeEnvironment.getApplication().applicationInfo.nativeLibraryDir = dir
    }

    private fun write(path: String, text: String) = workspace.resolve(path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun message(role: String, content: String) = JSONObject().put("role", role).put("content", content)

    @Test fun workspaceStaysInside() {
        for (path in listOf("../x", "a/../../x", "../workspace-evil/x")) assertThrows(IOException::class.java) { workspace.resolve(path) }
        assertEquals(workspace.root, workspace.resolve(""))
        assertEquals(File(workspace.root, "etc/passwd"), workspace.resolve("/etc/passwd"))
        val zip = File(App.app.cacheDir, "evil.zip")
        ZipOutputStream(zip.outputStream()).use { it.putNextEntry(ZipEntry("../../evil")); it.write(1); it.closeEntry() }
        assertThrows(IOException::class.java) { workspace.unzip(zip.inputStream()) }
    }

    @Test fun zipRoundTrip() {
        write("a/b.txt", "hello")
        val zip = File(App.app.cacheDir, "w.zip")
        workspace.zip(zip.outputStream())
        workspace.resolve("a").deleteRecursively()
        workspace.unzip(zip.inputStream())
        assertEquals("hello", workspace.resolve("a/b.txt").readText())
    }

    @Test fun readsInPagesWithoutGaps() {
        write("big.txt", (1..100).joinToString("\n") { "line number $it" })
        val seen = StringBuilder()
        var next = 1
        while (true) {
            val page = workspace.read("big.txt", next, 300)
            seen.append(page.substringBefore("…"))
            next = Regex("first_line=(\\d+)").find(page)?.groupValues?.get(1)?.toInt() ?: break
        }
        assertEquals((1..100).joinToString("") { "$it| line number $it\n" }, seen.toString())
        assertTrue(workspace.read("big.txt", 200).contains("the file has 100 lines"))
        write("long.txt", "x".repeat(1000) + "\nend")
        assertTrue(workspace.read("long.txt", 1, 300).contains("first_line=2"))
        assertTrue(workspace.bundle("", 2000).length < 2100)
    }

    @Test fun searchFindsLines() {
        write("a.kt", "one\nfun Main()\n")
        write("node_modules/x.js", "main")
        assertEquals("a.kt:2: fun Main()", workspace.search("main"))
    }

    @Test fun commandLineSplitting() {
        assertEquals(listOf("chat", "--message", "{role: user, content: Hi there}", "a b", ""), CliScreen.split("chat --message '{role: user, content: Hi there}'  \"a b\" ''"))
        assertThrows(IOException::class.java) { CliScreen.split("a 'b") }
    }

    @Test fun promptsAndSkillsAreBundled() {
        assertTrue(Skills.all.size > 50)
        assertTrue(Skills.all.none { "figma" in it.id })
        Skills.all.forEach { assertTrue(it.id, it.body().isNotBlank()) }
        for (task in Task.values()) for (backend in Backend.values()) {
            val prompt = Agent.systemPrompt(backend, Mode.CHAT, task, null)
            assertFalse(prompt.contains("{{"))
            if (backend == Backend.LOCAL) assertTrue(prompt.length < 500)
        }
        // A review can never change files.
        val names = Agent.tools(Backend.API, Mode.AGENT, Task.REVIEW, null).toString()
        assertFalse(names.contains("apply_patch") || names.contains("run_command") || names.contains("write_file"))
    }

    @Test fun modelImportChecksTheFile() {
        assertThrows(IOException::class.java) { Models.import("x.gguf", "nope".byteInputStream()) }
        assertEquals("my_model.gguf", Models.import("../my model.GGUF", "GGUF1234".byteInputStream()).name)
        assertEquals(listOf("my_model.gguf"), Models.installed().map { it.name })
    }

    /** The whole loop with the real openai-go bridge and Codex apply_patch, against a scripted server. */
    @Test fun agentEditsFilesOnlyAfterApproval() {
        useHostPrograms()
        val patch = "*** Begin Patch\n*** Update File: a.txt\n@@\n-old\n+new\n*** End Patch"
        val tool = { id: String, name: String, args: JSONObject ->
            JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("finish_reason", "tool_calls").put("delta",
                JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", id).put("function",
                    JSONObject().put("name", name).put("arguments", args.toString())))))))
        }
        val text = JSONObject("""{"choices":[{"index":0,"delta":{"content":"Done"},"finish_reason":"stop"}]}""")
        val script = listOf(
            tool("1", "find_file", JSONObject().put("query", "atxt")),
            tool("2", "apply_patch", JSONObject().put("patch", patch)),
            tool("3", "apply_patch", JSONObject().put("patch", patch)), text,
        )
        script.forEach { server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: $it\n\ndata: [DONE]\n\n")) }
        Settings.baseUrl = "http://127.0.0.1:${server.port}/v1"
        write("a.txt", "old\n")
        val approvals = mutableListOf<String>()
        val history = mutableListOf(message("user", "change a.txt"))
        Agent.run(history, Backend.API, Mode.AGENT, null, null, workspace, Cancel(), object : Agent.Listener {
            override fun onThink(text: String) {}
            override fun onText(text: String) {}
            override fun onMessage(message: JSONObject) {}
            override fun approve(title: String, detail: String): Boolean {
                assertEquals("old\n", workspace.resolve("a.txt").readText())
                approvals += detail
                return approvals.size == 2 // first decline, then allow
            }
        })
        assertEquals(listOf(patch, patch), approvals)
        assertEquals("new\n", workspace.resolve("a.txt").readText())
        assertEquals("Done", history.last().getString("content"))
        assertEquals("a.txt", history[2].getString("content").trim())
        assertTrue(history[4].getString("content").contains("declined"))
        assertEquals(listOf("system", "user", "assistant", "tool", "assistant", "tool", "assistant", "tool"),
            JSONObject(List(4) { server.takeRequest() }.last().body.readUtf8()).getJSONArray("messages").let { m -> List(m.length()) { m.getJSONObject(it).getString("role") } })
    }

    @Test fun eachProviderKeepsItsOwnModelAndIsOnlySentItsOwnFields() {
        val prefs = App.app.getSharedPreferences("settings", 0)
        prefs.edit().clear().putString("model", "gpt-old").putString("base_url", "http://192.168.1.5:11434/v1").commit()
        Settings.init(App.app)
        assertEquals(Provider.CUSTOM, Settings.provider)
        assertEquals("gpt-old", Settings.model)
        Settings.provider = Provider.GROQ
        assertEquals("https://api.groq.com/openai/v1", Settings.baseUrl)
        assertEquals("", Settings.model)
        assertTrue(Ai.problem(Backend.API)!!.contains("Groq"))
        Settings.model = "fast"
        Settings.provider = Provider.CUSTOM
        assertEquals("http://192.168.1.5:11434/v1" to "gpt-old", Settings.baseUrl to Settings.model)
        assertEquals("fast", Settings.modelOf(Provider.GROQ))

        prefs.edit().clear().putString("api_key", "x").commit()
        Settings.init(App.app)
        assertEquals(Provider.OPENAI, Settings.provider)
        assertTrue(Settings.hasKey(Provider.OPENAI) && !Settings.hasKey(Provider.OPENROUTER))
        prefs.edit().clear().commit()
        Settings.init(App.app)
        assertEquals(Provider.OPENROUTER to "openrouter/free", Settings.provider to Settings.model)
        assertEquals(listOf("openrouter/free", "z:free", "a/paid"), Provider.sort(listOf("a/paid", "z:free", "openrouter/free")))

        val history = JSONArray("""[{"role":"assistant","tool_calls":[{"id":"1","extra_content":{"google":{}}},{"id":"2"}]},{"role":"assistant","tool_calls":[{"id":"3"}]}]""")
        assertFalse("extra_content" in Ai.signed(history, Backend.API).toString())
        Settings.provider = Provider.GEMINI
        val sent = Ai.signed(history, Backend.API)
        assertTrue("skip_thought" in sent.getJSONObject(1).toString() && "skip_thought" !in sent.getJSONObject(0).toString())
        assertTrue(Ai.mediaProblem()!!.contains("OpenAI"))
    }

    @Test fun cancelStopsARequest() {
        useHostPrograms()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        Settings.baseUrl = "http://127.0.0.1:${server.port}/v1"
        val cancel = Cancel()
        App.pool.execute { Thread.sleep(500); cancel.cancel() }
        val begin = System.currentTimeMillis()
        val error = assertThrows(AiException::class.java) { Ai.chat(Backend.API, JSONArray().put(message("user", "x")), null, cancel) }
        assertEquals("Stopped.", error.message)
        assertTrue(System.currentTimeMillis() - begin < 5000)
    }

    /** Runs a real GGUF model (CODEXMOBILE_TEST_MODEL) with the same server and flags as on the phone. */
    @Test fun localModelAnswersAndUsesTools() {
        useHostPrograms()
        val source = System.getenv("CODEXMOBILE_TEST_MODEL")
        assumeTrue(source != null)
        Engine.start(File(source!!))
        try {
            val deadline = System.currentTimeMillis() + 60_000
            while (Engine.state == Engine.State.STARTING && System.currentTimeMillis() < deadline) Thread.sleep(200)
            assertEquals(Engine.error, Engine.State.READY, Engine.state)

            val quiet = object : Agent.Listener {
                override fun onThink(text: String) {}
                override fun onText(text: String) {}
                override fun onMessage(message: JSONObject) { println("LOCAL $message") }
                override fun approve(title: String, detail: String) = true
            }
            val chat = mutableListOf(message("user", "What is the capital of the Philippines? One word."))
            Agent.run(chat, Backend.LOCAL, Mode.CHAT, null, null, workspace, Cancel(), quiet)
            assertTrue(chat.last().getString("content").contains("Manila"))

            write("notes.txt", "The secret word is mangga.\n")
            // Sampling is random and this model is tiny, so one odd tool call is not a failure of the app.
            val tries = generateSequence {
                mutableListOf(message("user", "Read the file notes.txt and tell me the secret word."))
                    .also { Agent.run(it, Backend.LOCAL, Mode.AGENT, null, null, workspace, Cancel(), quiet) }
            }.take(3)
            assertTrue(tries.any { agent -> agent.any { it.getString("role") == "tool" && it.getString("content").contains("mangga") } })

            // Without the random key the server refuses other apps.
            val other = java.net.URL("${Engine.baseUrl}/chat/completions").openConnection() as java.net.HttpURLConnection
            other.requestMethod = "POST"
            other.doOutput = true
            other.outputStream.use { it.write("{}".toByteArray()) }
            assertEquals(401, other.responseCode)

            // The unmodified OpenAI CLI talks to the local model too.
            val cli = Native.run(Native.builder(listOf(Native.OPENAI_CLI, "models", "list"), App.workspace, Ai.cliEnv(Backend.LOCAL)))
            assertEquals(cli.output, 0, cli.code)
        } finally {
            Engine.stop()
        }
        assertEquals(Engine.State.STOPPED, Engine.state)
    }
}
