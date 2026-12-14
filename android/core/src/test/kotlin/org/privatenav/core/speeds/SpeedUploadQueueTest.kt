package org.privatenav.core.speeds

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.hub.HubException
import org.privatenav.core.hub.SpeedItem
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class SpeedUploadQueueTest {
    private val sent = mutableListOf<Pair<Long, SpeedItem>>()
    private var canSend = true
    private var fail = false
    private var attempts = 0

    private fun TestScope.queue(seed: Int = 1) = SpeedUploadQueue(
        backgroundScope, Random(seed), { testScheduler.currentTime }, { canSend },
    ) { item, server -> attempts++; servers += server; if (fail) throw HubException(HubException.Kind.UNREACHABLE); sent += testScheduler.currentTime to item }

    private val servers = mutableListOf<String?>()

    private fun done(
        odo: Double, at: Long = 0, way: Long = 1, entered: Double = odo - 200.0, server: String? = null,
        key: String? = "%016x".format(way),
    ) = CompletedSegment(SegmentId(way, 0), 40.0, entered, odo, at, server, key)

    @Test fun sendsTheSegmentKey() = runTest {
        val q = queue(); q.tripStarted(); q.onOdometer(1_000.0); q.onCompleted(done(odo = 1_000.0, way = 0xabc)); q.onOdometer(2_000.0)
        advanceTimeBy(400_000)
        assertEquals(listOf(SpeedItem("0000000000000abc", 40.0)), sent.map { it.second })
    }

    @Test fun segmentWithoutKeyIsNotSent() = runTest {
        // Only an old full server's tiles (no "k") give a segment without a key: nothing goes out for it.
        val q = queue(); q.tripStarted(); q.onOdometer(1_000.0); q.onCompleted(done(odo = 1_000.0, key = null)); q.onOdometer(2_000.0)
        advanceTimeBy(400_000); assertEquals(0, attempts); assertEquals(0, q.pendingCount)
    }

    @Test fun dropsSegmentEnteredInFirst500mEvenIfItEndsLater() = runTest {
        // Driven from 250 m to 520 m: part of it lies in the first 500 m of the trip.
        val q = queue(); q.tripStarted(); q.onCompleted(done(odo = 520.0, entered = 250.0)); q.onOdometer(5_000.0)
        advanceTimeBy(400_000); assertEquals(0, sent.size); assertEquals(0, attempts)
    }

    @Test fun sendsToTheServerThatCoveredTheSegment() = runTest {
        val q = queue(); q.onOdometer(100_000.0); q.onCompleted(done(odo = 1_000.0, server = "https://a.example"))
        advanceTimeBy(301_000)
        assertEquals(listOf<String?>("https://a.example"), servers)
    }

    @Test fun dropsFirst500m() = runTest {
        val q = queue(); q.tripStarted(); q.onCompleted(done(odo = 400.0)); q.onOdometer(5_000.0)
        advanceTimeBy(400_000); assertEquals(0, sent.size); assertEquals(0, q.pendingCount)
    }

    @Test fun delayIsBetween30sAnd5min() = runTest {
        val q = queue(7); q.tripStarted(); q.onOdometer(100_000.0)
        repeat(50) { q.onCompleted(done(odo = 1_000.0, way = it.toLong())) }
        advanceTimeBy(301_000)
        assertEquals(50, sent.size)
        val delays = sent.map { it.first }
        assertTrue(delays.all { it in 30_000..300_000 })
        assertTrue(delays.min() < 60_000); assertTrue(delays.max() > 270_000)
    }

    @Test fun oneRequestPerItem() = runTest {
        val q = queue(); q.onOdometer(100_000.0)
        repeat(3) { q.onCompleted(done(odo = 1_000.0, way = it.toLong())) }
        advanceTimeBy(301_000)
        assertEquals(3, attempts); assertEquals(setOf(0L, 1L, 2L), sent.map { it.second.segment.toLong(16) }.toSet())
    }

    @Test fun holdsUntil500mDriven() = runTest {
        val q = queue(); q.onCompleted(done(odo = 1_000.0, at = 0)); q.onOdometer(1_200.0)
        advanceTimeBy(301_000); assertEquals(0, sent.size)
        q.onOdometer(1_500.0); runCurrent(); assertEquals(1, sent.size)
    }

    @Test fun tripEndDropsLast500m() = runTest {
        val q = queue(); q.onCompleted(done(odo = 5_000.0)); q.onOdometer(5_300.0); q.tripEnded()
        q.onOdometer(9_000.0)
        advanceTimeBy(600_000); assertEquals(0, sent.size); assertEquals(0, q.pendingCount)
    }

    @Test fun respectsSharingSwitch() = runTest {
        canSend = false
        val q = queue(); q.onOdometer(100_000.0); q.onCompleted(done(odo = 1_000.0))
        advanceTimeBy(301_000); assertEquals(0, sent.size); assertEquals(0, q.pendingCount)
    }

    @Test fun dropsAfter15Minutes() = runTest {
        val q = queue(); q.onCompleted(done(odo = 1_000.0)); q.onOdometer(1_100.0)
        advanceTimeBy(16 * 60_000L); assertEquals(0, q.pendingCount)
        q.onOdometer(5_000.0); runCurrent(); assertEquals(0, sent.size)
    }

    @Test fun sendFailureDropsItem() = runTest {
        fail = true
        val q = queue(); q.onOdometer(100_000.0); q.onCompleted(done(odo = 1_000.0))
        advanceTimeBy(301_000); assertEquals(1, attempts); assertEquals(0, q.pendingCount)
        advanceTimeBy(600_000); assertEquals(1, attempts)
    }
}
