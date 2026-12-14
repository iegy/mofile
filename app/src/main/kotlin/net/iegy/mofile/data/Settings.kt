package net.iegy.mofile.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.iegy.mofile.ui.theme.ThemeMode

enum class SortBy { NAME, SIZE, DATE, TYPE }
enum class Density { COMFORTABLE, COMPACT }
enum class AppLanguage(val tag: String) { SYSTEM(""), ARABIC("ar"), ENGLISH("en") }

data class Prefs(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val density: Density = Density.COMFORTABLE,
    val grid: Boolean = false,
    val sortBy: SortBy = SortBy.NAME,
    val descending: Boolean = false,
    val foldersFirst: Boolean = true,
    val showHidden: Boolean = false,
    val showRecent: Boolean = true,
    val learnDestinations: Boolean = true,
    val verifyFull: Boolean = false,
    val imageCacheMb: Int = 128,
    val accessChoiceMade: Boolean = false,
    val oldDays: Int = 90,
    val largeMb: Int = 500,
    /** Two browser panes when the window is at least 840dp wide. */
    val twoPane: Boolean = true,
)

/** Small, synchronous preferences (read at startup for theme/locale). No personal data is stored here. */
class Settings(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("mofile_settings", Context.MODE_PRIVATE)
    private val _prefs = MutableStateFlow(load())
    val prefs: StateFlow<Prefs> = _prefs.asStateFlow()
    val current: Prefs get() = _prefs.value

    private inline fun <reified E : Enum<E>> enumOf(key: String, def: E): E =
        sp.getString(key, null)?.let { v -> enumValues<E>().firstOrNull { it.name == v } } ?: def

    private fun load() = Prefs(
        theme = enumOf("theme", ThemeMode.SYSTEM),
        language = enumOf("language", AppLanguage.SYSTEM),
        density = enumOf("density", Density.COMFORTABLE),
        grid = sp.getBoolean("grid", false),
        sortBy = enumOf("sortBy", SortBy.NAME),
        descending = sp.getBoolean("descending", false),
        foldersFirst = sp.getBoolean("foldersFirst", true),
        showHidden = sp.getBoolean("showHidden", false),
        showRecent = sp.getBoolean("showRecent", true),
        learnDestinations = sp.getBoolean("learnDestinations", true),
        verifyFull = sp.getBoolean("verifyFull", false),
        imageCacheMb = sp.getInt("imageCacheMb", 128).coerceIn(16, 1024),
        accessChoiceMade = sp.getBoolean("accessChoiceMade", false),
        oldDays = sp.getInt("oldDays", 90).coerceIn(7, 3650),
        largeMb = sp.getInt("largeMb", 500).coerceIn(10, 100_000),
        twoPane = sp.getBoolean("twoPane", true),
    )

    fun update(f: (Prefs) -> Prefs) {
        val n = f(_prefs.value)
        sp.edit()
            .putString("theme", n.theme.name)
            .putString("language", n.language.name)
            .putString("density", n.density.name)
            .putBoolean("grid", n.grid)
            .putString("sortBy", n.sortBy.name)
            .putBoolean("descending", n.descending)
            .putBoolean("foldersFirst", n.foldersFirst)
            .putBoolean("showHidden", n.showHidden)
            .putBoolean("showRecent", n.showRecent)
            .putBoolean("learnDestinations", n.learnDestinations)
            .putBoolean("verifyFull", n.verifyFull)
            .putInt("imageCacheMb", n.imageCacheMb)
            .putBoolean("accessChoiceMade", n.accessChoiceMade)
            .putInt("oldDays", n.oldDays)
            .putInt("largeMb", n.largeMb)
            .putBoolean("twoPane", n.twoPane)
            .apply()
        _prefs.value = n
    }
}
