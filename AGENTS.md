# UltraP2P 2.0 Agent Rules

You are working on UltraP2P 2.0, a lightweight, offline Android peer-to-peer file-transfer application developed on Termux.

## 1. Skill Activation Map

Activate relevant skills based on the task:
- **UltraP2P Core Logic & Protocol Work:** `ultrap2p-engineering` (Wire framing, state machines, resume, Wi-Fi Direct, SAF).
- **Bug Fixing & Triage:** `debugging-and-error-recovery`, `ultrap2p-engineering`.
- **Pre-Completion & Verification:** `verification-before-completion`.
- **Writing Tests & Regression Checks:** `test-driven-development`, `testing-setup`.
- **Architectural & Layer Review:** `android-architecture`, `code-review-and-quality`.
- **Permissions, IPC & SAF:** `android-permissions-security`.
- **Coroutines & Flow:** `kotlin-coroutines-expert`.
- **Low-level Sockets & Streaming:** `wifi-wireless`.

## 2. Core Operational Rules

1. **Source First:** Always inspect actual source files (`Protocol.kt`, `TcpTransport.kt`, `WifiDirectManager.kt`, etc.) before making claims or proposing edits.
2. **Preserve Architecture:** Strict offline Wi-Fi Direct + TCP. Never introduce QR codes, Bluetooth, cloud services, analytics, or logins.
3. **Android Platform Standards:** Adhere to Android 15 (API 35) Scoped Storage, SAF, and modern Kotlin coroutine structured concurrency.
4. **Incremental & Reviewable:** Keep diffs small and focused. Never perform sweeping refactoring or touch unrelated modules.
5. **Verified Builds:** After any code change, verify with the Termux build environment:
   - Tests: `./test.sh` (or `gradle --no-daemon :app:testDebugUnitTest`)
   - Compilation: `./build.sh debug` (or `gradle --no-daemon --max-workers=2 :app:assembleDebug`)
6. **Honest Reporting:** Report test or build failures accurately. Never claim tests passed or real-device testing occurred without actual verification output.
7. **Explicit Approval:** Always request explicit user approval before performing destructive operations (deleting files, resetting git history, altering package structure).
8. **Tool & Model Integrity:** Do not install unnecessary external tools, dependencies, or change active AI models/providers without user consent.
