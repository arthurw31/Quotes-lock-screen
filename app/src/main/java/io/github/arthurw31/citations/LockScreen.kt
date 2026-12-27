package io.github.arthurw31.citations

import android.app.Application
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.hardware.display.DisplayManager
import android.net.Uri
import android.util.Size
import android.view.Display
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Tes photos de fond, copiées dans l'appli.
 * Il peut y en avoir plusieurs : l'appli en change chaque nuit, ou quand tu en touches une dans la galerie.
 */
object Photo {
    private const val MAX_SIDE = 3200

    private fun dir(ctx: Context) = File(ctx.filesDir, "photos").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("photos", Context.MODE_PRIVATE)

    /** Reprend l'ancienne photo unique (versions précédentes) comme première photo de la liste. */
    private fun migrate(ctx: Context) {
        val old = File(ctx.filesDir, "photo.jpg")
        if (old.exists()) old.renameTo(File(dir(ctx), "0000000000000.jpg"))
    }

    fun all(ctx: Context): List<File> {
        migrate(ctx)
        return dir(ctx).listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name } ?: emptyList()
    }

    fun exists(ctx: Context) = all(ctx).isNotEmpty()

    /** Photo affichée en ce moment (la première si aucune n'a encore été choisie). */
    fun current(ctx: Context): File? {
        val list = all(ctx)
        val name = prefs(ctx).getString("current", null)
        return list.firstOrNull { it.name == name } ?: list.firstOrNull()
    }

    /** Dernier jour où la photo a été changée automatiquement. */
    fun lastDay(ctx: Context): String? = prefs(ctx).getString("lastDay", null)
    fun setLastDay(ctx: Context, day: String) = prefs(ctx).edit().putString("lastDay", day).apply()

    /** Photo réellement installée sur l'écran de verrouillage (peut différer de l'aperçu). */
    fun applied(ctx: Context): String? = prefs(ctx).getString("applied", null)
    fun setApplied(ctx: Context, name: String) = prefs(ctx).edit().putString("applied", name).apply()

    fun select(ctx: Context, name: String) {
        prefs(ctx).edit().putString("current", name).apply()
    }

    /** Passe à une autre photo, au hasard, sans répéter celles déjà vues avant d'avoir fait le tour. */
    fun advance(ctx: Context) {
        val list = all(ctx)
        if (list.size < 2) return
        val p = prefs(ctx)
        val currentName = current(ctx)?.name
        // La photo affichée compte comme vue, même si elle a été choisie à la main.
        var seen = p.getStringSet("seen", emptySet())!! + setOfNotNull(currentName)
        var pool = list.filter { it.name !in seen }
        if (pool.isEmpty()) {
            seen = setOfNotNull(currentName)
            pool = list.filter { it.name != currentName }
        }
        val next = pool.random()
        seen = seen + next.name
        p.edit().putString("current", next.name).putStringSet("seen", seen).apply()
    }

    /** Photo déjà copiée depuis cette adresse de la galerie, si elle est toujours dans l'appli. */
    fun fromSource(ctx: Context, uri: Uri): String? =
        prefs(ctx).getString("from:$uri", null)?.takeIf { File(dir(ctx), it).exists() }

    /** Copie une photo dans l'appli et renvoie son nom, ou null si elle est illisible. */
    fun import(ctx: Context, uri: Uri): String? = runCatching {
        val source = ImageDecoder.createSource(ctx.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > MAX_SIDE) {
                val f = MAX_SIDE.toFloat() / longest
                decoder.setTargetSize((info.size.width * f).toInt(), (info.size.height * f).toInt())
            }
        }
        val name = "%013d%04d.jpg".format(System.currentTimeMillis(), (0..9999).random())
        val tmp = File(dir(ctx), "$name.tmp")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()
        check(tmp.renameTo(File(dir(ctx), name)))
        prefs(ctx).edit().putString("from:$uri", name).apply()
        name
    }.getOrNull()

    fun remove(ctx: Context, name: String) {
        if (current(ctx)?.name == name) advance(ctx)
        File(dir(ctx), name).delete()
        if (prefs(ctx).getString("current", null) == name) prefs(ctx).edit().remove("current").apply()
    }

    /** Petite version d'une photo, pour la galerie. */
    fun thumbnail(ctx: Context, name: String): Bitmap? {
        val f = File(dir(ctx), name)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, opts)
        var sample = 1
        while (min(opts.outWidth, opts.outHeight) / (sample * 2) >= 360) sample *= 2
        opts.inJustDecodeBounds = false
        opts.inSampleSize = sample
        opts.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeFile(f.absolutePath, opts)
    }

    fun load(ctx: Context, sampleSize: Int = 1, file: File? = current(ctx)): Bitmap? {
        if (file == null || !file.exists()) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }
}

