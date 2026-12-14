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
    private var failKind: HubException.Kind? = null
    private var attempts = 0

    private val v2Hubs = mutableSetOf<String>()

    private fun TestScope.queue(seed: Int = 1) = SpeedUploadQueue(
        backgroundScope, Random(seed), { testScheduler.currentTime }, { canSend },
        takesKeys = { it in v2Hubs },
    ) { item, server -> attempts++; servers += server; if (fail) throw HubException(HubException.Kind.UNREACHABLE); failKind?.let { throw HubException(it) }; sent += testScheduler.currentTime to item }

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

    /** Drives [n] segments of one trip, each passed 1 km apart, and lets every item fall due. */
    private fun TestScope.drive(q: SpeedUploadQueue, n: Int, from: Double = 1_000.0, server: String? = "https://old.example") {
        repeat(n) { i ->
            val odo = from + i * 1_000.0
            q.onOdometer(odo)
            q.onCompleted(done(odo = odo, at = testScheduler.currentTime, way = 10L + i, server = server))
            q.onOdometer(odo + 600.0)
            advanceTimeBy(301_000)
        }
    }

    @Test fun firstRejectionStopsTrip() = runTest {
        // A v1 hub answers a key item with 400 (spec §10): nothing more is sent to it this trip.
        failKind = HubException.Kind.REJECTED
        val q = queue(); q.tripStarted()
        drive(q, 4)
        assertEquals(1, attempts)
        assertTrue(q.stoppedForTrip("https://old.example"))
        assertEquals(0, q.pendingCount)
        // Another hub on the same trip is not affected.
        failKind = null
        drive(q, 1, from = 10_000.0, server = "https://new.example")
        assertEquals(2, attempts)
        assertEquals(1, sent.size)
    }

    @Test fun newTripResumes() = runTest {
        failKind = HubException.Kind.REJECTED
        val q = queue(); q.tripStarted()
        drive(q, 2)
        assertEquals(1, attempts)
        failKind = null
        q.tripStarted()
        assertTrue(!q.stoppedForTrip("https://old.example"))
        drive(q, 2)
        assertEquals(3, attempts)
        assertEquals(2, sent.size)
    }

    @Test fun rateLimitDoesNotStop() = runTest {
        // 429 and an unreachable hub drop that one item only.
        for (kind in listOf(HubException.Kind.RATE_LIMITED, HubException.Kind.UNREACHABLE, HubException.Kind.BAD_RESPONSE)) {
            failKind = kind
            attempts = 0
            val q = queue(); q.tripStarted()
            drive(q, 3)
            assertEquals(kind.name, 3, attempts)
            assertTrue(kind.name, !q.stoppedForTrip("https://old.example"))
        }
    }

    @Test fun v2UnknownSegmentDropsOneItem() = runTest {
        // A v2 hub (features.speeds) refuses a key it doesn't know (400 "unknown segment"): only that item is dropped.
        v2Hubs += "https://old.example"
        failKind = HubException.Kind.REJECTED
        val q = queue(); q.tripStarted()
        drive(q, 3)
        assertEquals(3, attempts)
        assertTrue(!q.stoppedForTrip("https://old.example"))
        failKind = null
        drive(q, 2, from = 10_000.0)
        assertEquals(5, attempts)
        assertEquals(2, sent.size)
    }

    @Test fun v2SpeedRejectedDropsOneItem() = runTest {
        // 400 "speed rejected" (above the road-class cap) from a v2 hub: the next item still goes.
        v2Hubs += "https://old.example"
        val q = queue(); q.tripStarted()
        failKind = HubException.Kind.REJECTED
        drive(q, 1)
        failKind = null
        drive(q, 1, from = 5_000.0)
        assertEquals(2, attempts)
        assertEquals(1, sent.size)
        assertEquals(0, q.pendingCount)
    }

    @Test fun v1HubStopsOnEitherRefusal() = runTest {
        // A hub without features.speeds (v1) is stopped for the trip by its first 400, whatever the reason.
        failKind = HubException.Kind.REJECTED
        val q = queue(); q.tripStarted()
        drive(q, 3)
        assertEquals(1, attempts)
        assertTrue(q.stoppedForTrip("https://old.example"))
    }

    @Test fun itemThatFinishesAtOnceLeavesNoBookkeeping() = runTest {
        // On an immediate dispatcher a due item can finish inside launch; nothing may stay tracked for it.
        val q = SpeedUploadQueue(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), Random(1),
            { 1_000_000L }, { true },
        ) { item, _ -> sent += 0L to item }
        q.onOdometer(10_000.0)
        q.onCompleted(done(odo = 1_000.0, at = 1_000_000L - 400_000L))
        assertEquals(1, sent.size)
        assertEquals(0, q.trackedJobs)
    }
}
