"""Sinh file mẫu nhập học sinh (US-1.5 AC1) cho cả hai app.

Chạy: python3 tool/gen_import_template.py  (cần openpyxl). Cột phải khớp thứ tự file mẫu trong
StudentImportFile.kt (Android) và StudentImportFile.swift (iOS).
"""
from datetime import date
from pathlib import Path

from openpyxl import Workbook
from openpyxl.comments import Comment
from openpyxl.styles import Font

ROOT = Path(__file__).resolve().parent.parent
OUT = [
    ROOT / "android/app/src/main/assets/mau-nhap-hoc-sinh.xlsx",
    ROOT / "ios/DayHoc/Resources/mau-nhap-hoc-sinh.xlsx",
]
HEADERS = ["Họ tên học sinh *", "Ngày sinh (dd/mm/yyyy)", "Trường", "Lớp chính khóa", "Tên phụ huynh", "SĐT phụ huynh", "Ghi chú"]
WIDTHS = [26, 22, 22, 16, 22, 16, 30]

wb = Workbook()
ws = wb.active
ws.title = "Học sinh"
ws.append(HEADERS)
for cell in ws[1]:
    cell.font = Font(bold=True)
ws["A1"].comment = Comment("Bắt buộc. Mỗi dòng một học sinh, tối đa 1.000 dòng.", "DayHoc")
ws["B1"].comment = Comment("Ghi theo dạng ngày/tháng/năm, ví dụ 05/03/2011.", "DayHoc")
ws["F1"].comment = Comment("Số di động 10 số, ví dụ 0912345678. Để trống nếu chưa có.", "DayHoc")
ws.append(["Nguyễn Văn An (dòng ví dụ, xóa trước khi nhập)", date(2011, 3, 5), "THCS Nguyễn Du", "9A", "Nguyễn Thị Hoa", "0912345678", ""])
ws["B2"].number_format = "dd/mm/yyyy"
ws["F2"].number_format = "@"
for i, w in enumerate(WIDTHS):
    ws.column_dimensions[chr(ord("A") + i)].width = w
ws.freeze_panes = "A2"

for path in OUT:
    path.parent.mkdir(parents=True, exist_ok=True)
    wb.save(path)
    print(path.relative_to(ROOT))
