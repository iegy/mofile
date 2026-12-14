package net.iegy.mofile.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.rename.BatchRenamePlanner
import net.iegy.mofile.core.rename.RenameInput
import net.iegy.mofile.core.rename.RenamePattern
import net.iegy.mofile.core.rename.RenamePlan
import net.iegy.mofile.storage.engine.OperationEngine
import net.iegy.mofile.storage.repo.SourceRepository

data class RenameResult(val renamed: Int, val failed: Int, val rolledBack: Boolean)

/** Batch rename with preview. Swaps/cycles go through staging names and are rolled back on failure. */
class RenameTools(private val sources: SourceRepository, private val engine: OperationEngine) {

    /** null when the items are not all in one folder (batch rename works per folder). */
    suspend fun plan(entries: List<Entry>, pattern: RenamePattern, keepExtension: Boolean): RenamePlan? = withContext(Dispatchers.IO) {
        val parent = entries.firstOrNull()?.parent ?: return@withContext null
        if (entries.any { it.parent != parent }) return@withContext null
        val s = sources.get(parent.sourceId) ?: return@withContext null
        val siblings = (sources.backend(s).list(parent) as? StorageResult.Ok)?.value ?: return@withContext null
        val batch = entries.map { it.ref.key() }.toSet()
        BatchRenamePlanner.plan(
            inputs = entries.map { RenameInput(it.ref.key(), it.name, it.modified, it.isDirectory) },
            pattern = pattern,
            siblings = siblings.filter { it.ref.key() !in batch }.map { it.name }.toSet(),
            keepExtension = keepExtension,
            caseInsensitiveFs = true,
        )
    }

    suspend fun execute(plan: RenamePlan): RenameResult = engine.exclusive {
        if (!plan.executable) return@exclusive RenameResult(0, plan.problems, false)
        val current = HashMap<String, NodeRef>()
        val names = HashMap<String, String>()
        plan.items.forEach { NodeRef.fromKey(it.key)?.let { r -> current[it.key] = r; names[it.key] = it.oldName } }
        val first = current.values.firstOrNull() ?: return@exclusive RenameResult(0, 0, false)
        val s = sources.get(first.sourceId) ?: return@exclusive RenameResult(0, plan.changed, false)
        if (sources.checkAccess(s) != AccessState.GRANTED) return@exclusive RenameResult(0, plan.changed, false)
        val b = sources.backend(s)
        val done = ArrayList<Pair<String, String>>() // key, previous name
        for (step in plan.steps) {
            val ref = current[step.key] ?: continue
            when (val r = b.rename(ref, step.to)) {
                is StorageResult.Ok -> {
                    done += step.key to (names[step.key] ?: step.from)
                    current[step.key] = r.value.ref
                    names[step.key] = r.value.name
                }
                else -> {
                    if (plan.needsStaging) {
                        // Roll back in reverse so no item is left with a staging name.
                        for ((key, prev) in done.asReversed()) {
                            val cur = current[key] ?: continue
                            (b.rename(cur, prev) as? StorageResult.Ok)?.let { current[key] = it.value.ref; names[key] = it.value.name }
                        }
                        return@exclusive RenameResult(0, plan.changed, true)
                    }
                    return@exclusive RenameResult(done.size, plan.changed - done.size, false)
                }
            }
        }
        RenameResult(plan.changed, 0, false)
    }
}
