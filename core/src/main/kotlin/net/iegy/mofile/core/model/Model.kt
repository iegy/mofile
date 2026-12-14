package net.iegy.mofile.core.model

/** Kind of storage source. Display names are never identities. */
enum class SourceKind { SAF_TREE, LOCAL_FS }

enum class AccessState { GRANTED, REVOKED, UNAVAILABLE }

/**
 * Identity of a node: the source it belongs to plus an opaque id
 * (a SAF document id, or an absolute path for LOCAL_FS). The id may change
 * after rename/move; callers must take the new ref returned by the backend.
 */
data class NodeRef(val sourceId: String, val id: String) {
    fun key(): String = "$sourceId|$id"

    companion object {
        fun fromKey(key: String): NodeRef? {
            val i = key.indexOf('|')
            if (i <= 0 || i == key.length - 1) return null
            return NodeRef(key.substring(0, i), key.substring(i + 1))
        }
    }
}

data class Capabilities(
    val canRead: Boolean = true,
    val canWrite: Boolean = false,
    val canDelete: Boolean = false,
    val canRename: Boolean = false,
    val canMove: Boolean = false,
    val canCreateChild: Boolean = false,
)

data class Entry(
    val ref: NodeRef,
    val parent: NodeRef?,
    val name: String,
    val isDirectory: Boolean,
    val mime: String?,
    /** null when the provider does not report a size. Never shown as 0. */
    val size: Long?,
    /** epoch millis, null when unknown */
    val modified: Long?,
    val caps: Capabilities,
) {
    val hidden: Boolean get() = name.startsWith(".")
}

data class Source(
    val id: String,
    val kind: SourceKind,
    val label: String,
    /** tree uri for SAF, absolute root path for LOCAL_FS */
    val grant: String,
    val rootId: String,
    val accessState: AccessState,
    val lastChecked: Long,
) {
    val rootRef: NodeRef get() = NodeRef(id, rootId)
}
