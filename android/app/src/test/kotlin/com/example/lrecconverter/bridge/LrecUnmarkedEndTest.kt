package com.example.lrecconverter.bridge

import org.junit.Assert.assertEquals
import org.junit.Test

class LrecUnmarkedEndTest {

    private val originMs = 1_000_000L
    private val fourHoursMs = 4L * 60L * 60L * 1000L
    private val fourHoursUs = fourHoursMs * 1000L
    private val twoSecondsUs = 2_000_000L

    @Test
    fun `unmarked media end extends by 2 seconds when audio enabled and media reaches container end`() {
        val measuredEndUs = 10_000_000L
        val lastTsMs = originMs + 10_000L // 10s == measuredEndUs

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = true,
            latestPacketIsMedia = true,
        )

        assertEquals(measuredEndUs + twoSecondsUs, result)
    }

    @Test
    fun `terminal packet at end does not extend when media reaches container end`() {
        val measuredEndUs = 10_000_000L
        val lastTsMs = originMs + 10_000L

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = true,
            latestPacketIsMedia = false,
        )

        assertEquals(measuredEndUs, result)
    }

    @Test
    fun `default latestPacketIsMedia is false and preserves existing behavior`() {
        val measuredEndUs = 10_000_000L
        val lastTsMs = originMs + 10_000L

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = true,
        )

        assertEquals(measuredEndUs, result)
    }

    @Test
    fun `video only without audio does not extend unmarked media end`() {
        val measuredEndUs = 10_000_000L
        val lastTsMs = originMs + 10_000L

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = false,
            latestPacketIsMedia = true,
        )

        assertEquals(measuredEndUs, result)
    }

    @Test
    fun `null or invalid container timestamp returns measuredMediaEndUs even with latestPacketIsMedia`() {
        val measuredEndUs = 10_000_000L

        assertEquals(
            measuredEndUs,
            LrecMp4EndTime.computeEndPtsUs(
                measuredMediaEndUs = measuredEndUs,
                lastAbsolutePacketTimestampMs = null,
                originMs = originMs,
                includeAudio = true,
                latestPacketIsMedia = true,
            ),
        )

        assertEquals(
            measuredEndUs,
            LrecMp4EndTime.computeEndPtsUs(
                measuredMediaEndUs = measuredEndUs,
                lastAbsolutePacketTimestampMs = originMs - 1L,
                originMs = originMs,
                includeAudio = true,
                latestPacketIsMedia = true,
            ),
        )
    }

    @Test
    fun `positive container gap preserves existing 240ms audio nominal hold`() {
        val measuredEndUs = 10_000_000L
        val lastTsMs = originMs + 11_000L // containerEndUs = 11s > 10s

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = true,
            latestPacketIsMedia = true,
        )

        assertEquals(11_240_000L, result)
    }

    @Test
    fun `positive container gap without audio extends to containerEndUs within 10 minute cap`() {
        val measuredEndUs = 10_000_000L
        val lastTsMs = originMs + 15_000L // 15s

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = false,
            latestPacketIsMedia = false,
        )

        assertEquals(15_000_000L, result)
    }

    @Test
    fun `unmarked media end hold is capped at 4 hours`() {
        val measuredEndUs = fourHoursUs - 500_000L
        val lastTsMs = originMs + fourHoursMs - 500L

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = true,
            latestPacketIsMedia = true,
        )

        assertEquals(fourHoursUs, result)
    }

    @Test
    fun `actual media beyond 4 hours is never shortened`() {
        val measuredEndUs = fourHoursUs + 5_000_000L
        val lastTsMs = originMs + fourHoursMs

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = true,
            latestPacketIsMedia = true,
        )

        assertEquals(measuredEndUs, result)
    }

    @Test
    fun `near Long MAX_VALUE does not overflow`() {
        val measuredEndUs = Long.MAX_VALUE - 100L
        val lastTsMs = originMs + 10_000L

        val result = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = measuredEndUs,
            lastAbsolutePacketTimestampMs = lastTsMs,
            originMs = originMs,
            includeAudio = true,
            latestPacketIsMedia = true,
        )

        assertEquals(measuredEndUs, result)
    }
}

