package dev.cm4ker.meshnet.app.ui.screens

import dev.cm4ker.meshnet.app.model.NeighbourRecord
import dev.cm4ker.meshnet.app.model.NodeNeighboursMeta

internal data class NeighbourSnapshot(val rows: List<NeighbourRecord>, val meta: NodeNeighboursMeta?) {
    val prefixes get() = rows.map { it.prefixHex.lowercase() }.toSet()
    val complete get() = meta != null && prefixes.size == meta.total && rows.size == meta.total
}

internal data class NeighbourSearchResult(
    val heard: Int,
    val fresh: Set<String>?,
    val gone: Int?,
    val atMs: Long
)

/** Read newest first. A full page of recent entries can hide more recent neighbours.
 * An older row ends the search. Manual pagination stays available for the rest.
 * "New" needs a whole baseline: unseen rows on an old page aren't necessarily new.
 */
internal suspend fun readNeighbourSearch(
    prior: NeighbourSnapshot,
    calledAtMs: Long,
    reset: Boolean,
    request: suspend (offset: Int) -> NeighbourSnapshot?
): NeighbourSearchResult? {
    var offset = 0
    var lastAt = prior.meta?.atMs ?: 0L
    val recent = mutableSetOf<String>()
    while (true) {
        val page = request(offset) ?: return null
        val meta = page.meta ?: return null
        if (meta.atMs <= lastAt || meta.order != 0 || meta.atMs < calledAtMs) return null
        if (page.rows.size > meta.total || page.rows.size < offset || (meta.total > offset && page.rows.size == offset)) return null
        lastAt = meta.atMs
        val since = (meta.atMs - calledAtMs + 999L) / 1000L + 3L
        val added = page.rows.drop(offset)
        val replies = added.filter { it.heardSecsAgo <= since }
        recent.addAll(replies.map { it.prefixHex.lowercase() })
        if (reset) {
            val gone = if (prior.complete && page.complete) (prior.prefixes - page.prefixes).size else null
            return NeighbourSearchResult(meta.total, null, gone, lastAt)
        }
        if (added.size != replies.size || page.rows.size >= meta.total) {
            val fresh = if (prior.complete) recent - prior.prefixes else null
            return NeighbourSearchResult(recent.size, fresh, null, lastAt)
        }
        offset = page.rows.size
    }
}
