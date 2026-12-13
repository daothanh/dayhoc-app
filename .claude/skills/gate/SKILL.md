---
name: gate
description: Run dayhoc-app's local quality gate (tokens, Android lint/test/build, iOS test/build), the same checks as CI. Use after any code change, before a commit or PR, or when asked to build, test or lint the app.
---

# Gate dayhoc-app

These are the same commands as `.github/workflows/ci.yml`. Only run the part your change touches, and run all of it before a PR.

0. Toolchain broken (JAVA_HOME, missing SDK)? Run `python3 tool/doctor.py` first.

1. **Tokens** (if `tokens/teachhub.tokens.json` or a generated token file changed):
   ```bash
   python3 tool/gen_tokens.py --check   # fails = run python3 tool/gen_tokens.py to regenerate
   ```

2. **Android** (from `android/`, JDK 21):
   ```bash
   ./gradlew lint testDevelopmentDebugUnitTest assembleDevelopmentDebug --console=plain
   ```
   Running one test class: `./gradlew testDevelopmentDebugUnitTest --tests '*ClassName*'`.
   `androidTest` (e.g. LocalDatabaseMigrationTest) needs a device or emulator: `./gradlew connectedDevelopmentDebugAndroidTest`.

3. **iOS** (from `ios/`):
   ```bash
   sim=$(xcrun simctl list devices available | grep -m1 -oE 'iPhone [^(]+' | sed 's/ *$//')
   xcodebuild test -project DayHoc.xcodeproj -scheme DayHoc -destination "platform=iOS Simulator,name=$sim" -quiet
   xcodebuild build -project DayHoc.xcodeproj -scheme DayHoc -configuration Release \
     -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO -quiet
   ```

Report each step as pass or fail, and quote the first error. Never call the gate passed if you skipped a step: name the step you skipped.
