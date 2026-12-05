# Melanie Android Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use `superpowers:subagent-driven-development` (recommended) or `superpowers:executing-plans` to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Convert the existing Android sample into a Spanish offline chat app that runs local GGUF models on the user's Vivo phone.

**Architecture:** Keep the existing Kotlin Android app and its JNI/C++ llama.cpp inference module. The app imports a GGUF through Android's document picker, copies it into app-private storage, streams model output into the chat UI, and resets native conversation state through the existing system-prompt processing path.

**Tech Stack:** Kotlin, Android Views/Material Components, Gradle, JNI/C++, `llama.cpp`, GGUF.

**Spec:** `docs/superpowers/specs/2026-12-05-ia-local-android-design.md`

## Global Constraints

- App language is Spanish; display name is “Melanie”.
- Support Android API 33 or newer and target `arm64-v8a`.
- Keep model inference on-device; do not add network permission or cloud dependency.
- Use the existing GGUF import flow and copy selected model into app-private storage.
- Avoid touching the pre-existing user change in `tools/server/server-chat.cpp`.
- Keep scope to `examples/llama.android` plus the design/plan documents.

## Review Focus

- Invalid or unreadable document selection: show a Spanish recovery message and leave the app usable.
- Low storage while importing a large GGUF: detect/handle copy failure and avoid marking a partial model ready.
- Model load failure or unsupported GGUF: report it without crashing or leaving controls disabled.
- Cancelled generation: restore the send controls and allow another prompt.
- New conversation: clear both visible messages and native chat context before the next prompt.

---

### Task 1: Give the sample its own Spanish app identity and chat layout

**Files:**
- Modify: `examples/llama.android/app/build.gradle.kts`
- Modify: `examples/llama.android/app/src/main/AndroidManifest.xml`
- Modify: `examples/llama.android/app/src/main/res/values/strings.xml`
- Modify: `examples/llama.android/app/src/main/res/values/colors.xml`
- Modify: `examples/llama.android/app/src/main/res/values/themes.xml`
- Modify: `examples/llama.android/app/src/main/res/layout/activity_main.xml`
- Modify: `examples/llama.android/app/src/main/res/layout/item_message_user.xml`
- Modify: `examples/llama.android/app/src/main/res/layout/item_message_assistant.xml`
- Modify: `examples/llama.android/app/src/main/res/drawable/` app-specific icons and message backgrounds

**Steps:**

- [x] Set `applicationId` to `com.local.ialocal`, keep `namespace` as `com.example.llama`, and set the display name to `Melanie`.
- [x] Replace the sample's metadata-first layout with a Spanish chat surface: app/model header, scrollable message list, empty state, text entry, send/stop control, and clear/new-chat action.
- [x] Apply a restrained dark palette and matching launcher icon; keep controls legible in Android's edge-to-edge layout.
- [ ] Run the Android debug build once the integrated implementation is complete; expected output is a debug APK with application ID `com.local.ialocal`.

### Task 2: Make model import, loading, and chat session recoverable

**Files:**
- Modify: `examples/llama.android/app/src/main/java/com/example/llama/MainActivity.kt`
- Modify: `examples/llama.android/app/src/main/java/com/example/llama/MessageAdapter.kt`
- Modify: `examples/llama.android/app/src/main/java/com/arm/aichat/InferenceEngine.kt`
- Modify: `examples/llama.android/lib/src/main/java/com/arm/aichat/internal/InferenceEngineImpl.kt`
- Modify: `examples/llama.android/lib/src/main/java/com/arm/aichat/AiChat.kt`
- Modify: `examples/llama.android/lib/src/main/cpp/ai_chat.cpp`

**Interfaces:**
- Add `suspend fun resetConversation(systemPrompt: String)` to `InferenceEngine`; it requires a loaded model and returns with the engine in `ModelReady` state.
- Implement reset by invoking the existing native `processSystemPrompt` method on the serial llama dispatcher; that native path clears chat/KV state before adding the new system prompt.
- Use one Spanish default system prompt for initial model setup and each new conversation.
- Track native initialization so error cleanup is safe, make native unload tolerate partially initialized resources, and clear the `AiChat` singleton when the engine is destroyed.

**Steps:**

- [x] Refactor `MainActivity` model selection into explicit idle/importing/loading/ready/error states; keep controls disabled until the inference engine is initialized, and show Spanish status and recoverable errors.
- [x] If engine initialization fails, expose `State.Error` so the UI exits its loading state; do not call native cleanup until native initialization has completed.
- [x] Copy the selected model in bounded chunks into app-private `filesDir/models`, report byte progress where the provider exposes size, and remove incomplete copies after failure.
- [x] Before import, compare known file size with available app storage; still catch copy-time storage errors when the provider reports no size.
- [x] Load the selected GGUF off the main thread; only enable chat after model load and the Spanish system prompt both succeed.
- [x] Stream generated text into the current assistant message, keep list position at the newest output, and restore controls on completion, cancellation, or error.
- [x] Implement stop by cancelling the active generation job and confirm the engine's Flow cancellation restores `ModelReady` before enabling another prompt.
- [x] Implement new chat by calling `resetConversation`, then clearing visible messages only after the native reset succeeds.
- [x] When switching models, unload the previous model safely before loading another; if the new model fails, clean partial native state and reload the previous model when its file is still available.
- [x] Store the last imported model filename and display label in local preferences and load that model on next launch; leave conversation history in memory only.
- [x] Keep only the active model copy in app-private storage after a successful switch; do not modify the user's source file.
- [x] Do not add conversation database or network capabilities.

### Task 3: Build the installable Android artifact

**Files:**
- No additional source files; use the Gradle project at `examples/llama.android`.

**Steps:**

- [ ] Run `./gradlew :app:assembleDebug` from `examples/llama.android`.
- [ ] Confirm the build produces `app/build/outputs/apk/debug/app-debug.apk` and that the Gradle application ID is `com.local.ialocal`.
- [ ] Report build limitations plainly if Android SDK/NDK availability, memory, or dependency access prevents producing the APK.
