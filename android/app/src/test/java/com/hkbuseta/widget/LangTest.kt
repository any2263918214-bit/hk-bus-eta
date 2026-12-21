package com.hkbuseta.widget

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** v2.12.56：確認執行時繁→簡轉換與 res/values-zh-rCN/strings.xml 完全一致。 */
class LangTest {
    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.firstOrNull { it.isDirectory } ?: error("res dir not found")
    }

    private fun parseStrings(file: File): Map<String, String> {
        val text = file.readText(Charsets.UTF_8)
        val rx = Regex("<string\\s+name=\"([^\"]+)\">([\\s\\S]*?)</string>")
        return rx.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun hk2sMatchesSimplifiedResources() {
        val base = resDir()
        val trad = parseStrings(File(base, "values/strings.xml"))
        val simp = parseStrings(File(base, "values-zh-rCN/strings.xml"))
        assertEquals(trad.keys, simp.keys)
        for ((name, value) in trad) {
            assertEquals("resource mismatch: $name", simp[name], Lang.convert(value))
        }
    }

    @Test fun commonUiStringsConvert() {
        assertEquals("预定班次", Lang.convert("預定班次"))
        assertEquals("实时", Lang.convert("實時"))
        assertEquals("需要帮你寻找下一班吗？", Lang.convert("需要幫你尋找下一班嗎？"))
        assertEquals("暂时不需要", Lang.convert("暫時不需要"))
        assertEquals("已当作赶上", Lang.convert("已當作趕上"))
        assertEquals("乾隆皇帝", Lang.convert("乾隆皇帝"))
        assertEquals("下一班", Lang.convert("下一班"))
    }
}
