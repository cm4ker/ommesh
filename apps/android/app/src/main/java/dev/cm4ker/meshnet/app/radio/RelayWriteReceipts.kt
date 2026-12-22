package dev.cm4ker.meshnet.app.radio

import dev.cm4ker.meshnet.core.Effect

/**
 * Single-threaded relay-worker adapter for the native mux effect contract (mux.rs::pump). A radio
 * command with a page receipt emits ToRadio, Written(id), Wait in that order.
 * A local inbox/peer operation emits its own Written(id) without that ToRadio.
 * Do not change the cross-platform FFI or treat enqueue as Android GATT completion.
 */
internal class RelayWriteReceipts(private val done: (Long, Boolean, String?) -> Unit) {
    private val pending = mutableMapOf<Long, Any>()

    fun register(id: Long) { pending[id] = Any() }

    fun failAll(reason: String) {
        val ids = pending.keys.toList()
        pending.clear()
        for (id in ids) done(id, false, reason)
    }

    private fun finish(id: Long, token: Any, ok: Boolean, reason: String?) {
        // Old callbacks may arrive after reconnect when a session has reused the ID.
        if (pending[id] !== token) return
        pending.remove(id)
        done(id, ok, reason)
    }

    fun dispatch(
        effects: List<Effect>,
        send: (ByteArray, (Boolean, String?) -> Unit) -> Unit,
        other: (Effect) -> Unit
    ) {
        var i = 0
        while (i < effects.size) {
            when (val effect = effects[i++]) {
                is Effect.ToRadio -> {
                    val write = effects.getOrNull(i) as? Effect.Written
                    if (write != null) i++
                    val token = write?.let { pending[it.write] }
                    send(effect.frame) { ok, why ->
                        if (write != null && token != null) finish(write.write, token, ok, why)
                    }
                }
                is Effect.Written -> pending[effect.write]?.let { finish(effect.write, it, true, null) }
                else -> other(effect)
            }
        }
    }
}
