package net.iegy.mofile.core.ops

enum class OpKind { COPY, MOVE, TRASH, DELETE_PERMANENT, RESTORE, ZIP, UNZIP, RENAME_BATCH }

enum class ConflictPolicy { KEEP_BOTH, SKIP, ASK, REPLACE }

/** Per-item state machine (spec §5). */
enum class ItemState(val terminal: Boolean) {
    QUEUED(false), PREFLIGHT(false), RUNNING(false), VERIFYING(false), COMMITTING(false),
    SOURCE_DELETE_PENDING(false),
    WAITING_FOR_USER(false), INTERRUPTED(false),
    DONE(true), SKIPPED(true), CANCELLED(true), FAILED(true), COPIED_SOURCE_REMAINS(true);
}

enum class BatchOutcome { RUNNING, DONE, PARTIAL, FAILED, CANCELLED, WAITING_FOR_USER, INTERRUPTED, EMPTY }

object StateMachine {
    private val allowed: Map<ItemState, Set<ItemState>> = mapOf(
        ItemState.QUEUED to setOf(ItemState.PREFLIGHT, ItemState.CANCELLED, ItemState.INTERRUPTED),
        ItemState.PREFLIGHT to setOf(ItemState.RUNNING, ItemState.WAITING_FOR_USER, ItemState.SKIPPED, ItemState.FAILED, ItemState.CANCELLED, ItemState.INTERRUPTED),
        ItemState.WAITING_FOR_USER to setOf(ItemState.PREFLIGHT, ItemState.SKIPPED, ItemState.CANCELLED),
        ItemState.RUNNING to setOf(ItemState.VERIFYING, ItemState.FAILED, ItemState.CANCELLED, ItemState.INTERRUPTED),
        ItemState.VERIFYING to setOf(ItemState.COMMITTING, ItemState.FAILED, ItemState.INTERRUPTED, ItemState.CANCELLED),
        ItemState.COMMITTING to setOf(ItemState.DONE, ItemState.SOURCE_DELETE_PENDING, ItemState.FAILED, ItemState.INTERRUPTED),
        ItemState.SOURCE_DELETE_PENDING to setOf(ItemState.DONE, ItemState.COPIED_SOURCE_REMAINS, ItemState.INTERRUPTED),
        ItemState.INTERRUPTED to setOf(ItemState.QUEUED, ItemState.COPIED_SOURCE_REMAINS, ItemState.DONE, ItemState.FAILED, ItemState.CANCELLED),
        // Retry of failed/cancelled items re-queues them; DONE is never re-run.
        ItemState.FAILED to setOf(ItemState.QUEUED),
        ItemState.CANCELLED to setOf(ItemState.QUEUED),
        ItemState.SKIPPED to emptySet(),
        ItemState.DONE to emptySet(),
        ItemState.COPIED_SOURCE_REMAINS to emptySet(),
    )

    fun canMove(from: ItemState, to: ItemState): Boolean = to in (allowed[from] ?: emptySet())

    fun require(from: ItemState, to: ItemState): ItemState {
        check(canMove(from, to)) { "Illegal transition $from -> $to" }
        return to
    }

    /** Batch result is derived from item results; PARTIAL when results differ. */
    fun outcome(states: Collection<ItemState>): BatchOutcome {
        if (states.isEmpty()) return BatchOutcome.EMPTY
        if (states.any { it == ItemState.WAITING_FOR_USER }) return BatchOutcome.WAITING_FOR_USER
        if (states.any { !it.terminal && it != ItemState.INTERRUPTED }) return BatchOutcome.RUNNING
        if (states.any { it == ItemState.INTERRUPTED }) return BatchOutcome.INTERRUPTED
        val ok = states.count { it == ItemState.DONE || it == ItemState.SKIPPED }
        return when {
            ok == states.size -> BatchOutcome.DONE
            states.all { it == ItemState.CANCELLED } -> BatchOutcome.CANCELLED
            states.all { it == ItemState.FAILED } -> BatchOutcome.FAILED
            else -> BatchOutcome.PARTIAL
        }
    }

    /**
     * Reconciliation after process death (T08). The engine re-checks reality and passes what it saw.
     * Never repeats a pending source delete blindly.
     */
    fun reconcile(state: ItemState, isMove: Boolean, destinationVerified: Boolean, sourceStillPresent: Boolean): ItemState = when (state) {
        ItemState.QUEUED, ItemState.PREFLIGHT, ItemState.RUNNING, ItemState.VERIFYING -> ItemState.QUEUED
        ItemState.COMMITTING -> when {
            !destinationVerified -> ItemState.QUEUED
            isMove -> ItemState.COPIED_SOURCE_REMAINS
            else -> ItemState.DONE
        }
        ItemState.SOURCE_DELETE_PENDING -> when {
            !sourceStillPresent && destinationVerified -> ItemState.DONE
            else -> ItemState.COPIED_SOURCE_REMAINS
        }
        else -> state
    }
}

/** Pure safety rules used by preflight (T04). */
object Preflight {
    /**
     * Destination must not be the source itself or inside it. [destAncestors] is the chain from the destination
     * up to the root (destination first). Returns null = safe, true = unsafe, and when ancestry is unknown
     * the caller must treat it as unsafe for folders.
     */
    fun isInsideSelf(sourceKey: String, destAncestors: List<String>?): Boolean? {
        if (destAncestors == null) return null
        return sourceKey in destAncestors
    }

    fun spaceOk(required: Long?, free: Long?): Boolean? {
        if (required == null || free == null) return null
        return free >= required
    }
}
