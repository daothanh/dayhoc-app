package vn.dayhoc.app

import java.io.File

/** Chuỗi thật trong `strings.xml`, để unit test kiểm đúng câu người dùng đọc. */
val resourceStr: (Int, List<Any>) -> String = { id, args ->
    val name = NAMES.getValue(id)
    val text = TEXTS[name] ?: error("Thiếu chuỗi $name")
    // Như `rememberStr()` của app: luôn qua định dạng, nên "%" trần cũng lỗi ở đây.
    text.format(*args.toTypedArray())
}

private val NAMES by lazy { R.string::class.java.fields.associate { it.getInt(null) to it.name } }

private val TEXTS by lazy {
    Regex("<string name=\"([^\"]+)\">(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(File("src/main/res/values/strings.xml").readText())
        .associate { it.groupValues[1] to it.groupValues[2].replace("\\n", "\n").replace("\\'", "'").replace("&amp;", "&") }
}
