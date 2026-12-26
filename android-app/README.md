# Codex Mobile

Android app for AI chat, a coding agent and security review, using **Local AI** (on the phone, offline) or the **OpenAI API**. Made for the Vivo Y12s: Android 11, Helio P35 (Cortex-A53), 3 GB RAM, 720×1600. Works from Android 9.

## How to use

1. Install `app-arm64-v8a-release.apk` and allow "Install unknown apps".
2. **Local AI:** *Models* tab → download Qwen2.5 0.5B → tap it → *Start*.
3. **API:** *Setup* tab → enter the API key → *Save settings*. In *Chat*, tap *API*.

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
