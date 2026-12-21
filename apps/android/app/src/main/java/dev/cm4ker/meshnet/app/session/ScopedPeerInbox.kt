package dev.cm4ker.meshnet.app.session

import dev.cm4ker.meshnet.app.miniapps.miniAppRadioKey
import dev.cm4ker.meshnet.app.model.PeerDataDelivery
import dev.cm4ker.meshnet.app.model.PeerDataPacket
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

data class ScopedPeerDataPacket(
    val radioKey: String,
    val packet: PeerDataPacket,
    val snapshot: SessionSnapshot
)

data class ScopedPeerDataDelivery(
    val radioKey: String,
    val delivery: PeerDataDelivery
)

/**
 * One consumer per process, started after the primary session. A bounded
 * channel holds early events and suspends the slot forwarder on a full queue.
 * The radio worker has its own queue and overflow handling.
 */
internal class ScopedPeerInbox {
    private val incoming = Channel<ScopedPeerDataPacket>(capacity = 64)
    val packets = incoming.receiveAsFlow()

    private val receipts = Channel<ScopedPeerDataDelivery>(capacity = 64)
    val deliveries = receipts.receiveAsFlow()

    suspend fun packet(packet: PeerDataPacket, snapshot: SessionSnapshot) {
        // A reconnect may have replaced or cleared the snapshot since RX.
        // The runtime defers packets if that snapshot no longer matches.
        val key = miniAppRadioKey(packet.radioKey) ?: return
        incoming.send(ScopedPeerDataPacket(key, packet, snapshot))
    }

    suspend fun delivery(delivery: PeerDataDelivery) {
        val key = miniAppRadioKey(delivery.radioKey) ?: return
        receipts.send(ScopedPeerDataDelivery(key, delivery))
    }
}
