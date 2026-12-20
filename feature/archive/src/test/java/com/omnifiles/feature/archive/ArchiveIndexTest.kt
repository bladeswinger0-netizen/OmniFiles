package com.omnifiles.feature.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveIndexTest {

    @Test fun synthesisesMissingParentFolders() {
        val idx = ArchiveIndex(listOf(EntryInfo("a/b/c.txt", false, 3, 0)))
        assertEquals(listOf("a"), idx.children("").map { it.path })
        assertEquals(listOf("a/b"), idx.children("a").map { it.path })
        assertEquals(listOf("a/b/c.txt"), idx.children("a/b").map { it.path })
        assertTrue(idx.get("a")!!.isDir)
    }

    @Test fun explicitDirectoryEntryWins() {
        val idx = ArchiveIndex(listOf(EntryInfo("d/f", false, 1, 0), EntryInfo("d", true, 0, 42)))
        assertEquals(42L, idx.get("d")!!.modified)
    }

    @Test fun rejectsPathTraversal() {
        assertNull(normalizeEntryName("../evil"))
        assertNull(normalizeEntryName("a/../../b"))
        assertNull(normalizeEntryName("/"))
    }

    @Test fun normalisesSeparators() {
        assertEquals("a/b", normalizeEntryName("\\a\\b/"))
        assertEquals("x/y", normalizeEntryName("./x//y"))
    }
}
