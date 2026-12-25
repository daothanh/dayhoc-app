## Build và kiểm tra

Stack, môi trường và quy ước đầy đủ ở `README.md`. Lỗi toolchain: `python3 tool/doctor.py`.

Trước khi báo xong, chạy skill `/gate` (cùng lệnh với CI): `python3 tool/gen_tokens.py --check`, Android `./gradlew lint testDevelopmentDebugUnitTest assembleDevelopmentDebug`, iOS `xcodebuild test` trên simulator.

Luật hay vấp:

- Không sửa tay `TeachHubTokens.kt` / `TeachHubTokens.swift`: sửa `tokens/teachhub.tokens.json` rồi chạy `python3 tool/gen_tokens.py`.
- Không import chéo giữa `teacher`, `parent`, `student`. Thứ dùng chung đặt ở `core`.
- Màn hình chỉ dùng token và component trong `core/designsystem` (Android), `Core/DesignSystem` (iOS).
- Feature làm Android trước, iOS theo sau, cùng danh sách màn và ca kiểm thử.

## Điều phối agent

Tính năng mới, hoặc đổi nghiệp vụ hay giao diện: mở `claude --agent product-owner`. Agent này điều phối cả team; luồng đầy đủ ở `.claude/agents/product-owner.md`. Phiên thường chỉ điều phối việc nhỏ, theo bảng dưới. Sub-agent bỏ qua mục này, chỉ làm việc được giao.

| Việc | Agent |
| --- | --- |
| Khả thi, contract, thiết kế kỹ thuật, chia PR | `system-architect` |
| Luồng, màn, trạng thái; so ảnh với Figma | `senior-designer` |
| Code repo `dayhoc-backend` | `backend-dev` |
| Code Android, fixtures, token | `android-dev` |
| Code iOS, sau Android | `ios-dev` |
| Review nghiệp vụ, UI/UX hoặc code | `reviewer` |
| Gate, E2E, smoke api-dev, deploy, log CI | `qa-runner` |

- Nghiệp vụ và UI/UX phải qua `reviewer` trước khi trình Owner. Owner chưa chốt thì chưa code.
- Việc nhỏ (sửa cho đúng luật, thiết kế đã chốt): dev → `reviewer` (code) → `qa-runner`.
- Mỗi PR một worktree trong `.claude/worktrees/`, các agent dùng chung, mỗi lúc một agent ghi hoặc build. Giao việc bằng đường dẫn tuyệt đối, kể cả repo backend.
- Hỏi Owner trước khi push, mở PR, merge, mở issue, đổi phạm vi hay luật nghiệp vụ.

## Agent skills

### Issue tracker

Issue nằm ở GitHub Issues của daothanh/dayhoc-app (dùng `gh`). Repo public: không ghi email, IP, số tài khoản vào issue. See `docs/agents/issue-tracker.md`.

### Triage labels

Bộ nhãn mặc định: needs-triage, needs-info, ready-for-agent, ready-for-human, wontfix. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: `GLOSSARY.md` + `docs/adr/` ở gốc repo. See `docs/agents/domain.md`.
