package io.github.arthurw31.citations.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.arthurw31.citations.Appearance
import io.github.arthurw31.citations.ApplyResult
import io.github.arthurw31.citations.DeviceGallery
import io.github.arthurw31.citations.DevicePhoto
import io.github.arthurw31.citations.Engine
import io.github.arthurw31.citations.Schedule
import io.github.arthurw31.citations.HistoryEntry
import io.github.arthurw31.citations.Photo
import io.github.arthurw31.citations.Quote
import io.github.arthurw31.citations.QuoteRenderer
import io.github.arthurw31.citations.QuoteRepository
import io.github.arthurw31.citations.QuotesInfo
import io.github.arthurw31.citations.Screen
import io.github.arthurw31.citations.SettingsStore
import io.github.arthurw31.citations.SyncResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class UiState(
    val appearance: Appearance = Appearance(),
    val quotesPerDay: Int = 2,
    val wordsPerDay: Int = 4,
    val hasPhoto: Boolean = false,
    /** Noms des photos de fond, et celle affichée en ce moment. */
    val photos: List<String> = emptyList(),
    val currentPhoto: String? = null,
    /** Photos de la galerie du téléphone (null tant qu'elles ne sont pas chargées). */
    val devicePhotos: List<DevicePhoto>? = null,
    /** Dernière photo touchée dans la galerie du téléphone. */
    val pickedUri: Uri? = null,
    val rotatePhotos: Boolean = true,
    val current: Quote? = null,
    val info: QuotesInfo? = null,
    val history: List<HistoryEntry> = emptyList(),
    /** Toutes les citations de la liste, pour retrouver l'explication d'une entrée de l'historique. */
    val quotesById: Map<String, Quote> = emptyMap(),
    val ratings: Map<String, Int> = emptyMap(),
    val quotesUrl: String = "",
    val batteryUnrestricted: Boolean = false,
    val lastApplied: Long = 0L,
    val busy: Boolean = false,
    val screenRatio: Float = 0.45f
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    private val settings = SettingsStore(ctx)
    private val repo = QuoteRepository(ctx)

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui

    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview: StateFlow<Bitmap?> = _preview

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    @Volatile private var previewPhoto: Bitmap? = null
    @Volatile private var previewPhotoName: String? = null

    /** Miniatures de la galerie, gardées en mémoire dans une limite raisonnable (environ 48 Mo). */
    private val thumbCache = object : LruCache<String, Bitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    /** Une seule installation de fond à la fois, pour que la dernière photo touchée gagne toujours. */
    private val wallpaperLock = Mutex()

    // Les demandes d'aperçu sont fusionnées : pendant un glissement, on dessine toujours
    // l'état le plus récent sans interrompre le dessin en cours (rendu fluide).
    private val previewRequests = MutableStateFlow(0)

    init {
        startPreviewLoop()
        viewModelScope.launch(Dispatchers.IO) {
            if (repo.current() == null) {
                repo.next(Schedule.current(settings).second.word)
                Engine.markCurrentSlot(ctx)
            }
            refreshNow()
            requestPreview()
        }
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) { refreshNow() }
    }

    private fun refreshNow() {
        val size = Screen.size(ctx)
        val pm = ctx.getSystemService(PowerManager::class.java)
        _ui.update {
            it.copy(
                appearance = settings.appearance(),
                quotesPerDay = settings.quotesPerDay,
                wordsPerDay = settings.wordsPerDay,
                hasPhoto = Photo.exists(ctx),
                photos = Photo.all(ctx).map { it.name },
                currentPhoto = Photo.current(ctx)?.name,
                rotatePhotos = settings.rotatePhotos,
                current = repo.current(),
                info = repo.info(),
                history = repo.history(),
                quotesById = repo.quotes().associateBy { it.id },
                ratings = repo.ratings(),
                quotesUrl = settings.quotesUrl,
                batteryUnrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName),
                lastApplied = settings.lastApplied,
                screenRatio = size.width.toFloat() / size.height
            )
        }
    }

    fun updateAppearance(a: Appearance) {
        settings.saveAppearance(a)
        _ui.update { it.copy(appearance = a) }
        requestPreview()
    }

    private fun requestPreview() {
        previewRequests.update { it + 1 }
    }

    private fun startPreviewLoop() {
        viewModelScope.launch(Dispatchers.Default) {
            previewRequests.collect {
                val state = _ui.value
                val quote = state.current ?: return@collect
                val size = Screen.size(ctx)
                val w = 600
                val h = w * size.height / size.width
                val file = Photo.current(ctx)
                if (file?.name != previewPhotoName) {
                    previewPhoto = null
                    previewPhotoName = file?.name
                }
                val photo = previewPhoto ?: (Photo.load(ctx, 4, file) ?: QuoteRenderer.placeholder(w, h)).also { previewPhoto = it }
                _preview.value = QuoteRenderer.render(photo, quote, state.appearance, w, h)
            }
        }
    }

    /** Déplacement au doigt : dx et dy en fraction de la taille de l'aperçu. */
    fun moveQuote(dx: Float, dy: Float) {
        val a = _ui.value.appearance
        _ui.update {
            it.copy(appearance = a.copy(
                hPosition = (a.hPosition + dx).coerceIn(0f, 1f),
                position = (a.position + dy).coerceIn(0.08f, 0.94f)
            ))
        }
        requestPreview()
    }

    /** Enregistre la position à la fin du glissement. */
    fun endMove() {
        settings.saveAppearance(_ui.value.appearance)
    }

    /** Ajoute une ou plusieurs photos (par exemple toutes tes photos de Shanghai). */
    fun addPhotos(uris: List<Uri>) = work {
        // La galerie se remplit au fur et à mesure.
        val ok = uris.count { uri -> (Photo.import(ctx, uri) != null).also { if (it) refreshNow() } }
        requestPreview()
        when {
            ok == 0 -> say("Impossible de lire ces images.")
            ok == 1 -> say("Photo ajoutée.")
            else -> say("$ok photos ajoutées.")
        }
    }

    /** Installe la photo touchée dans la galerie sur l'écran de verrouillage. */
    fun usePhoto(name: String) {
        _ui.update { it.copy(pickedUri = null) }
        install(name)
    }

    fun loadDevicePhotos() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = DeviceGallery.load(ctx)
            _ui.update { it.copy(devicePhotos = list) }
        }
    }

    /** Installe une photo de la galerie du téléphone ; elle rejoint aussi « Mes fonds ». */
    fun useDevicePhoto(uri: Uri) {
        _ui.update { it.copy(pickedUri = uri) }
        work {
            val name = wallpaperLock.withLock {
                if (_ui.value.pickedUri != uri) return@work
                Photo.fromSource(ctx, uri) ?: Photo.import(ctx, uri)
            }
            when {
                name == null -> {
                    _ui.update { if (it.pickedUri == uri) it.copy(pickedUri = null) else it }
                    say("Impossible de lire cette image.")
                }
                // Une autre photo a été touchée pendant la copie : c'est elle qui compte.
                _ui.value.pickedUri == uri -> install(name)
            }
        }
    }

    suspend fun loadDeviceThumb(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        DeviceGallery.thumbnail(ctx, uri)?.also { thumbCache.put(uri.toString(), it) }
    }

    private fun install(name: String) {
        // Le choix est enregistré tout de suite, pour qu'aucun rafraîchissement en cours ne l'efface.
        Photo.select(ctx, name)
        // Il vaut jusqu'à la nuit prochaine, même si le tirage du jour n'a pas encore eu lieu.
        Photo.setLastDay(ctx, Schedule.photoDay())
        _ui.update { it.copy(currentPhoto = name) }
        requestPreview()
        work {
            wallpaperLock.withLock {
                // Si une autre photo a été touchée entre-temps, on n'installe que la dernière.
                if (Photo.current(ctx)?.name == name) report(Engine.apply(ctx))
            }
        }
    }

    fun removePhoto(name: String) = work {
        val wasOnLockScreen = (Photo.applied(ctx) ?: Photo.current(ctx)?.name) == name
        Photo.remove(ctx, name)
        // Si c'était la photo de l'écran de verrouillage, on la remplace tout de suite.
        if (wasOnLockScreen) {
            if (Photo.exists(ctx)) {
                if (Engine.apply(ctx) == ApplyResult.Done) say("Photo retirée. L'écran de verrouillage affiche maintenant une autre photo.")
            } else {
                say("Photo retirée. C'était la dernière : ajoute une photo pour remplacer celle de l'écran de verrouillage.")
            }
        }
        thumbCache.remove(name)
        refreshNow()
        requestPreview()
    }

    fun setRotatePhotos(on: Boolean) = work {
        settings.rotatePhotos = on
    }

    fun cachedThumb(name: String): Bitmap? = thumbCache.get(name)

    suspend fun loadThumb(name: String): Bitmap? = withContext(Dispatchers.IO) {
        Photo.thumbnail(ctx, name)?.also { thumbCache.put(name, it) }
    }

    fun applyNow() = work {
        report(Engine.apply(ctx))
    }

    fun nextQuote() = work {
        if (Photo.exists(ctx)) {
            report(Engine.next(ctx))
        } else {
            repo.next(Engine.manualType(ctx))
            Engine.markCurrentSlot(ctx)
        }
        refreshNow()
        requestPreview()
    }

    fun rate(id: String, value: Int) = work {
        val old = repo.ratings()[id] ?: 0
        repo.setRating(id, if (old == value) 0 else value)
        refreshNow()
    }

    fun sync() = work {
        when (val r = repo.sync(settings.quotesUrl)) {
            is SyncResult.Updated -> say("Liste mise à jour : ${r.count} citations.")
            is SyncResult.Unchanged -> say("Déjà à jour (${r.count} citations).")
            is SyncResult.Failed -> say("Mise à jour impossible : ${r.reason}.")
        }
        refreshNow()
    }

    /** Change le nombre de citations et de mots par jour, et affiche tout de suite l'élément du créneau en cours. */
    fun setPerDay(quotes: Int, words: Int) = work {
        settings.quotesPerDay = quotes
        settings.wordsPerDay = words
        Engine.tick(ctx, force = true)
        refreshNow()
        requestPreview()
    }

    fun setUrl(url: String) = work {
        settings.quotesUrl = url
        refreshNow()
        say("Adresse enregistrée.")
    }

    fun resetUrl() = setUrl(SettingsStore.DEFAULT_QUOTES_URL)

    suspend fun exportText(): String = withContext(Dispatchers.IO) { repo.exportFeedback() }

    private fun report(r: ApplyResult) {
        when (r) {
            ApplyResult.Done -> say("C'est fait. Verrouille ton téléphone pour voir le résultat.")
            ApplyResult.NoPhoto -> say("Choisis d'abord ta photo de fond.")
            ApplyResult.NoQuote -> say("Aucune citation disponible.")
            is ApplyResult.Failed -> say("Échec : ${r.reason}.")
        }
    }

    private fun say(msg: String) {
        _messages.tryEmit(msg)
    }

    private fun work(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true) }
            try {
                block()
            } finally {
                refreshNow()
                _ui.update { it.copy(busy = false) }
            }
        }
    }
}
