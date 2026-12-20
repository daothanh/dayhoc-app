package vn.dayhoc.app.teacher.classes

import org.junit.Assert.assertEquals
import org.junit.Test

class StudentImportFileTest {
    private fun ok(r: ImportFileResult) = (r as ImportFileResult.Ok).rows

    @Test
    fun `xlsx doc chuoi dung chung, ngay kieu so, sdt mat so 0, bo dong trong`() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("import-sample.xlsx").readBytes()

        val rows = ok(readImportFile(bytes, "hoc-sinh.xlsx"))

        assertEquals(
            listOf(
                ImportRow(2, "Lê Minh Khoa", "05/03/2011", "THCS Lê Lợi", "9A", null, "0912345678", null),
                ImportRow(4, "Trần Gia Hân", "7/4/2012", "THCS Nguyễn Du", "9D", "Trần Văn Nam", "0987 654 321", "Học chiều"),
            ),
            rows,
        )
    }

    @Test
    fun `file mau chi co dong vi du thi coi nhu rong`() {
        val bytes = java.io.File("src/main/assets/mau-nhap-hoc-sinh.xlsx").readBytes()

        assertEquals(ImportFileResult.Failed(ImportFileResult.Reason.Empty), readImportFile(bytes, "mau.xlsx"))
    }

    @Test
    fun `csv phan cach cham phay, co BOM, o co ngoac kep va xuong dong`() {
        val csv = "\uFEFFHọ tên;SĐT phụ huynh;Ghi chú\r\nAn;0912345678;\"Ghi \"\"đặc biệt\"\";\nhai dòng\"\r\n\r\nBình;;\r\n"

        val rows = ok(readImportFile(csv.toByteArray(), "ds.csv"))

        assertEquals(
            listOf(
                ImportRow(2, "An", guardianPhone = "0912345678", note = "Ghi \"đặc biệt\";\nhai dòng"),
                ImportRow(5, "Bình"),
            ),
            rows,
        )
    }

    @Test
    fun `khong co tieu de ho ten thi doc theo thu tu file mau`() {
        val rows = ok(readImportFile("A,B,C\nAn,01/02/2010,THCS X\n".toByteArray(), "ds.csv"))

        assertEquals(listOf(ImportRow(2, "An", "01/02/2010", "THCS X")), rows)
    }

    @Test
    fun `qua 1000 dong, file la, file rong`() {
        val many = "Họ tên\n" + (1..1001).joinToString("\n") { "HS $it" }
        assertEquals(ImportFileResult.Failed(ImportFileResult.Reason.TooMany), readImportFile(many.toByteArray(), "a.csv"))
        assertEquals(ImportFileResult.Failed(ImportFileResult.Reason.Unreadable), readImportFile(byteArrayOf(1, 2, 3), "a.pdf"))
        assertEquals(ImportFileResult.Failed(ImportFileResult.Reason.Empty), readImportFile("Họ tên\n".toByteArray(), "a.csv"))
    }

    @Test
    fun `csv khong phai UTF-8 thi bao luu lai CSV UTF-8`() {
        // "Họ tên\nAn Bình" kiểu ANSI: byte 0xE0 đứng một mình không hợp lệ trong UTF-8.
        val ansi = "Ho ten\nAn ".toByteArray() + byteArrayOf(0xE0.toByte()) + "\n".toByteArray()

        assertEquals(ImportFileResult.Failed(ImportFileResult.Reason.NotUtf8), readImportFile(ansi, "ds.csv"))
    }

    @Test
    fun `tieu de nam duoi dong ten lop thi bo cac dong phia tren`() {
        val csv = "Danh sách lớp 7A,,\n,,\nSTT,Họ và tên,SĐT phụ huynh\n1,An,0912345678\n2,Bình,\n"

        val rows = ok(readImportFile(csv.toByteArray(), "ds.csv"))

        assertEquals(listOf(ImportRow(4, "An", guardianPhone = "0912345678"), ImportRow(5, "Bình")), rows)
    }

    @Test
    fun `ten hoc sinh co chu Ten khong bi coi la tieu de`() {
        val rows = ok(readImportFile("A,B\nLê Văn Tên,01/02/2010\n".toByteArray(), "ds.csv"))

        assertEquals(listOf(ImportRow(2, "Lê Văn Tên", "01/02/2010")), rows)
    }
}
