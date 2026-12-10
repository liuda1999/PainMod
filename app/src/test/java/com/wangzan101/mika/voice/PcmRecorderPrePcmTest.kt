package com.wangzan101.mika.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** T2.1 预缓冲切分的单测:流式注入按与实时读同块大小切块,尾块可短,内容不丢。 */
class PcmRecorderPrePcmTest {
    private val chunk = 800 // 50ms@16k,与 PcmRecorder 默认一致

    @Test fun emptyPreBufferNoChunks() {
        assertTrue(chunkPrePcm(ShortArray(0), chunk).isEmpty())
    }

    @Test fun exactMultipleChunks() {
        val pre = ShortArray(chunk * 2) { i -> (i % 3276).toShort() }
        val chunks = chunkPrePcm(pre, chunk)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.size == chunk })
        assertEquals("内容不丢", pre.toList(), chunks.flatMap { it.toList() })
    }

    @Test fun tailChunkShorter() {
        val pre = ShortArray(chunk + 137) { i -> (i and 0x7f).toShort() }
        val chunks = chunkPrePcm(pre, chunk)
        assertEquals(2, chunks.size)
        assertEquals(chunk, chunks[0].size)
        assertEquals(137, chunks[1].size)
        assertEquals("内容不丢", pre.toList(), chunks.flatMap { it.toList() })
    }

    @Test fun shorterThanOneChunkSinglePiece() {
        val pre = ShortArray(600) { 42 }
        val chunks = chunkPrePcm(pre, chunk)
        assertEquals(1, chunks.size)
        assertEquals(600, chunks[0].size)
    }
}
