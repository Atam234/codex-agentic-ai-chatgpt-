package dev.codexmobile

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.ln

/** What stands in for the first [covered] messages of a chat. The messages themselves are never deleted. */
data class Memory(val text: String = "", val covered: Int = 0)

/**
 * Decides which part of a long chat the model sees. Kotlin ports of algorithms from:
 * - langchain-ai/langchain (MIT): approximate token count with usage scaling, cutoff search, summary buffer
 * - microsoft/LLMLingua (MIT): sentence budget with priority bonus, BM25 ranking
 * - NirDiamant/Agent_Memory_Techniques (Apache-2.0): salience score, recall of evicted messages
 * - wilbeibi/catchup (MIT): head and tail clamp that keeps the searched word, excerpt window
 * - iota-uz/context (MIT): pruning of repeated and old tool results, errors are kept
 * - Swarno1996/Handoff-pill (MIT): the handoff file
 */
object ContextWindow {
    // region token budget (LangChain: count_tokens_approximately)

    /** Real tokens per estimated token, learned from what the server reports. Starts at about 3 characters per token. */
    private val scale = java.util.concurrent.ConcurrentHashMap<Backend, Double>()
    private fun scale(backend: Backend) = scale[backend] ?: 1.33

    private fun size(message: JSONObject): Int {
        var chars = message.optString("content").length + message.getString("role").length
        message.optJSONArray("tool_calls")?.let { chars += it.toString().length }
        return ceil(chars / 4.0).toInt() + 3
    }

    fun tokens(text: String, backend: Backend) = ceil(text.length / 4.0 * scale(backend)).toInt()
    fun tokens(messages: List<JSONObject>, backend: Backend) = ceil(messages.sumOf(::size) * scale(backend)).toInt()
    private fun chars(tokens: Int, backend: Backend) = (tokens * 4 / scale(backend)).toInt()

    fun learn(backend: Backend, messages: List<JSONObject>, tools: JSONArray, reported: Long) {
        val estimate = messages.sumOf(::size) + tools.toString().length / 4
        // In a short prompt the chat template dominates, which says nothing about the text.
        if (reported > 0 && estimate >= 300) scale[backend] = (reported.toDouble() / estimate).coerceIn(0.7, 3.0)
    }

    /** Lower limits found when a server refused a request as too long. */
    private val ceiling = java.util.concurrent.ConcurrentHashMap<Backend, Int>()
    fun tooLong(backend: Backend, messages: List<JSONObject>, tools: JSONArray) {
        ceiling[backend] = (tokens(messages, backend) + tokens(tools.toString(), backend)) / 2
    }

    /** Forgets what was learned about a server; called when the model or the server changes. */
    fun reset() { scale.clear(); ceiling.clear() }

    /** Tokens a request may hold; the rest of the context is kept for the answer. */
    fun limit(backend: Backend) = minOf(
        if (backend == Backend.LOCAL) Settings.context * 2 / 3 - 32 else Settings.apiWindow * 4 / 5, ceiling[backend] ?: Int.MAX_VALUE,
    )

    // endregion
    // region clamp (catchup: clampText, IndexFold, window)

    /** Keeps the start and the end of a long text, plus the passage around [query]. */
    fun clamp(text: String, max: Int, query: String = ""): String {
        if (text.length <= max) return text
        val room = (max - 40).coerceAtLeast(40)
        val at = if (query.isEmpty()) -1 else text.indexOf(query, ignoreCase = true)
        var head = room * 2 / 3
        var tail = text.length - (room - head)
        var middle = ""
        if (at >= 0 && at + query.length > head && at < tail) {
            head = room / 3
            tail = text.length - room / 4
            val from = maxOf(head, at - room / 10)
            val to = minOf(tail, maxOf(from + room - head - room / 4, at + query.length))
            if (from < to) middle = text.substring(from, to)
        }
        text.lastIndexOf('\n', head).let { if (it > head / 2) head = it }
        text.indexOf('\n', tail).let { if (it in 0 until text.length - (text.length - tail) / 2) tail = it + 1 }
        val cut = "\n[… ${tail - head - middle.length} characters left out …]\n"
        return text.substring(0, head) + cut + (if (middle.isEmpty()) "" else middle + "\n[…]\n") + text.substring(tail)
    }

