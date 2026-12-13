package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.model.NeighbourRecord
import dev.cm4ker.meshnet.app.model.NodeNeighboursMeta
import dev.cm4ker.meshnet.app.ui.screens.NeighbourSnapshot
import dev.cm4ker.meshnet.app.ui.screens.readNeighbourSearch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NeighbourSearchTest {
    private val now = 100_000L
    private fun page(
        ids: List<Int>,
        total: Int,
        recent: Int = 0,
        at: Long = now + 7_000,
        order: Int = 0
    ) = NeighbourSnapshot(
        ids.mapIndexed { i, n -> NeighbourRecord(n.toString(), if (i < recent) 2L else 900L, 3.0) },
        NodeNeighboursMeta(total, order, at)
    )
    private val partial = page((1..10).toList(), 16, at = now - 1_000)
    private val complete = page((1..16).toList(), 16, at = now - 1_000)

    @Test fun rotatedPageDoesNotProveNewNeighbours() = runBlocking {
        val result = readNeighbourSearch(partial, now, false) {
            assertEquals(0, it)
            page((4..13).toList(), 16, 7)
        }!!
        assertEquals(7, result.heard)
        assertNull(result.fresh)
    }

    @Test fun firstSearchAndOldRowsAreNotProofOfNewReplies() = runBlocking {
        val result = readNeighbourSearch(NeighbourSnapshot(emptyList(), null), now, false) {
            page((1..10).toList(), 16)
        }!!
        assertEquals(0, result.heard)
        assertNull(result.fresh)
    }

    @Test fun rejectExpiredMissingMismatchedOrStuckPage() = runBlocking {
        assertNull(readNeighbourSearch(partial, now, false) { partial })
        assertNull(readNeighbourSearch(partial, now, false) { null })
        assertNull(readNeighbourSearch(partial, now, false) { page(listOf(1), 1, order = 2) })
        assertNull(readNeighbourSearch(partial, now, false) { page(emptyList(), 10) })
    }

    @Test fun countsAcrossAllFivePagesWithoutRepeatingDiscovery() = runBlocking {
        val offsets = mutableListOf<Int>()
        val result = readNeighbourSearch(complete, now, false) {
            offsets += it
            page((1..it + 10).toList(), 50, 50, now + 7_000 + it)
        }!!
        assertEquals(listOf(0, 10, 20, 30, 40), offsets)
        assertEquals(50, result.heard)
        assertEquals((17..50).map { it.toString() }.toSet(), result.fresh)
    }

    @Test fun resetUsesTotalAndOnlyReportsGoneForCompleteTables() = runBlocking {
        val short = readNeighbourSearch(complete, now, true) { page((1..10).toList(), 16) }!!
        assertEquals(16, short.heard)
        assertNull(short.gone)
        val whole = readNeighbourSearch(complete, now, true) { page((1..7).toList(), 7) }!!
        assertEquals(9, whole.gone)
    }

    @Test fun knownEmptyTableDiffersFromNoResponse() = runBlocking {
        val result = readNeighbourSearch(complete, now, false) { page(emptyList(), 0) }!!
        assertEquals(0, result.heard)
        assertEquals(emptySet<String>(), result.fresh)
    }

    @Test fun secondPageLostDoesNotCountTenAsComplete() = runBlocking {
        val result = readNeighbourSearch(complete, now, false) {
            if (it == 0) page((1..10).toList(), 16, 10) else null
        }
        assertNull(result)
    }
}
