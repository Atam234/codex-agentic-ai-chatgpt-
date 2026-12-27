# Codex Mobile

Android app for AI chat, a coding agent and security review, using **Local AI** (on the phone, offline) or **online AI** (OpenAI, OpenRouter, Google Gemini, Groq, DeepSeek, Hugging Face, or your own server). Made for the Vivo Y12s: Android 11, Helio P35 (Cortex-A53), 3 GB RAM, 720×1600. Works from Android 9.

## How to use

1. Install `app-arm64-v8a-release.apk` and allow "Install unknown apps".
2. **Local AI:** *Models* tab → download Qwen2.5 0.5B → tap it → *Start*.
3. **Online AI:** *Setup* tab → *Provider* → *Get a key* → paste it → *Choose a model*. In *Chat*, tap *API*. OpenRouter, Gemini and Groq have free tiers. *Menu* → *Change AI model* switches between everything that is set up.

| Feature | Local AI | API |
| --- | --- | --- |
| Chat, compact, skills | yes | yes |
| Agent (reads and writes files) | yes, limited | yes, with `apply_patch` and shell |
| Code review, adversarial review, security scan, threat model | yes, one small file | yes, whole workspace |
| OpenAI CLI | yes | yes |
| Read text aloud | phone voice | OpenAI voice |
| Voice input | phone speech recognition | transcription |
| Create images | no | yes |

The Agent asks before every file change and shell command. The look has three palettes (Amber, Ice, Moss), chosen in *Setup*.

## Servers

The app has no server of its own. Local AI runs `llama-server` inside the phone, reachable only from the phone. Online AI talks straight from the phone to the chosen provider, with your key. Each provider keeps its own key and model (`Providers.kt`). Images, OpenAI voice and transcription need OpenAI or a custom server.

Downloadable models keep the licence of their maker: Gemma (Gemma Terms), Llama (Llama 3.2 Community License), LFM2.5 (LFM Open License), the others Apache-2.0.

## Context window and history

Every message stays saved on the phone. What the AI is sent is chosen per request in `ContextWindow.kt`, so a long chat keeps working:

1. Tokens are estimated and corrected with the counts the server reports. A third of the local context (a fifth for the API) stays free for the answer.
2. When the window is full, repeated tool results and all but the last three of each tool are replaced by a note; errors stay. Then long old tool results and pasted texts are cut to their start and end.
3. If that is not enough, the oldest messages are folded into a summary. The API writes it. Local AI keeps the key sentences without running the model (*Fast*), or writes it itself (*By the AI*, in *Setup*).
4. Older messages that match the current question are quoted next to it.
5. If a server still answers that the request is too long, it is retried at half the size.

*Menu* in *Chat* has history search, manual compaction, and handoff: a `_HANDOFF_PILL.md` file that a new chat, or another AI app, can continue from.

| Repository | Ported from it |
| --- | --- |
| `langchain-ai/langchain` | Approximate token count, cutoff search that keeps tool calls with their results, summary buffer, summary prompt |
| `microsoft/LLMLingua` | Sentence selection under a token budget, BM25 ranking. Its perplexity model needs PyTorch, so word frequency in the chat takes its place |
| `NirDiamant/Agent_Memory_Techniques` | Salience score (relevance, recency, importance), recall of evicted messages, short summary prompt |
| `iota-uz/context` | Removal of repeated and old tool results, errors kept, order of the compaction steps |
| `wilbeibi/catchup` | Head and tail clamp, excerpts, search across chats |
| `Swarno1996/Handoff-pill` | Handoff file format, sections and rules |

These are Kotlin rewrites of the algorithms, not copies of the Python, TypeScript and Go programs. Prompts are in `prompts/`, licences in `licenses/`.

## What comes from which repository

| Repository | Used as |
| --- | --- |
| `codex` | `apply_patch` and file search, compiled for Android from `codex-rs` (`native/codex-tools`); agent and review prompts |
| `openai-go` | The API client for both backends (`native/bridge`) |
| `openai-cli` | The whole CLI, compiled for Android |
| `codex-security` | Security scan, threat model, severity rubric, and its skills |
| `codex-plugin-cc` | Adversarial review prompt and its skills |
| `skillscodex` | Curated and system skills |

Not included: the full Codex CLI/TUI, which needs V8 and desktop sandboxes; scripts that need Node, Python or git; and the eight Figma skills, whose licence (Figma Developer Terms) is not an open one. Local inference is [llama.cpp](https://github.com/ggml-org/llama.cpp), which is not in the six repositories.

## Design

The four native programs ship as `lib*.so` and are executed from the native library directory. Running the model in its own process means that running out of memory stops the model, not the app. `llama-server` listens on 127.0.0.1 with a random key per start. The API key is encrypted with the Android Keystore. Patches are confined to the workspace by `native/codex-tools/exec-server-shim`.

## Build

Check out the six repositories side by side. Requires JDK 17+, Gradle 8.14, Go, Rust, CMake, Ninja, Python 3, the Android SDK and NDK r28.

```sh
rustup target add aarch64-linux-android
export ANDROID_HOME=... ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.2.13676358
scripts/build-native.sh arm64-v8a
scripts/build-apk.sh        # signs with ~/.codexmobile/release.jks; back this file up
```

Tests: `gradle :app:testDebugUnitTest`, `go test .` in `native/bridge`, and `cargo test --workspace` in `native/codex-tools` (two upstream tests rely on file permissions and fail when run as root). Set `CODEXMOBILE_HOST_BIN` to a folder with host builds of the programs, and `CODEXMOBILE_TEST_MODEL` to a GGUF file, to also run the end-to-end tests.
