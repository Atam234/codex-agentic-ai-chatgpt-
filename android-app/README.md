# Codex Mobile

Android app na nagpapatakbo ng AI chat, coding agent at security review, gamit ang **Local AI** (nasa telepono, offline) o ang **OpenAI API**. Ginawa para sa Vivo Y12s: Android 11, Helio P35 (Cortex-A53), 3 GB RAM, 720×1600. Gumagana mula Android 9.

## Paano gamitin

1. I-install ang `app-arm64-v8a-release.apk` (payagan ang "Install unknown apps").
2. **Local AI:** tab na *Modelo* → i-download ang Qwen2.5 0.5B → i-tap → *Paandarin*.
3. **API:** tab na *Settings* → ilagay ang API key → *I-save*. Sa *Chat*, i-tap ang unang button para lumipat.

| Feature | Local AI | API |
| --- | --- | --- |
| Chat, compact, skills | oo | oo |
| Agent (basa at gawa ng files) | oo, limitado | oo, kasama ang `apply_patch` at shell |
| Code review, adversarial review, security scan, threat model | oo, isang maliit na file | oo, buong workspace |
| OpenAI CLI | oo | oo |
| Pagbasa ng text nang malakas | boses ng telepono | OpenAI voice |
| Voice input | speech recognition ng telepono | transcription |
| Paggawa ng larawan | hindi | oo |

Bawat pagbabago ng file at bawat shell command ng Agent ay hihingi muna ng pahintulot.

## What comes from which repository

| Repository | Used as |
| --- | --- |
| `codex` | `apply_patch` and file search, compiled for Android from `codex-rs` (`native/codex-tools`); agent, review and compact prompts |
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
