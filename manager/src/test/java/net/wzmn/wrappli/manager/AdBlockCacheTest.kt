package net.wzmn.wrappli.manager

import org.junit.Assert.assertEquals
import org.junit.Test

class AdBlockCacheTest {
    @Test
    fun onlyWhatBelongsToNoListInUse() {
        val names = listOf("aa.gz", "bb.gz", "etag_aa", "etag_bb", "lastmod_bb", "enabled", "updatedAt", "aa.123.gz.tmp")
        assertEquals(listOf("bb.gz", "etag_bb", "lastmod_bb"), AdBlock.unused(names, setOf("aa")))
    }
}
