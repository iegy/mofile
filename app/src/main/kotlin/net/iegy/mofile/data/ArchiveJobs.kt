package net.iegy.mofile.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.storage.engine.ArchiveTools
import net.iegy.mofile.storage.engine.ZipOutcome
import net.iegy.mofile.storage.engine.ZipTools
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ZIP create/extract as app-level jobs: they keep running when the screen rotates or the person leaves the
 * folder (they used to run in the screen's own scope and were cancelled with it), report bytes as they go,
 * and can be cancelled from the progress bar. One archive job at a time; file writes still share the engine lane.
 */
class ArchiveJobs(private val scope: CoroutineScope, private val zip: ZipTools, private val tools: ArchiveTools) {
    enum class Kind { CREATE, EXTRACT }

    data class Job(
        val id: String,
        val kind: Kind,
        val name: String,
        val dest: NodeRef,
        val doneBytes: Long = 0,
        val totalBytes: Long? = null,
    )

    private val _current = MutableStateFlow<Job?>(null)
    val current: StateFlow<Job?> = _current
    private val cancelFlag = AtomicBoolean(false)

    val busy: Boolean get() = _current.value != null

    fun cancel() { cancelFlag.set(true) }

    private fun progress(): (Long) -> Unit {
        var last = 0L
        return { bytes ->
            val now = System.currentTimeMillis()
            if (now - last > 150) { last = now; _current.value = _current.value?.copy(doneBytes = bytes) }
        }
    }

    /** Returns false (and starts nothing) while another archive job runs. */
    fun create(refs: List<NodeRef>, dest: NodeRef, name: String, totalBytes: Long?, onDone: suspend (ZipOutcome) -> Unit): Boolean {
        synchronized(this) {
            if (_current.value != null) return false
            cancelFlag.set(false)
            _current.value = Job(UUID.randomUUID().toString(), Kind.CREATE, name, dest, totalBytes = totalBytes)
        }
        scope.launch {
            val r = try {
                zip.create(refs, dest, name, progress(), cancelled = { cancelFlag.get() })
            } finally {
                _current.value = null
            }
            onDone(r)
        }
        return true
    }

    fun extract(archive: Entry, selected: Set<String>?, dest: NodeRef, folderName: String, password: String? = null, onDone: suspend (ZipOutcome) -> Unit): Boolean {
        synchronized(this) {
            if (_current.value != null) return false
            cancelFlag.set(false)
            _current.value = Job(UUID.randomUUID().toString(), Kind.EXTRACT, archive.name, dest)
        }
        scope.launch {
            val r = try {
                tools.extract(archive, selected, dest, folderName, progress(), cancelled = { cancelFlag.get() }, password = password)
            } finally {
                _current.value = null
            }
            onDone(r)
        }
        return true
    }
}
