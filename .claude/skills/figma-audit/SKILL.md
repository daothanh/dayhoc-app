---
name: figma-audit
description: >-
  Audit DayHoc Android and iOS screens against Figma Design System v2 and Hi-Fi
  Mockups (file kOMrSBbbMkgGSBTNnFV72z) in both Light and Dark modes using the
  Figma MCP server and simulator/emulator screenshots. Use when building a new
  screen, upgrading UI, checking visual parity, or verifying DS v2 tokens.
---

# Figma Visual & Token Audit (`dayhoc-app`)

Source Figma file: `https://www.figma.com/design/kOMrSBbbMkgGSBTNnFV72z`

## Workflow

1. **Fetch Figma Design Context via `figma` MCP:**
   - Locate the target frame(s) (e.g., Flow I `I01–I22`, Flow D `D01–D31`, Flow H `H01–H17`, Dark mode `DK01–DK12`).
   - Extract layout structure, text hierarchy (`DayHoc/*`), spacing/radius/color tokens, component variants, and edge states (Loading, Empty, Error, Offline, Disabled/Read-only).
   - If the `figma` MCP requires OAuth sign-in on first use, prompt the user to complete Figma authentication in the browser and retry.

2. **Check Design System v2 Tokens:**
   - Verify all referenced colors, typography, spacing, and radii exist in `tokens/teachhub.tokens.json`.
   - If a Figma token is missing or updated, update `tokens/teachhub.tokens.json` and run `python3 tool/gen_tokens.py` (never hand-edit `TeachHubTokens.kt` or `TeachHubTokens.swift`).
   - Verify Dark mode rules (e.g. `action/selected/indicator` uses Ink in Light and Lime in Dark; no white text on Lime backgrounds; touch targets >= 44dp/pt).

3. **Verify Code Compliance:**
   - Confirm screens only use `core/designsystem` (Android) and `Core/DesignSystem` (iOS) components and `TeachHubTokens` (zero hard-coded hex colors or raw typography styles).
   - Verify all interactive states: Loading skeleton/spinner, Empty state, Error + Retry, Offline/Read-only banners, long-text truncation.

4. **Capture & Compare Screenshots (Light & Dark):**
   - **iOS Simulator:**
     ```bash
     xcrun simctl ui booted appearance light
     xcrun simctl io booted screenshot /tmp/ios-light.png
     xcrun simctl ui booted appearance dark
     xcrun simctl io booted screenshot /tmp/ios-dark.png
     ```
   - **Android Emulator/Device:**
     ```bash
     adb shell cmd uimode night no && adb exec-out screencap -p > /tmp/android-light.png
     adb shell cmd uimode night yes && adb exec-out screencap -p > /tmp/android-dark.png
     ```
   - Report every discrepancy by screen ID, platform, mode (Light/Dark), and exact file/line reference.