object Screen {
    /** Résolution réelle de l'écran, en portrait. */
    fun size(ctx: Context): Size {
        val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display.mode
        var w = min(mode.physicalWidth, mode.physicalHeight)
        var h = max(mode.physicalWidth, mode.physicalHeight)
        if (w > 1440) {
            h = h * 1440 / w
            w = 1440
        }
        return Size(w, h)
    }
}

sealed class ApplyResult {
    data object Done : ApplyResult()
    data object NoPhoto : ApplyResult()
    data object NoQuote : ApplyResult()
    data class Failed(val reason: String) : ApplyResult()
}

/** Toute la logique : choisir la citation et l'installer sur l'écran de verrouillage. */
object Engine {

    /** Dessine la citation actuelle sur la photo et l'installe sur l'écran de verrouillage uniquement. */
    fun apply(ctx: Context): ApplyResult {
        val repo = QuoteRepository(ctx)
        val quote = repo.current() ?: repo.next(Schedule.current(SettingsStore(ctx)).second.word) ?: return ApplyResult.NoQuote
        val photoFile = Photo.current(ctx) ?: return ApplyResult.NoPhoto
        val photo = Photo.load(ctx, 1, photoFile) ?: return ApplyResult.NoPhoto
        return try {
            val size = Screen.size(ctx)
            val settings = SettingsStore(ctx)
            val image = QuoteRenderer.render(photo, quote, settings.appearance(), size.width, size.height)
            photo.recycle()
            val wm = WallpaperManager.getInstance(ctx)
            if (!wm.isWallpaperSupported || !wm.isSetWallpaperAllowed) {
                return ApplyResult.Failed("le téléphone n'autorise pas le changement de fond d'écran")
            }
            // FLAG_LOCK : seul l'écran de verrouillage change, l'écran d'accueil garde son fond.
            wm.setBitmap(image, null, true, WallpaperManager.FLAG_LOCK)
            image.recycle()
            Photo.setApplied(ctx, photoFile.name)
            settings.lastApplied = System.currentTimeMillis()
            ApplyResult.Done
        } catch (e: Exception) {
            ApplyResult.Failed(e.message ?: "erreur inconnue")
        }
    }

    /** Passe à l'élément suivant (même type que l'actuel) puis l'installe. */
    fun next(ctx: Context): ApplyResult {
        QuoteRepository(ctx).next(manualType(ctx)) ?: return ApplyResult.NoQuote
        markCurrentSlot(ctx)
        return apply(ctx)
    }

    /** Type choisi pour le bouton « Suivante » : on garde le type affiché, sauf s'il est réglé à zéro par jour. */
    fun manualType(ctx: Context): Boolean {
        val settings = SettingsStore(ctx)
        val current = QuoteRepository(ctx).current()
        return when {
            current == null -> Schedule.current(settings).second.word
            current.isWord && settings.wordsPerDay == 0 -> false
            !current.isWord && settings.quotesPerDay == 0 && settings.wordsPerDay > 0 -> true
            else -> current.isWord
        }
    }