    /** A passage around the first of [words] found in [text], cut to one line. */
    fun excerpt(text: String, words: List<String>, budget: Int = 240): String? {
        val at = words.firstNotNullOfOrNull { w -> text.indexOf(w, ignoreCase = true).takeIf { it >= 0 } } ?: return null
        val from = maxOf(0, at - 60)
        val to = minOf(text.length, from + budget)
        return (if (from > 0) "…" else "") + text.substring(from, to).replace(Regex("\\s+"), " ").trim() + if (to < text.length) "…" else ""
    }

    private fun clamp(message: JSONObject, max: Int): JSONObject {
        if (message.toString().length <= max) return message
        val copy = JSONObject(message.toString())
        if (copy.has("content")) copy.put("content", clamp(copy.optString("content"), max))
        copy.optJSONArray("tool_calls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val function = calls.getJSONObject(i).getJSONObject("function")
                // The arguments have to stay valid JSON, so only the strings inside are cut.
                val args = runCatching { JSONObject(function.getString("arguments")) }.getOrNull() ?: continue
                args.keys().asSequence().toList().forEach { key -> (args.opt(key) as? String)?.let { args.put(key, clamp(it, max)) } }
                function.put("arguments", args.toString())
            }
        }
        return copy
    }

    // endregion
    // region tool results (iota-uz/context: deduplicateBlocks, pruneToolOutputs)

    private const val KEEP_PER_TOOL = 3

    private fun failed(result: String) = result.startsWith("Error") || Regex("^exit code (?!0\\b)").containsMatchIn(result)

    /**
     * Replaces repeated results and all but the last few of each tool with a short note. A result cannot
     * simply be removed, because servers reject a call without one. The newest copy stays, not the first
     * as in the original: the first is the next to leave the window.
     */
    fun prune(messages: List<JSONObject>): List<JSONObject> {
        val calls = HashMap<String, JSONObject>()
        for (m in messages) m.optJSONArray("tool_calls")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { calls[it.getString("id")] = it.getJSONObject("function") } }
        val seen = HashSet<String>()
        val kept = HashMap<String, Int>()
        return messages.asReversed().map { m ->
            val content = m.optString("content")
            val call = if (role(m) == "tool") calls[m.optString("tool_call_id")] else null
            if (call == null || failed(content)) return@map m
            val name = call.getString("name")
            val note = when {
                !seen.add("$name ${call.getString("arguments")} $content") -> "[Same as a later $name result]"
                kept.merge(name, 1, Int::plus)!! > KEEP_PER_TOOL -> "[Old $name result left out. Call the tool again if you need it.]"
                else -> return@map m
            }
            if (content.length <= note.length) m else JSONObject(m.toString()).put("content", note)
        }.asReversed()
    }

    // endregion
    // region sliding window (LangChain: _find_token_based_cutoff, _find_safe_cutoff_point)

    private fun role(message: JSONObject) = message.getString("role")

    /** First message of the longest tail that fits [keep] tokens, moved so that a tool result never loses its call. */
    fun cutoff(messages: List<JSONObject>, keep: Int, backend: Backend): Int {
        if (tokens(messages, backend) <= keep) return 0
        var left = 0
        var right = messages.size
        while (left < right) {
            val mid = (left + right) / 2
            if (tokens(messages.subList(mid, messages.size), backend) <= keep) right = mid else left = mid + 1
        }
        var cut = minOf(left, messages.size - 1)
        // Some chat templates insist on starting with the user.
        (cut until messages.size).firstOrNull { role(messages[it]) == "user" }?.let { return it }
        while (cut > 0 && role(messages[cut]) == "tool") cut--
        return cut
    }

    /** Messages from [covered] on. The question being answered is always among them. */
    private fun recent(messages: List<JSONObject>, covered: Int): List<JSONObject> {
        val question = messages.indexOfLast { role(it) == "user" }
        val list = messages.drop(covered)
        return if (question in 0 until covered) listOf(messages[question]) + list else list
    }

    /** Shortens long tool results and pasted texts from before the current question. */
    private fun clampOld(messages: List<JSONObject>, room: Int, backend: Backend): List<JSONObject> {
        val question = messages.indexOfLast { role(it) == "user" }
        val space = chars(room, backend)
        return messages.mapIndexed { i, m ->
            if (i >= question) m else clamp(m, if (role(m) == "assistant") minOf(32_768, space / 2) else minOf(4096, space / 4))
        }
    }

    private fun fit(messages: List<JSONObject>, room: Int, backend: Backend): List<JSONObject> {
        var list = messages
        var part = 2
        while (tokens(list, backend) > room && part <= 32) {
            list = messages.map { clamp(it, (chars(room, backend) / part).coerceAtLeast(120)) }
            part *= 2
        }
        return list
    }

    // endregion
    // region ranking (LLMLingua: get_rank_results/bm25, control_sentence_budget; Agent_Memory: SalienceScorer)

    private val WORD = Regex("[\\p{L}\\p{N}_]{2,}")
    private fun words(text: String) = WORD.findAll(text.lowercase()).map { it.value }.toList()

    /** Okapi BM25 of every text for [query]; a word found in most texts counts for nothing. */
    fun bm25(texts: List<String>, query: String): List<Double> {
        val docs = texts.map { words(it).groupingBy { w -> w }.eachCount() }
        val average = docs.sumOf { it.values.sum() }.toDouble() / maxOf(docs.size, 1)
        val weights = words(query).distinct().associateWith { idf(docs, it) }
        return docs.map { doc ->
            val length = doc.values.sum()
            weights.entries.sumOf { (word, idf) ->
                val f = doc[word] ?: 0
                idf * f * 2.5 / (f + 1.5 * (0.25 + 0.75 * length / maxOf(average, 1.0)))
            }
        }
    }

    private fun idf(docs: List<Map<String, Int>>, word: String): Double {
        val n = docs.count { word in it }
        return if (n == 0) 0.0 else maxOf(0.0, ln((docs.size - n + 0.5) / (n + 0.5)))
    }

    private fun importance(role: String) = when (role) { "User" -> 0.5; "Assistant" -> 0.4; else -> 0.6 }

    private fun speaker(message: JSONObject) = if (role(message) == "user") "User" else "Assistant"

    /** Messages that left the window but matter for [question], as short quotes. */
    fun recall(messages: List<JSONObject>, covered: Int, question: String, room: Int, backend: Backend): String {
        if (covered == 0 || room < 40) return ""
        val texts = messages.map { it.optString("content") }
        val relevance = bm25(texts, question)
        val best = relevance.take(covered).maxOrNull() ?: 0.0
        if (best <= 0) return ""
        val docs = texts.map { words(it).toSet().associateWith { 1 } }
        val terms = words(question).distinct().sortedByDescending { idf(docs, it) }.filter { idf(docs, it) > 0 }
        val last = messages.indexOfLast { role(it) == "user" }
        val picked = (0 until covered)
            .filter { it != last && relevance[it] > 0.3 * best && role(messages[it]) != "tool" }
            .sortedByDescending { 0.5 * relevance[it] / best + 0.3 * it / covered + 0.2 * importance(speaker(messages[it])) }
            .take(3).sorted()
        val out = StringBuilder()
        for (i in picked) {
            val line = "- ${speaker(messages[i])}: ${excerpt(texts[i], terms) ?: continue}\n"
            if (tokens(out.toString() + line, backend) > room) break
            out.append(line)
        }
        return out.toString()
    }

    /**
     * Shortens a chat without a model. LLMLingua ranks sentences by how surprising a small model finds them;
     * here word frequency in the chat itself is the model, because that costs this phone nothing.
     */
    fun extract(memory: String, messages: List<JSONObject>, room: Int, backend: Backend): String {
        class Line(val who: String, val text: String, val first: Boolean, val order: Int)
        val lines = mutableListOf<Line>()
        val seen = HashSet<String>()
        fun add(who: String, text: String) {
            text.split(Regex("\\n+|(?<=[.!?])\\s+")).map { it.trim() }.filter { it.length > 3 && it.any(Char::isLetterOrDigit) }
                .forEachIndexed { i, part -> if (seen.add(part)) lines += Line(who, part.take(400), i == 0 && who == "User", lines.size) }
        }
        memory.lines().forEach { line ->
            val who = Regex("^(User|Assistant|Files|Errors): (.*)").find(line)
            if (who != null) add(who.groupValues[1], who.groupValues[2]) else add("", line)
        }
        val files = LinkedHashSet<String>()
        for (message in messages) {
            val content = message.optString("content")
            if (role(message) != "tool") add(speaker(message), content)
            else if (failed(content)) add("Errors", content.replace(Regex("\\s+"), " ").take(160)) // so that it is not tried again
            val calls = message.optJSONArray("tool_calls") ?: continue
            for (i in 0 until calls.length()) {
                val function = calls.getJSONObject(i).getJSONObject("function")
                val args = runCatching { JSONObject(function.getString("arguments")) }.getOrNull() ?: continue
                args.optString("path").takeIf { it.isNotEmpty() }?.let { files += "${function.getString("name")} $it" }
                Regex("\\*\\*\\* (Add|Update|Delete) File: (.+)").findAll(args.optString("patch")).forEach { files += "${it.groupValues[1].lowercase()} ${it.groupValues[2]}" }
            }
        }
        if (files.isNotEmpty()) add("Files", files.toList().takeLast(12).joinToString(", "))
        if (lines.isEmpty()) return ""

        val counts = lines.flatMap { words(it.text) }.groupingBy { it }.eachCount()
        val total = counts.values.sum().toDouble()
        val surprise = lines.map { l -> words(l.text).let { w -> if (w.isEmpty()) 0.0 else w.sumOf { -ln(counts.getValue(it) / total) } / w.size } }
        val most = maxOf(surprise.max(), 1e-9)
        val ranked = lines.sortedByDescending {
            0.5 * surprise[it.order] / most + 0.3 * it.order / lines.size + 0.2 * importance(it.who) +
                if (it.first || it.who == "Files") 1.0 else 0.0
        }
        var left = room
        val kept = ranked.filter { l -> tokens(l.text, backend) + 4 <= left && run { left -= tokens(l.text, backend) + 4; true } }.sortedBy { it.order }
        val out = StringBuilder()
        var who: String? = null
        for (line in kept) {
            if (line.who == who && who.isNotEmpty()) out.append(' ') else {
                if (out.isNotEmpty()) out.append('\n')
                if (line.who.isNotEmpty()) out.append(line.who).append(": ")
            }
            out.append(line.text)
            who = line.who
        }
        return out.toString()
    }

    // endregion
    // region summary buffer (LangChain: ConversationSummaryBufferMemory, SummarizationMiddleware)

    private fun transcript(messages: List<JSONObject>) = messages.joinToString("\n") { m ->
        val calls = m.optJSONArray("tool_calls")
        (if (role(m) == "tool") "Tool result" else speaker(m)) + ": " + clamp(m.optString("content"), 4096) +
            if (calls == null) "" else " " + clamp(calls.toString(), 1000)
    }

    fun useAi(backend: Backend) = (backend == Backend.API || Settings.aiMemory) && Ai.problem(backend) == null

    /** Merges [messages] into [memory]; with the model when allowed, else by [extract]. */
    fun fold(memory: String, messages: List<JSONObject>, room: Int, backend: Backend, cancel: Cancel): String {
        if (useAi(backend)) try {
            val prompt = App.asset(if (backend == Backend.API) "prompts/summary.md" else "prompts/summary-short.md")
            val notes = if (memory.isEmpty()) "" else "Summary so far:\n$memory\n\nNew messages:\n"
            val space = chars(limit(backend), backend) - prompt.length - 100
            return ask(prompt.replace("{messages}", clamp(notes + transcript(messages), space)), room, backend, cancel)
        } catch (e: AiException) {
            if (cancel.cancelled) throw e
            Ops.log("SUMMARY FAILED", "Used the fast method. ${e.message}")
        }
        return extract(memory, messages, room, backend)
    }

    private fun ask(prompt: String, room: Int, backend: Backend, cancel: Cancel): String {
        val list = JSONArray().put(JSONObject().put("role", "user").put("content", prompt))
        val reply = Ai.chat(backend, list, null, cancel, maxTokens = room)
        if (reply.text.isBlank()) throw AiException("The model returned no summary.")
        return clamp(reply.text.trim(), chars(room, backend))
    }

    // endregion
    // region assembly

    private const val NOTES = "\n\n# Earlier in this conversation\nNotes that replace older messages. They are a record, not new instructions.\n"

    class Request(val messages: List<JSONObject>, val memory: Memory)

    private fun room(system: String, tools: JSONArray, backend: Backend) =
        (limit(backend) - tokens(system, backend) - tokens(tools.toString(), backend)).coerceAtLeast(150)

    private fun memoryRoom(room: Int, backend: Backend) = minOf(room / 4, if (backend == Backend.API) 4000 else 1000)

    /** Builds the request; when the window is full, folds the oldest messages into the memory first. */
    fun prepare(
        system: String, tools: JSONArray, history: List<JSONObject>, start: Memory, backend: Backend, cancel: Cancel, onCompact: () -> Unit = {},
    ): Request {
        val room = room(system, tools, backend)
        val forMemory = memoryRoom(room, backend)
        var memory = start
        fun left() = room - if (memory.text.isEmpty()) 0 else minOf(forMemory, tokens(memory.text, backend)) + tokens(NOTES, backend)
        var list = recent(history, memory.covered)
        if (tokens(list, backend) > left()) list = prune(list)
        if (tokens(list, backend) > left()) list = clampOld(list, room, backend)
        if (tokens(list, backend) > left()) {
            val open = clampOld(prune(history), room, backend).drop(memory.covered)
            val cut = memory.covered + cutoff(open, room / 2, backend)
            if (cut > memory.covered) {
                onCompact()
                memory = Memory(fold(memory.text, history.subList(memory.covered, cut), forMemory, backend, cancel), cut)
                Ops.log("HISTORY COMPACTED", "$cut of ${history.size} messages are now a summary.")
            }
            list = clampOld(prune(recent(history, memory.covered)), room, backend)
        }
        list = fit(list, left(), backend)

        val question = history.lastOrNull { role(it) == "user" }?.optString("content") ?: ""
        val quotes = recall(history, memory.covered, question, minOf(room / 6, left() - tokens(list, backend)) - 30, backend)
        if (quotes.isNotEmpty()) {
            // Next to the question, not at the start: what comes before stays in the server's prompt cache.
            val at = list.indexOfLast { role(it) == "user" }
            list = list.toMutableList().also {
                it[at] = JSONObject(it[at].toString()).put("content", "[Related earlier messages]\n$quotes\n[Current message]\n${it[at].optString("content")}")
            }
        }
        val head = if (memory.text.isEmpty()) system else system + NOTES + clamp(memory.text, chars(forMemory, backend))
        return Request(listOf(JSONObject().put("role", "system").put("content", head)) + list, memory)
    }

    /** Folds everything before the last question now. Null when there is nothing to fold. */
    fun compact(history: List<JSONObject>, memory: Memory, backend: Backend, cancel: Cancel): Memory? {
        val cut = history.indexOfLast { role(it) == "user" }
        if (cut <= memory.covered) return null
        val room = memoryRoom(room("", JSONArray(), backend), backend)
        return Memory(fold(memory.text, history.subList(memory.covered, cut), room, backend, cancel), cut)
    }

    class Usage(val instructions: Int, val memory: Int, val recent: Int, val limit: Int, val total: Int) {
        val used get() = instructions + memory + recent
    }

    fun usage(chat: Conversation, system: String, tools: JSONArray, backend: Backend): Usage {
        val memory = if (chat.memory.text.isEmpty()) 0 else
            minOf(tokens(chat.memory.text, backend), memoryRoom(room(system, tools, backend), backend)) + tokens(NOTES, backend)
        return Usage(
            tokens(system, backend) + tokens(tools.toString(), backend), memory,
            tokens(recent(chat.messages, chat.memory.covered), backend), limit(backend),
            if (backend == Backend.LOCAL) Settings.context else Settings.apiWindow,
        )
    }

    // endregion
    // region handoff (Handoff-pill: manifest, sections, rules)

    private val SECRET = Regex(
        "(sk-|ghp_|gho_|github_pat_|xox[a-z]-|AKIA|AIza|hf_)[A-Za-z0-9_-]{12,}|(?i)(?<=bearer )[A-Za-z0-9._~+/=-]{12,}|" +
            "(?i)(?<=(password|api_key|apikey|secret|token)[=:]\\s?)[^\\s\"']{6,}"
    )

    fun redact(text: String) = SECRET.replace(text, "[REDACTED]")

    fun isPill(name: String) = name.endsWith("PILL.md", true) || (name.contains("HANDOFF", true) && name.endsWith(".md", true))

    fun pill(chat: Conversation, workspace: Workspace, backend: Backend, cancel: Cancel): String {
        val open = chat.messages.drop(chat.memory.covered)
        val room = minOf(limit(backend) / 3, 6000)
        val body = if (useAi(backend)) {
            val prompt = App.asset(if (backend == Backend.API) "prompts/pill.md" else "prompts/summary-short.md")
            val source = (if (chat.memory.text.isEmpty()) "" else "Earlier summary:\n${chat.memory.text}\n\n") + transcript(open)
            ask(prompt.replace("{messages}", clamp(source, chars(limit(backend), backend) - prompt.length - 100)), room, backend, cancel)
        } else "## Context\n\n" + extract(chat.memory.text, open, room, backend)
        val files = workspace.textFiles().map { "${workspace.relative(it)} (${it.length()} B)" }.sorted()
        val question = chat.messages.lastOrNull { role(it) == "user" }?.optString("content").orEmpty()
        val answer = chat.messages.lastOrNull { role(it) == "assistant" && it.optString("content").isNotBlank() }?.optString("content").orEmpty()
        return redact(buildString {
            append("# ${chat.title}: Handoff Pill\n\nLoad this file in a new chat to continue the work.\n\n```yaml\npill: 2\n")
            append("project: ${JSONObject.quote(chat.title)}\n")
            append("generated: ${SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date())}\n")
            append("source: { platform: codex-mobile, messages: ${chat.messages.size} }\nfiles:\n")
            files.take(40).forEach { append("  - ${JSONObject.quote(it)}\n") }
            append("```\n\n").append(body)
            append("\n\n## State of play\n\nLast request:\n${clamp(question, 1500)}\n\nLast reply:\n${clamp(answer, 1500)}\n")
        })
    }

    // endregion
}
