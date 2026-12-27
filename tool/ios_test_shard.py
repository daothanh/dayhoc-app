#!/usr/bin/env python3
"""In cờ -only-testing cho một phần test iOS: ios_test_shard.py <phần, từ 1> <số phần>.

Phần 1 thêm toàn bộ unit test. Lớp UI test tự lấy từ mã nguồn nên lớp mới không bị sót.
"""
import re
import sys
from pathlib import Path

UI = Path(__file__).resolve().parent.parent / "ios" / "DayHocUITests"


def suites(folder: Path = UI) -> dict[str, int]:
    found = {}
    for file in sorted(folder.glob("*.swift")):
        # Chia theo lớp: từ `class X: XCTestCase` tới lớp kế tiếp trong cùng file.
        parts = re.split(r"class (\w+)\s*:\s*XCTestCase", file.read_text(encoding="utf-8"))
        for name, body in zip(parts[1::2], parts[2::2]):
            found[name] = len(re.findall(r"\bfunc test\w*\(", body))
    return found


def split(found: dict[str, int], total: int) -> list[list[str]]:
    shards = [[] for _ in range(total)]
    load = [0] * total
    # Lớp nhiều ca trước, vào phần đang nhẹ nhất.
    for name in sorted(found, key=lambda n: (-found[n], n)):
        i = load.index(min(load))
        shards[i].append(name)
        load[i] += found[name]
    return shards


if __name__ == "__main__":
    index, total = int(sys.argv[1]), int(sys.argv[2])
    found = suites()
    shards = split(found, total)
    assert found and all(shards) and sorted(sum(shards, [])) == sorted(found)
    flags = [f"DayHocUITests/{name}" for name in shards[index - 1]]
    if index == 1:
        flags.insert(0, "DayHocTests")
    print(" ".join(f"-only-testing:{f}" for f in flags))
