package io.github.arthurw31.citations

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DevicePhoto(
    val uri: Uri,
    val album: String,
    /** Par exemple « novembre 2026 ». */
    val month: String,
    /** Texte dans lequel on cherche : album, nom du fichier et date complète, sans accents. */
    val searchText: String
)

/** Accès en lecture aux photos du téléphone, pour en chercher une et la mettre en fond. */
object DeviceGallery {
    enum class Access { ALL, SOME, NONE }

    val permissions: Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun access(ctx: Context): Access {
        fun ok(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return when {
            ok(permissions.first()) -> Access.ALL
            permissions.any(::ok) -> Access.SOME
            else -> Access.NONE
        }
    }

    /** Toutes les photos du téléphone, les plus récentes d'abord. */
    fun load(ctx: Context): List<DevicePhoto> {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Images.Media._ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED
        )
        val monthFormat = SimpleDateFormat("MMMM yyyy", Locale.FRENCH)
        val dayFormat = SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRENCH)
        val out = ArrayList<Pair<Long, DevicePhoto>>()
        runCatching {
            ctx.contentResolver.query(base, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val album = c.getString(1).orEmpty()
                    val file = c.getString(2).orEmpty()
                    // Date de prise de vue, sinon date d'ajout sur le téléphone (en secondes).
                    val time = c.getLong(3).takeIf { it > 0 } ?: (c.getLong(4) * 1000)
                    val date = Date(time)
                    out += time to DevicePhoto(
                        ContentUris.withAppendedId(base, c.getLong(0)), album, monthFormat.format(date),
                        normalize("$album $file ${dayFormat.format(date)}")
                    )
                }
            }
        }
        return out.sortedByDescending { it.first }.map { it.second }
    }

    /** Garde les photos qui contiennent tous les mots cherchés, sans tenir compte des accents ni des majuscules. */
    fun search(photos: List<DevicePhoto>, query: String, album: String? = null): List<DevicePhoto> {
        val words = normalize(query).split(' ').filter { it.isNotBlank() }
        return photos.filter { p -> (album == null || p.album == album) && words.all { it in p.searchText } }
    }

    fun thumbnail(ctx: Context, uri: Uri): Bitmap? =
        runCatching { ctx.contentResolver.loadThumbnail(uri, Size(400, 400), null) }.getOrNull()

    private val accents = Regex("\\p{Mn}+")
    private fun normalize(s: String) =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(accents, "").lowercase(Locale.FRENCH)
}
