---
name: android-ios-parity
description: >-
  Guide and audit 1-to-1 feature parity between Android (Kotlin/Jetpack Compose)
  and iOS (Swift/SwiftUI) in dayhoc-app per ADR D25. Use when porting a feature
  from Android to iOS, implementing a cross-platform feature, or auditing parity
  gaps between platforms.
---

# Android ↔ iOS Feature Parity (`dayhoc-app`)

Per ADR D25 and `CLAUDE.md`, features are built Android-first, followed by iOS with identical screen coverage, business-rule presentation logic, and unit test matrices.

## Parity Checklist

1. **Architecture & Role Isolation:**
   - Android: `vn.dayhoc.app.<role>.<feature>` (`ViewModel` + `StateFlow`).
   - iOS: `DayHoc/Features/<Role>/<Feature>` (`@Observable` `@MainActor` model).
   - Never import across `teacher`, `parent`, `student`; shared primitives belong in `core` / `Core`.

2. **Pure Rules & Shared Test Matrix:**
   - Keep pure formatting, validation, state mapping, and patch-building functions in `*Rules.kt` / `*Rules.swift`.
   - Mirror every unit test case 1-to-1 between `android/app/src/test/...` and `ios/DayHocTests/...`.
   - For offline/outbox logic, both platforms MUST pass the shared JSON fixtures in `fixtures/`.

3. **API & Error Handling:**
   - Match DTO fields, optional/default decoding (backward compatibility with older servers), and `Idempotency-Key` retry semantics across both clients.
   - Handle identical server error codes (`PLAN_LIMIT_EXCEEDED`, `READONLY_PLAN_LIMIT`, `CONFLICT_STALE`, `VALIDATION_FAILED`, `STUDENT_POSSIBLE_DUPLICATE`, network/timeout) with matching Vietnamese copy.

4. **UI, Navigation & Localization:**
   - Android strings in `android/app/src/main/res/values/strings.xml` ↔ iOS strings in `ios/DayHoc/Resources/Localizable.xcstrings`.
   - Verify SwiftUI `NavigationStack` child destinations (`navigationDestination(item:)`) are hosted at the owning screen's `*Host` (not sibling to the parent route, which causes premature pop-to-root).
   - Verify both platforms support pull-to-refresh, refresh-on-appear/resume after child edits, optimistic toggle rollback on error, and Light/Dark modes.

5. **Verification:**
   - Run the `gate` skill covering tokens, Android lint/unit tests/build, and iOS unit tests/Release build.
