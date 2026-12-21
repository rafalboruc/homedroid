package dev.homedroid

/**
 * Bounded event history derived only from kernel interface counters; the API persists events in app-private preferences.
 *
 * It deliberately records interface presence/counter discontinuities, not guessed WAN,
 * SIM, modem, client or routing events. Counter values are cumulative kernel observations.
 */
internal class RouterTrafficHistoryCore(
    private val maxEvents: Int = 100,
) {
    data class Counter(
        val name: String,
        val rxBytes: Long?,
        val txBytes: Long?,
    ) {
        init {
            require(name.isNotBlank())
            require(rxBytes == null || rxBytes >= 0L)
            require(txBytes == null || txBytes >= 0L)
        }
    }

    data class Rate(
        val name: String,
        val rxBytesPerSecond: Double?,
        val txBytesPerSecond: Double?,
    )

    data class Event(
        val id: Long,
        val observedAtEpochMs: Long,
        val type: String,
        val interfaceName: String?,
        val message: String,
    )

    data class Snapshot(
        val rates: List<Rate>,
        val events: List<Event>,
    )

    private var previousAtEpochMs: Long? = null
    private var previous = emptyMap<String, Counter>()
    private val history = ArrayDeque<Event>()
    private var nextEventId = 1L

    init {
        require(maxEvents in 1..1000)
    }

    @Synchronized
    fun observe(nowEpochMs: Long, counters: List<Counter>): Snapshot {
        require(nowEpochMs >= 0L)
        val current = counters.distinctBy { it.name }.associateBy { it.name }
        val previousAt = previousAtEpochMs
        val elapsedMs = previousAt?.let { nowEpochMs - it }?.takeIf { it > 0L }

        if (previousAt == null) {
            addEvent(nowEpochMs, "MONITOR_BASELINE", null, "Traffic monitor baseline established.")
        } else {
            (current.keys - previous.keys).sorted().forEach { name ->
                addEvent(nowEpochMs, "INTERFACE_ADDED", name, "Network interface became visible.")
            }
            (previous.keys - current.keys).sorted().forEach { name ->
                addEvent(nowEpochMs, "INTERFACE_REMOVED", name, "Network interface is no longer visible.")
            }
        }

        val rates = current.values.sortedBy { it.name }.map { item ->
            val old = previous[item.name]
            val rx = rate(old?.rxBytes, item.rxBytes, elapsedMs)
            val tx = rate(old?.txBytes, item.txBytes, elapsedMs)
            if (old != null && elapsedMs != null &&
                ((old.rxBytes != null && item.rxBytes != null && item.rxBytes < old.rxBytes) ||
                 (old.txBytes != null && item.txBytes != null && item.txBytes < old.txBytes))
            ) {
                addEvent(nowEpochMs, "COUNTER_RESET", item.name, "Interface byte counter decreased or reset.")
            }
            Rate(item.name, rx, tx)
        }

        previous = current
        previousAtEpochMs = nowEpochMs
        return Snapshot(rates, history.toList().asReversed())
    }

    @Synchronized
    fun restore(events: List<Event>) {
        history.clear()
        // Preferences can be truncated or contain an older schema after an interrupted write
        // or app upgrade. Ignore malformed entries instead of taking down the Router API.
        events.asSequence()
            .filter { event ->
                event.id > 0L && event.id < Long.MAX_VALUE &&
                    event.observedAtEpochMs >= 0L &&
                    event.type.isNotBlank() && event.message.isNotBlank()
            }
            .distinctBy { it.id }
            .sortedBy { it.id }
            .toList()
            .takeLast(maxEvents)
            .forEach(history::addLast)
        nextEventId = (history.lastOrNull()?.id ?: 0L) + 1L
    }

    @Synchronized
    fun events(limit: Int = 50): List<Event> {
        require(limit in 1..maxEvents)
        return history.toList().asReversed().take(limit)
    }

    private fun rate(before: Long?, after: Long?, elapsedMs: Long?): Double? {
        if (before == null || after == null || elapsedMs == null || after < before) return null
        return (after - before).toDouble() * 1000.0 / elapsedMs.toDouble()
    }

    private fun addEvent(now: Long, type: String, name: String?, message: String) {
        history.addLast(Event(nextEventId++, now, type, name, message))
        while (history.size > maxEvents) history.removeFirst()
    }
}
