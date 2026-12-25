---
name: api-contract-sync
description: >-
  Cross-check dayhoc-app Android and iOS API clients/DTOs against the backend
  OpenAPI contract (../dayhoc-backend/contracts/openapi.json, error_codes.json,
  CHANGELOG.md). Use before implementing or upgrading any API-backed feature, or
  when auditing missing/mismatched fields, endpoints, or error codes.
---

# Backend API Contract Sync (`dayhoc-app` ↔ `dayhoc-backend`)

`../dayhoc-backend` is relative to the main checkout and does not exist from inside a worktree. Resolve it first:

```bash
BE="$(dirname "$(git rev-parse --path-format=absolute --git-common-dir)")/../dayhoc-backend"
```

`openapi.json` is ~825 KB: query it with `jq` (`.paths["/v1/..."]`, `.components.schemas.<Name>`), never read it whole.

Source of truth:
- OpenAPI spec: `../dayhoc-backend/contracts/openapi.json`
- Error codes: `../dayhoc-backend/contracts/error_codes.json`
- Contract history: `../dayhoc-backend/contracts/CHANGELOG.md`

## Workflow

1. **Inspect Endpoints & Schemas Before Coding:**
   - Look up the exact path, HTTP method, query params, request body schema, response schema, status codes, and `Idempotency-Key` / rate-limit rules in `openapi.json`.
   - Check `CHANGELOG.md` for recent non-breaking additions, edge-case rules, or server behaviors not obvious from field types alone.

2. **Compare Against Client DTOs (Android & iOS):**
   - Android: `android/app/src/main/java/vn/dayhoc/app/**/**/*Api.kt`
   - iOS: `ios/DayHoc/Features/**/*API.swift`
   - Check for:
     - Required vs nullable/optional fields (ensure clients decode safely if an older server omits newly added fields).
     - `PATCH` payloads that must send explicit JSON `null` to clear a field vs omitting unchanged keys.
     - Server-returned non-blocking `warnings` (e.g. `TT29_PRIMARY_ACADEMIC`) or `details` payloads (e.g. `candidates`, `attemptsLeft`, `retryAfterSec`).

3. **Verify Error Codes:**
   - Cross-check client error handling against `../dayhoc-backend/contracts/error_codes.json` and `ApiError.kt` / `APIError.swift`.

4. **Report Contract Gaps Clearly:**
   - Separate **already available on backend (ready to integrate)** from **missing on backend (needs a `dayhoc-backend` PR)** before proposing implementation work.
