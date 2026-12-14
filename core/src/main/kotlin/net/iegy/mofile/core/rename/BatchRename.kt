package net.iegy.mofile.core.rename

import net.iegy.mofile.core.naming.FileNames
import java.util.Locale

sealed interface RenamePattern {
    /** e.g. prefix "Project_", start 1, digits 3 -> Project_001.ext */
    data class Sequence(val prefix: String, val start: Int = 1, val digits: Int = 3, val suffix: String = "") : RenamePattern
    /** date of the file + counter, e.g. 2026-12-14_01.jpg */
    data class DateCounter(val pattern: String = "yyyy-MM-dd", val digits: Int = 2) : RenamePattern
    data class FindReplace(val find: String, val replace: String, val caseSensitive: Boolean = true) : RenamePattern
}

data class RenameInput(val key: String, val name: String, val modified: Long?, val isDirectory: Boolean)

enum class RenameStatus { OK, UNCHANGED, INVALID, DUPLICATE_TARGET, EXISTS_OUTSIDE_BATCH }

data class RenamePlanItem(val key: String, val oldName: String, val newName: String, val status: RenameStatus, val reason: String? = null)

data class RenameStep(val key: String, val from: String, val to: String)

data class RenamePlan(
    val items: List<RenamePlanItem>,
    /** Ordered steps. Cycles/swaps go through temporary names first. */
    val steps: List<RenameStep>,
    val needsStaging: Boolean,
) {
    val changed: Int get() = items.count { it.status == RenameStatus.OK }
    val problems: Int get() = items.count { it.status != RenameStatus.OK && it.status != RenameStatus.UNCHANGED }
    val executable: Boolean get() = problems == 0 && changed > 0
}

object BatchRenamePlanner {

    fun newName(p: RenamePattern, input: RenameInput, index: Int, keepExtension: Boolean, zone: java.time.ZoneId, dateCounters: MutableMap<String, Int>): String {
        val (base, ext) = if (input.isDirectory) input.name to null else FileNames.split(input.name)
        val extPart = if (keepExtension && ext != null) ".$ext" else ""
        return when (p) {
            is RenamePattern.Sequence -> p.prefix + (p.start + index).toString().padStart(p.digits, '0') + p.suffix + extPart
            is RenamePattern.DateCounter -> {
                val d = input.modified?.let {
                    java.time.Instant.ofEpochMilli(it).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern(p.pattern, Locale.ROOT))
                } ?: "unknown-date"
                val n = (dateCounters[d] ?: 0) + 1
                dateCounters[d] = n
                d + "_" + n.toString().padStart(p.digits, '0') + extPart
            }
            is RenamePattern.FindReplace -> {
                if (p.find.isEmpty()) input.name
                else {
                    val target = if (keepExtension) base else input.name
                    val replaced = if (p.caseSensitive) target.replace(p.find, p.replace)
                    else target.replace(Regex(Regex.escape(p.find), RegexOption.IGNORE_CASE), Regex.escapeReplacement(p.replace))
                    if (keepExtension) replaced + extPart else replaced
                }
            }
        }
    }

    /**
     * @param siblings names already present in the folder that are NOT part of the batch.
     * @param caseInsensitiveFs true when the provider treats names case-insensitively (e.g. FAT/exFAT on SD cards).
     */
    fun plan(
        inputs: List<RenameInput>,
        pattern: RenamePattern,
        siblings: Set<String>,
        keepExtension: Boolean = true,
        caseInsensitiveFs: Boolean = true,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): RenamePlan {
        fun k(s: String) = if (caseInsensitiveFs) s.lowercase(Locale.ROOT) else s
        val counters = HashMap<String, Int>()
        val proposed = inputs.mapIndexed { i, inp -> inp to newName(pattern, inp, i, keepExtension, zone, counters) }
        val targetCount = proposed.groupingBy { k(it.second) }.eachCount()
        val siblingKeys = siblings.map { k(it) }.toSet()
        val batchOldKeys = inputs.map { k(it.name) }.toSet()

        val items = proposed.map { (inp, nn) ->
            val invalid = FileNames.validate(nn)
            when {
                nn == inp.name -> RenamePlanItem(inp.key, inp.name, nn, RenameStatus.UNCHANGED)
                invalid != null -> RenamePlanItem(inp.key, inp.name, nn, RenameStatus.INVALID, invalid)
                (targetCount[k(nn)] ?: 0) > 1 -> RenamePlanItem(inp.key, inp.name, nn, RenameStatus.DUPLICATE_TARGET)
                k(nn) in siblingKeys -> RenamePlanItem(inp.key, inp.name, nn, RenameStatus.EXISTS_OUTSIDE_BATCH)
                else -> RenamePlanItem(inp.key, inp.name, nn, RenameStatus.OK)
            }
        }
        // An UNCHANGED item still occupies its name: another item may not take it.
        val occupiedByUnchanged = items.filter { it.status == RenameStatus.UNCHANGED }.map { k(it.oldName) }.toSet()
        val checked = items.map {
            if (it.status == RenameStatus.OK && k(it.newName) in occupiedByUnchanged) it.copy(status = RenameStatus.DUPLICATE_TARGET) else it
        }
        val ok = checked.filter { it.status == RenameStatus.OK }
        // Staging needed if any target equals the current name of another batch item (swap/cycle/chain),
        // or differs only by case from its own name on a case-insensitive provider.
        val needsStaging = ok.any { item ->
            val t = k(item.newName)
            (t in batchOldKeys && t != k(item.oldName)) || (caseInsensitiveFs && t == k(item.oldName))
        }
        val steps = if (!needsStaging) ok.map { RenameStep(it.key, it.oldName, it.newName) }
        else {
            val tmp = ok.mapIndexed { i, it -> RenameStep(it.key, it.oldName, ".mofile-rename-$i-" + it.key.hashCode().toUInt().toString(16)) }
            tmp + ok.mapIndexed { i, it -> RenameStep(it.key, tmp[i].to, it.newName) }
        }
        return RenamePlan(checked, steps, needsStaging)
    }
}
