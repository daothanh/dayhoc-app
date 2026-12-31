#!/usr/bin/env python3
"""In cờ -only-testing cho một phần test iOS: ios_test_shard.py <phần, từ 1> <số phần>.

Phần 1 thêm toàn bộ unit test. Lớp UI test tự lấy từ mã nguồn nên lớp mới không bị sót.
Chia theo thời gian ước tính: số ca nhân số giây mỗi ca.
"""
import re
import sys
from pathlib import Path

UI = Path(__file__).resolve().parent.parent / "ios" / "DayHocUITests"

# Giây mỗi ca, đo trên simulator iPhone 17 ngày 30/12/2026. Chỉ ghi lớp chậm hơn hẳn mức chung; đo lại khi các job lệch nhau nhiều.
SECONDS = {
    "AddStudentContactsUITests": 37,
    "ComplianceUITests": 49,
    "FeeOverrideUITests": 57,
    "GradeEntryUITests": 41,
    "GradeItemsUITests": 35,
    "GradesLargeTextUITests": 41,
    "InviteAllUITests": 29,
    "IssueInvoiceUITests": 46,
    "PayoutUITests": 42,
    "PlanUITests": 32,
    "RecordPaymentUITests": 28,
    "SettingsUITests": 39,
    "StudentChangeUITests": 29,
    "StudentEditUITests": 41,
}
DEFAULT_SECONDS = 20
# Unit test và bản Release chỉ chạy ở phần 1.
FIRST_SHARD_SECONDS = 350


def suites(folder: Path = UI) -> dict[str, int]:
    found = {}
    for file in sorted(folder.glob("*.swift")):
        # Chia theo lớp: từ `class X: XCTestCase` tới lớp kế tiếp trong cùng file.
        parts = re.split(r"class (\w+)\s*:\s*XCTestCase", file.read_text(encoding="utf-8"))
        for name, body in zip(parts[1::2], parts[2::2]):
            found[name] = len(re.findall(r"\bfunc test\w*\(", body)) * SECONDS.get(name, DEFAULT_SECONDS)
    return found


def split(found: dict[str, int], total: int) -> list[list[str]]:
    shards = [[] for _ in range(total)]
    load = [FIRST_SHARD_SECONDS] + [0] * (total - 1)
    # Lớp lâu trước, vào phần đang nhẹ nhất.
    for name in sorted(found, key=lambda n: (-found[n], n)):
        i = load.index(min(load))
        shards[i].append(name)
        load[i] += found[name]
    return shards


if __name__ == "__main__":
    index, total = int(sys.argv[1]), int(sys.argv[2])
    found = suites()
    assert SECONDS.keys() <= found.keys(), f"SECONDS còn lớp đã đổi tên hoặc xóa: {SECONDS.keys() - found.keys()}"
    shards = split(found, total)
    assert found and all(shards) and sorted(sum(shards, [])) == sorted(found)
    flags = [f"DayHocUITests/{name}" for name in shards[index - 1]]
    if index == 1:
        flags.insert(0, "DayHocTests")
    print(" ".join(f"-only-testing:{f}" for f in flags))
