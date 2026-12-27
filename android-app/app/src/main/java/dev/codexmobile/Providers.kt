package dev.codexmobile

/**
 * Services that answer the OpenAI chat API. Each keeps its own key and model, so switching never sends
 * a key to another company. No model names besides stable aliases: the lists change too often.
 */
enum class Provider(
    val title: String, val note: String, val url: String, val keyPage: String = "", val model: String = "",
    /** Tokens of history sent by default. */
    val window: Int = 128_000,
    /** Whether the image, speech and transcription tasks can work. */
    val media: Boolean = false,
) {
    OPENAI("OpenAI", "GPT models. Paid.", "https://api.openai.com/v1", "https://platform.openai.com/api-keys", "gpt-5.4-mini", media = true),
    OPENROUTER("OpenRouter", "One key for hundreds of models: GPT, Claude, Gemini, Llama, Qwen, DeepSeek. Those marked free cost nothing but have a daily limit.",
        "https://openrouter.ai/api/v1", "https://openrouter.ai/keys", "openrouter/free"),
    GEMINI("Google Gemini", "Gemini models. Has a free tier with limits.", "https://generativelanguage.googleapis.com/v1beta/openai",
        "https://aistudio.google.com/apikey", "gemini-flash-latest"),
    GROQ("Groq", "Very fast open models. Has a free tier, but only for short chats.", "https://api.groq.com/openai/v1", "https://console.groq.com/keys", window = 6_000),
    DEEPSEEK("DeepSeek", "DeepSeek models. Paid.", "https://api.deepseek.com/v1", "https://platform.deepseek.com/api_keys", window = 64_000),
    HUGGINGFACE("Hugging Face", "Many open models with one token. Small free allowance.", "https://router.huggingface.co/v1",
        "https://huggingface.co/settings/tokens", window = 32_000),
    CUSTOM("Custom", "Any OpenAI-compatible server, or Ollama on your Wi-Fi.", "", media = true);

    companion object {
        /** The provider that an address typed into version 1.3 or older belongs to. */
        fun of(url: String) = if (url.isEmpty()) OPENAI else values().find { it.url == url } ?: CUSTOM

        /** Order for the picker: free models first, then by name. */
        fun sort(models: List<String>) = models.distinct().sortedWith(compareBy({ !isFree(it) }, { it.lowercase() }))
        fun isFree(model: String) = model.endsWith(":free") || model == "openrouter/free"
    }
}
