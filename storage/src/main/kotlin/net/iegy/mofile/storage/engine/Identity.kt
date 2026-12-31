package net.iegy.mofile.storage.engine

import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind

/**
 * Best-effort physical identity so that a SAF document and a local path that point at the same file
 * are not treated as two different files (spec §4). Unknown mappings return null; callers must then
 * stay conservative (block destructive automation, refuse risky overlaps).
 */
object Identity {
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

    fun authorityOf(source: Source): String? = when (source.kind) {
        SourceKind.LOCAL_FS -> "local"
        SourceKind.SAF_TREE -> Regex("^content://([^/]+)/").find(source.grant)?.groupValues?.get(1)
    }

    fun physicalPath(source: Source, ref: NodeRef): String? = when (source.kind) {
        SourceKind.LOCAL_FS -> normalize(ref.id)
        SourceKind.SAF_TREE -> if (authorityOf(source) == EXTERNAL_STORAGE) externalDocToPath(ref.id) else null
    }

    fun externalDocToPath(docId: String): String? {
        val i = docId.indexOf(':')
        if (i <= 0) return null
        val volume = docId.substring(0, i)
        val rel = docId.substring(i + 1).trim('/')
        val base = when (volume) {
            "primary" -> "/storage/emulated/0"
            "home" -> "/storage/emulated/0/Documents"
            "raw" -> return normalize(rel.let { if (it.startsWith("/")) it else "/$it" })
            else -> if (Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$").matches(volume)) "/storage/$volume" else return null
        }
        return normalize(if (rel.isEmpty()) base else "$base/$rel")
    }

    fun normalize(path: String): String {
        var p = path.replace(Regex("/+"), "/").trimEnd('/')
        if (isWithin(p, "/sdcard")) p = "/storage/emulated/0" + p.removePrefix("/sdcard")
        if (isWithin(p, "/storage/self/primary")) p = "/storage/emulated/0" + p.removePrefix("/storage/self/primary")
        return p.ifEmpty { "/" }
    }

    /** True when [inner] equals [outer] or lies inside it. */
    fun isWithin(inner: String, outer: String): Boolean = inner == outer || inner.startsWith(outer.trimEnd('/') + "/")

    /**
     * For totals across places, prefer a whole volume over any tree already inside it.
     * Individual grants remain browsable and searchable. Never infer overlap from display names.
     */
    fun coverage(sources: List<Source>, only: String? = null): List<Source> {
        val active = sources.filter { it.accessState == AccessState.GRANTED && (only == null || it.id == only) }
        val roots = active.sortedBy { it.kind != SourceKind.LOCAL_FS }.distinctBy { identityKey(it, it.rootRef) }
        val paths = roots.associateWith { physicalPath(it, it.rootRef)?.lowercase() }
        return roots.filter { s ->
            val path = paths[s] ?: return@filter true
            paths.none { (other, parent) -> other != s && parent != null && isWithin(path, parent) }
        }
    }

    /** Stable key used for duplicate detection: physical path when known, else authority + id. */
    fun identityKey(source: Source, ref: NodeRef): String =
        physicalPath(source, ref)?.let { "path:${it.lowercase()}" } ?: "doc:${authorityOf(source)}|${ref.id}"
}
