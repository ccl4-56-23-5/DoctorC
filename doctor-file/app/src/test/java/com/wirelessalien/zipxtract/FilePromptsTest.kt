package com.wirelessalien.zipxtract.activity

import org.junit.Assert.*
import org.junit.Test

class FilePromptsTest {
    @Test fun renameSelection() {
        assertEquals(2, FilePrompts.selectionEnd("报告.pdf", false))
        for (name in listOf(".env", "README", "a.")) assertEquals(name.length, FilePrompts.selectionEnd(name, false))
        assertEquals(5, FilePrompts.selectionEnd("ab.cd", true))
    }

    @Test fun deletePreview() {
        val text = FilePrompts.deletion(listOf("a/1", "b/1", "c/2", "d/3"))
        assertTrue(text.contains(java.io.File("a/1").path))
        assertTrue(text.contains("另有 1 项"))
        assertFalse(text.contains("d/3"))
        assertTrue(FilePrompts.deletion(listOf("folder/test.txt")).endsWith("test.txt"))
    }
}
