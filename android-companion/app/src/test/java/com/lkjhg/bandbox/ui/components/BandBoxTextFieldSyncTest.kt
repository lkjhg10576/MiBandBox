package com.lkjhg.bandbox.ui.components

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BandBoxTextFieldSyncTest {

    @Test
    fun `first character and sequential typing keep cursor advancing`() {
        val sync = TextFieldCursorSync("")

        val emit1 = sync.onLocalChange(TextFieldValue("h", selection = TextRange(1)))
        assertEquals("h", emit1)
        assertEquals(TextRange(1), sync.fieldValue.selection)
        assertNull(sync.syncExternal("h"))
        assertEquals(TextRange(1), sync.fieldValue.selection)

        val emit2 = sync.onLocalChange(TextFieldValue("ht", selection = TextRange(2)))
        assertEquals("ht", emit2)
        assertNull(sync.syncExternal("ht"))
        assertEquals(TextRange(2), sync.fieldValue.selection)
    }

    @Test
    fun `fast typing ignores stale echoes and never snaps cursor back`() {
        val sync = TextFieldCursorSync("")

        assertEquals("h", sync.onLocalChange(TextFieldValue("h", selection = TextRange(1))))
        assertEquals("ht", sync.onLocalChange(TextFieldValue("ht", selection = TextRange(2))))
        assertEquals("htt", sync.onLocalChange(TextFieldValue("htt", selection = TextRange(3))))

        // 旧帧回显先后到达，不能回滚本地文本或光标
        assertNull(sync.syncExternal("h"))
        assertEquals("htt", sync.fieldValue.text)
        assertEquals(TextRange(3), sync.fieldValue.selection)

        assertNull(sync.syncExternal("ht"))
        assertEquals("htt", sync.fieldValue.text)
        assertEquals(TextRange(3), sync.fieldValue.selection)

        assertNull(sync.syncExternal("htt"))
        assertEquals("htt", sync.fieldValue.text)
        assertEquals(TextRange(3), sync.fieldValue.selection)
    }

    @Test
    fun `middle edit and ime composing preserve selection and composition`() {
        val sync = TextFieldCursorSync("https://a.com/rss")

        // 在 // 后插入 w
        val inserted = TextFieldValue(
            text = "https://wa.com/rss",
            selection = TextRange(9),
            composition = TextRange(8, 9),
        )
        assertEquals("https://wa.com/rss", sync.onLocalChange(inserted))
        assertNull(sync.syncExternal("https://wa.com/rss"))
        assertEquals(TextRange(9), sync.fieldValue.selection)
        assertEquals(TextRange(8, 9), sync.fieldValue.composition)

        // 仅移动光标不触发外部回调
        val moved = sync.fieldValue.copy(selection = TextRange(3), composition = null)
        assertNull(sync.onLocalChange(moved))
        assertEquals(TextRange(3), sync.fieldValue.selection)
    }

    @Test
    fun `external paste clear and case normalization place cursor accurately`() {
        val sync = TextFieldCursorSync("")

        val pasted = "https://www.zhihu.com/rss"
        val afterPaste = sync.syncExternal(pasted)
        assertEquals(pasted, afterPaste?.text)
        assertEquals(TextRange(pasted.length), afterPaste?.selection)

        // 同长度大小写规整保留原光标位置
        val fxSync = TextFieldCursorSync("us")
        fxSync.onLocalChange(TextFieldValue("usd", selection = TextRange(2)))
        val normalized = fxSync.syncExternal("USD")
        assertEquals("USD", normalized?.text)
        assertEquals(TextRange(2), normalized?.selection)

        // 提交后外部清空回到 0
        val cleared = sync.syncExternal("")
        assertEquals("", cleared?.text)
        assertEquals(TextRange.Zero, cleared?.selection)
    }
}
