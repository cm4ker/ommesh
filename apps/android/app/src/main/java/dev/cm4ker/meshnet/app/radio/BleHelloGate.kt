package dev.cm4ker.meshnet.app.radio

/** One NUS handshake on the main looper. Compare framework objects by identity, not MAC. */
internal class BleHelloGate<G : Any, D : Any> {
    private var owner: G? = null
    private var pending: D? = null
    private var connected = false
    private var subscribed = false
    private val earlyFrames = ArrayDeque<ByteArray>()
    var mtu: Int? = null
        private set
    // Keep the first rejection for the error UI even if a fresh GATT times out.
    var rejection: String? = null
        private set
    private var freshAttemptUsed = false

    fun reset(gatt: G? = null) {
        owner = gatt
        pending = null
        earlyFrames.clear()
        connected = false
        subscribed = false
        mtu = null
    }

    fun connect(gatt: G): Boolean {
        if (owner !== gatt || connected) return false
        connected = true
        return true
    }

    fun isConnected(gatt: G): Boolean = owner === gatt && connected

    fun onMtu(gatt: G, size: Int, success: Boolean, status: Int? = null) {
        // Android 14+ shares MTU on an ACL. A failed duplicate request is not a new MTU.
        if (owner !== gatt) return
        if (success) mtu = size
        if (mtu in MIN_MTU..517) {
            rejection = null
        } else if (rejection == null) {
            rejection = "MTU=$size, GATT=${status ?: "?"}"
        }
    }

    // One instance per transport. Replacing the GATT must not replenish the budget.
    fun takeRetry(): Boolean {
        if (freshAttemptUsed || subscribed) return false
        freshAttemptUsed = true
        return true
    }

    fun canWrite(gatt: G, length: Int): Boolean =
        canStart(gatt) && length in 1..((mtu ?: 0) - 3)

    fun canDiscover(gatt: G): Boolean =
        owner === gatt && connected && (mtu ?: 0) in MIN_MTU..517

    fun expectCccd(gatt: G, descriptor: D?, localEnabled: Boolean): Boolean {
        if (!canDiscover(gatt) || descriptor == null || !localEnabled || subscribed || pending != null) return false
        pending = descriptor
        return true
    }

    fun onCccd(gatt: G, descriptor: D, success: Boolean): Boolean {
        if (owner !== gatt || pending !== descriptor) return false
        pending = null
        subscribed = success
        if (!success) earlyFrames.clear()
        return true
    }

    // Local notification routing is already enabled while the CCCD write is pending.
    // Ignore unrelated frames. A full buffer aborts the handshake instead of hiding loss.
    fun holdEarlyFrame(gatt: G, frame: ByteArray): Boolean {
        if (owner !== gatt || pending == null) return true
        if (earlyFrames.size >= MAX_EARLY_FRAMES) return false
        earlyFrames.addLast(frame)
        return true
    }

    fun pollEarlyFrame(gatt: G): ByteArray? =
        if (canStart(gatt)) earlyFrames.removeFirstOrNull() else null

    fun canStart(gatt: G): Boolean = canDiscover(gatt) && subscribed

    companion object {
        // Single ATT notification: 3-byte header + max(SELF_INFO 58+31, DEVICE_INFO 82).
        const val MIN_MTU = 92
        private const val MAX_EARLY_FRAMES = 8
        // After a 250 ms reopen both S3 tests saw no new MTU callback.
        const val REOPEN_DELAY_MS = 1_800L
        const val MTU_SETTLE_MS = 350L
        const val LATE_MTU_MS = 500L
    }
}
