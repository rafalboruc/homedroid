package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterTrafficHistoryCoreTest {
    @Test fun firstSampleEstablishesBaselineWithoutInventingRates() {
        val monitor = RouterTrafficHistoryCore()
        val snapshot = monitor.observe(1_000L, listOf(RouterTrafficHistoryCore.Counter("wlan0", 100L, 200L)))
        assertNull(snapshot.rates.single().rxBytesPerSecond)
        assertNull(snapshot.rates.single().txBytesPerSecond)
        assertEquals("MONITOR_BASELINE", snapshot.events.first().type)
    }

    @Test fun calculatesPerInterfaceByteRatesFromMonotonicCounters() {
        val monitor = RouterTrafficHistoryCore()
        monitor.observe(1_000L, listOf(RouterTrafficHistoryCore.Counter("wlan0", 1_000L, 2_000L)))
        val snapshot = monitor.observe(3_000L, listOf(RouterTrafficHistoryCore.Counter("wlan0", 5_000L, 8_000L)))
        assertEquals(2_000.0, snapshot.rates.single().rxBytesPerSecond!!, 0.001)
        assertEquals(3_000.0, snapshot.rates.single().txBytesPerSecond!!, 0.001)
    }

    @Test fun reportsInterfaceAppearanceAndRemovalWithoutGuessingItsRole() {
        val monitor = RouterTrafficHistoryCore()
        monitor.observe(1_000L, listOf(RouterTrafficHistoryCore.Counter("wlan0", 0L, 0L)))
        val appeared = monitor.observe(2_000L, listOf(
            RouterTrafficHistoryCore.Counter("wlan0", 10L, 10L),
            RouterTrafficHistoryCore.Counter("rmnet0", 20L, 30L),
        ))
        assertTrue(appeared.events.any { it.type == "INTERFACE_ADDED" && it.interfaceName == "rmnet0" })
        val removed = monitor.observe(3_000L, emptyList())
        assertTrue(removed.events.any { it.type == "INTERFACE_REMOVED" && it.interfaceName == "wlan0" })
        assertTrue(removed.events.any { it.type == "INTERFACE_REMOVED" && it.interfaceName == "rmnet0" })
    }

    @Test fun counterResetProducesNoNegativeRateAndAnEvent() {
        val monitor = RouterTrafficHistoryCore()
        monitor.observe(1_000L, listOf(RouterTrafficHistoryCore.Counter("rmnet0", 900L, 800L)))
        val snapshot = monitor.observe(2_000L, listOf(RouterTrafficHistoryCore.Counter("rmnet0", 10L, 20L)))
        assertNull(snapshot.rates.single().rxBytesPerSecond)
        assertNull(snapshot.rates.single().txBytesPerSecond)
        assertTrue(snapshot.events.any { it.type == "COUNTER_RESET" && it.interfaceName == "rmnet0" })
    }

    @Test fun restoredHistoryKeepsEventIdsMonotonic() {
        val first = RouterTrafficHistoryCore()
        first.observe(1L, emptyList())
        first.observe(2L, listOf(RouterTrafficHistoryCore.Counter("wlan0", 0L, 0L)))
        val saved = first.events(100)
        val restored = RouterTrafficHistoryCore()
        restored.restore(saved)
        restored.observe(3L, listOf(
            RouterTrafficHistoryCore.Counter("wlan0", 1L, 1L),
            RouterTrafficHistoryCore.Counter("rmnet0", 0L, 0L),
        ))
        assertTrue(restored.events(100).any { it.id > saved.maxOf { event -> event.id } })
    }


    @Test fun restoreSkipsMalformedPersistedEventsInsteadOfFailingTheRouterApi() {
        val monitor = RouterTrafficHistoryCore()
        monitor.restore(listOf(
            RouterTrafficHistoryCore.Event(1L, 10L, "VALID", "wlan0", "valid event"),
            RouterTrafficHistoryCore.Event(0L, 11L, "INVALID_ID", null, "bad id"),
            RouterTrafficHistoryCore.Event(2L, -1L, "INVALID_TIME", null, "bad time"),
            RouterTrafficHistoryCore.Event(3L, 12L, " ", null, "blank type"),
            RouterTrafficHistoryCore.Event(4L, 13L, "INVALID_MESSAGE", null, " "),
            RouterTrafficHistoryCore.Event(1L, 14L, "DUPLICATE", null, "duplicate id"),
        ))
        assertEquals(1, monitor.events(10).size)
        assertEquals("VALID", monitor.events(10).single().type)
        monitor.observe(20L, emptyList())
        assertTrue(monitor.events(10).any { it.id == 2L })
    }

    @Test fun eventHistoryIsNewestFirstAndBounded() {
        val monitor = RouterTrafficHistoryCore(maxEvents = 3)
        monitor.observe(1L, emptyList())
        monitor.observe(2L, listOf(RouterTrafficHistoryCore.Counter("a", 0L, 0L)))
        monitor.observe(3L, listOf(
            RouterTrafficHistoryCore.Counter("a", 0L, 0L),
            RouterTrafficHistoryCore.Counter("b", 0L, 0L),
        ))
        monitor.observe(4L, emptyList())
        val events = monitor.events(3)
        assertEquals(3, events.size)
        assertTrue(events.zipWithNext().all { (newer, older) -> newer.id > older.id })
    }
}
