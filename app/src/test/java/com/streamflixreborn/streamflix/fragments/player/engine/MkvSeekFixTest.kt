package com.streamflixreborn.streamflix.fragments.player.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class MkvSeekFixTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun seek(id: IntArray, position: Long) =
        bytes(0x4D, 0xBB, 0x8C, 0x53, 0xAB, 0x84, *id, 0x53, 0xAC, 0x84) +
            ByteArray(4) { k -> (position shr (8 * (3 - k))).toByte() }

    private val seekHeadId = intArrayOf(0x11, 0x4D, 0x9B, 0x74)
    private val cuesId = intArrayOf(0x1C, 0x53, 0xBB, 0x6B)

    private fun file(firstEntryId: IntArray, position: Long): ByteArray {
        val entry = seek(firstEntryId, position)
        val seekHead = bytes(*seekHeadId, 0x80 or entry.size) + entry
        return bytes(0x1A, 0x45, 0xDF, 0xA3, 0x80) +
            bytes(0x18, 0x53, 0x80, 0x67, 0x01, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF) +
            seekHead
    }

    @Test
    fun `a header pointing to a second seek head is rewritten to point at the index`() {
        val head = file(seekHeadId, 1_000_000L)
        val plan = assertNotNull(MkvSeekFix.plan(head)).let { MkvSeekFix.plan(head)!! }
        assertEquals(17L + 1_000_000L, plan.tailSeekHeadAt)
        val tailEntry = seek(cuesId, 999_000L)
        val tail = bytes(*seekHeadId, 0x80 or tailEntry.size) + tailEntry
        val patch = MkvSeekFix.patch(plan, tail)!!
        val copy = head.copyOf()
        patch.apply(0, copy, 0, copy.size)
        assertArrayEquals(file(cuesId, 999_000L), copy)
        // Applied across two reads, the result is the same.
        val split = head.copyOf()
        val a = split.copyOfRange(0, 30).also { patch.apply(0, it, 0, it.size) }
        val b = split.copyOfRange(30, split.size).also { patch.apply(30, it, 0, it.size) }
        assertArrayEquals(file(cuesId, 999_000L), a + b)
    }

    @Test
    fun `a header that already names the index is left alone`() {
        assertNull(MkvSeekFix.plan(file(cuesId, 5_000L)))
        assertNull(MkvSeekFix.plan(ByteArray(100)))
    }

    @Test
    fun `real hdhub file`() {
        val head = File("C:/sfwt/tmp/head.bin")
        val tail = File("C:/sfwt/tmp/tail2.bin")
        assumeTrue(head.exists() && tail.exists())
        val plan = MkvSeekFix.plan(head.readBytes())!!
        assertEquals(956_444_035L, plan.tailSeekHeadAt)
        assertNotNull(MkvSeekFix.patch(plan, tail.readBytes()))
    }
}