    /** Appelé régulièrement en arrière-plan : change l'élément quand on entre dans un nouveau créneau. */
    fun tick(ctx: Context, force: Boolean = false) {
        val repo = QuoteRepository(ctx)
        val settings = SettingsStore(ctx)
        var changed = false

        // Nouveau mot ou nouvelle citation quand on entre dans un nouveau créneau.
        val (key, slot) = Schedule.current(settings)
        if (force || repo.slotKey != key) {
            if (repo.next(slot.word) != null) {
                repo.slotKey = key
                changed = true
            }
        }

        // Nouvelle photo au hasard une fois par jour, vers 2 h du matin.
        if (settings.rotatePhotos) {
            val day = Schedule.photoDay()
            val last = Photo.lastDay(ctx)
            if (last != day) {
                if (last != null) Photo.advance(ctx)
                Photo.setLastDay(ctx, day)
                changed = true
            }
        }

        if (changed && Photo.exists(ctx)) apply(ctx)
    }

    /** Évite un changement immédiat quand on vient de choisir un élément à la main. */
    fun markCurrentSlot(ctx: Context) {
        QuoteRepository(ctx).slotKey = Schedule.current(SettingsStore(ctx)).first
    }
}

/**
 * Programme de la journée : les changements sont répartis à intervalles réguliers
 * entre 7 h et 22 h. Les citations sont placées en premier (le matin) puis espacées.
 */
object Schedule {
    private const val START_MIN = 7 * 60
    private const val END_MIN = 22 * 60

    data class Slot(val minuteOfDay: Int, val word: Boolean)

    fun slots(quotesPerDay: Int, wordsPerDay: Int): List<Slot> {
        val q = if (quotesPerDay + wordsPerDay == 0) 1 else quotesPerDay
        val n = q + wordsPerDay
        val quotePositions = (0 until q).map { k -> k * n / q }.toSet()
        return (0 until n).map { i ->
            val minute = if (n == 1) START_MIN else START_MIN + i * (END_MIN - START_MIN) / (n - 1)
            Slot(minute, i !in quotePositions)
        }
    }

    /** Clé du créneau en cours (date + numéro) et créneau correspondant. Avant 7 h, c'est le dernier créneau de la veille. */
    fun current(settings: SettingsStore, now: Calendar = Calendar.getInstance()): Pair<String, Slot> {
        val q = settings.quotesPerDay
        val w = settings.wordsPerDay
        val list = slots(q, w)
        val day = now.clone() as Calendar
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val index = if (minute < list.first().minuteOfDay) {
            day.add(Calendar.DAY_OF_YEAR, -1)
            list.lastIndex
        } else list.indexOfLast { it.minuteOfDay <= minute }
        val date = "%04d%02d%02d".format(day.get(Calendar.YEAR), day.get(Calendar.MONTH) + 1, day.get(Calendar.DAY_OF_MONTH))
        return "$date:$index:$q:$w" to list[index]
    }

    /** Heure du changement quotidien de photo. */
    const val PHOTO_HOUR = 2

    /** Jour « photo » : il commence à 2 h du matin, pas à minuit. */
    fun photoDay(now: Calendar = Calendar.getInstance()): String {
        val c = now.clone() as Calendar
        c.add(Calendar.HOUR_OF_DAY, -PHOTO_HOUR)
        return "%04d%02d%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    /** Texte lisible du programme, par exemple « 7 h citation, 10 h mot ». */
    fun describe(quotesPerDay: Int, wordsPerDay: Int): String =
        slots(quotesPerDay, wordsPerDay).joinToString(", ") {
            val h = it.minuteOfDay / 60
            val m = it.minuteOfDay % 60
            (if (m == 0) "$h h" else "$h h %02d".format(m)) + if (it.word) " mot" else " citation"
        }
}

class RotateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        runCatching { Engine.tick(applicationContext) }
        return Result.success()
    }
}

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return when (QuoteRepository(ctx).sync(SettingsStore(ctx).quotesUrl)) {
            is SyncResult.Failed -> if (runAttemptCount < 2) Result.retry() else Result.success()
            else -> Result.success()
        }
    }
}

object Scheduler {
    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        // Vérification légère toutes les heures : lit une date, et ne fait rien si la période n'est pas finie.
        wm.enqueueUniquePeriodicWork(
            "rotation", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RotateWorker>(1, TimeUnit.HOURS).build()
        )
        // Mise à jour de la liste depuis GitHub, seulement quand le réseau est disponible.
        wm.enqueueUniquePeriodicWork(
            "sync", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        )
    }
}

class CitationsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Scheduler.schedule(this)
    }
}
