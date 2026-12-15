package net.iegy.mofile.ui

import androidx.compose.ui.graphics.luminance
import android.content.Context
import android.text.format.Formatter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.ui.graphics.vector.ImageVector
import net.iegy.mofile.R
import net.iegy.mofile.core.naming.Category
import java.text.DateFormat
import java.util.Date
import java.util.Locale

object Fmt {
    /** Never shows 0 for an unknown size. */
    fun size(ctx: Context, bytes: Long?): String =
        if (bytes == null) ctx.getString(R.string.size_unknown) else Formatter.formatShortFileSize(ctx, bytes)

    fun date(ctx: Context, millis: Long?): String {
        if (millis == null || millis <= 0) return ctx.getString(R.string.date_unknown)
        val locale = ctx.resources.configuration.locales[0] ?: Locale.getDefault()
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(millis))
    }

    fun shortDate(ctx: Context, millis: Long?): String {
        if (millis == null || millis <= 0) return ctx.getString(R.string.date_unknown)
        val locale = ctx.resources.configuration.locales[0] ?: Locale.getDefault()
        // Building a DateFormat is costly and this runs for every row while scrolling: reuse one per locale.
        val f = synchronized(shortDates) { shortDates.getOrPut(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) } }
        return synchronized(f) { f.format(Date(millis)) }
    }

    private val shortDates = HashMap<Locale, DateFormat>()

    fun speed(ctx: Context, bytesPerSec: Double): String =
        if (bytesPerSec <= 0.0) "" else ctx.getString(R.string.speed_fmt, Formatter.formatShortFileSize(ctx, bytesPerSec.toLong()))

    fun number(ctx: Context, n: Int): String {
        val locale = ctx.resources.configuration.locales[0] ?: Locale.getDefault()
        return java.text.NumberFormat.getIntegerInstance(locale).format(n)
    }
}

fun categoryIcon(c: Category): ImageVector = when (c) {
    Category.FOLDER -> Icons.Outlined.Folder
    Category.IMAGE -> Icons.Outlined.Image
    Category.VIDEO -> Icons.Outlined.Movie
    Category.AUDIO -> Icons.Outlined.Audiotrack
    Category.DOCUMENT -> Icons.Outlined.Description
    Category.ARCHIVE -> Icons.Outlined.FolderZip
    Category.APK -> Icons.Outlined.Android
    Category.OTHER -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

fun categoryLabel(c: Category): Int = when (c) {
    Category.FOLDER -> R.string.cat_folder
    Category.IMAGE -> R.string.cat_images
    Category.VIDEO -> R.string.cat_videos
    Category.AUDIO -> R.string.cat_audio
    Category.DOCUMENT -> R.string.cat_documents
    Category.ARCHIVE -> R.string.cat_archives
    Category.APK -> R.string.cat_apk
    Category.OTHER -> R.string.cat_other
}

/** True when the current theme is dark (follows the app's own theme choice, not only the system). */
@androidx.compose.runtime.Composable
fun isDarkUi(): Boolean = androidx.compose.material3.MaterialTheme.colorScheme.background.luminance() < 0.5f

@androidx.compose.runtime.Composable
fun categoryColor(c: Category): androidx.compose.ui.graphics.Color {
    val p = when (c) {
        Category.IMAGE -> net.iegy.mofile.ui.theme.CategoryColors.Images
        Category.VIDEO -> net.iegy.mofile.ui.theme.CategoryColors.Videos
        Category.AUDIO -> net.iegy.mofile.ui.theme.CategoryColors.Audio
        Category.DOCUMENT -> net.iegy.mofile.ui.theme.CategoryColors.Documents
        Category.ARCHIVE -> net.iegy.mofile.ui.theme.CategoryColors.Archives
        Category.APK -> net.iegy.mofile.ui.theme.CategoryColors.Apk
        Category.FOLDER -> net.iegy.mofile.ui.theme.CategoryColors.Folder
        Category.OTHER -> net.iegy.mofile.ui.theme.CategoryColors.Other
    }
    return if (isDarkUi()) p.second else p.first
}
