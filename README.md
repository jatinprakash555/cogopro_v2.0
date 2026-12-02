# CogoPro v2.0

Fast, general-purpose on-device Android AI assistant built from scratch with **Rust + C++ (`PrismML-Eng/llama.cpp`)** and an iOS-inspired frosted glassmorphic UI.

## Features
- **On-Device Ternary Inference (`arm64-v8a`)**: Compiled with `-O3 -march=armv8.2-a+dotprod+fp16`, running `Ternary-Bonsai-2-2B-PQ2_0` at ~11.7–12 tok/s decode on mid-range 6 GB RAM phones.
- **1-Tap In-App Model Downloader**: Resumable HTTP download for `Ternary-Bonsai-2-2B-PQ2_0.gguf` (493 MB) or `+ Vision mmproj-Q8_0` (841 MB) directly from Hugging Face.
- **Multimodal Vision**: Attach Gallery/Camera photos (auto-scaled to `448px` with lazy-loaded `mmproj` to save RAM during text chats).
- **Smart Live Grounding**: Auto-detects current/factual queries (`Auto` / `Web` / `Offline` toggle) and queries **Open-Meteo** (live weather), **Wikipedia**, and **DuckDuckGo Lite** in parallel.
- **Smooth Streaming & Short-Notes UI**: `DiffUtil` payload updates, live Markdown rendering, multi-turn session memory, per-response telemetry (`tok`, `tok/s`, `TTFT`, `EOS`), and 1-tap **Copy**.
- **Privacy & UPI-Safe**: Zero `AccessibilityService` or screen-overlay permissions.

## Architecture
- `app/src/main/cpp/bonsai_cpp.cpp` — C++ JNI backend wrapping `PrismML-Eng/llama.cpp` (`prism` branch) + `mtmd` vision.
- `rust_core/src/lib.rs` — Rust staticlib (`cogopro_rust`) handling JNI entrypoints, `AtomicBool` instant cancellation, UTF-8 token buffering, and decode `tok/s` / TTFT telemetry.
- `app/src/main/java/com/cogopro/v2/` — Kotlin MVVM UI, `ModelDownloader`, `WebSearchEngine`, and `MarkdownNoteRenderer`.

## Build Prerequisites
1. Android NDK `25.1.8937393` + CMake `3.22.1`
2. Rust (`aarch64-linux-android` target):
   ```bash
   rustup target add aarch64-linux-android
   cd rust_core && cargo build --release --target aarch64-linux-android
   ```
3. Clone PrismML's `llama.cpp` fork into `app/src/main/cpp/llama.cpp`:
   ```bash
   git clone --depth 1 https://github.com/PrismML-Eng/llama.cpp.git app/src/main/cpp/llama.cpp
   ```
4. Build via Gradle (`:CogoProV2:app:assembleDebug` or `assembleRelease`).
