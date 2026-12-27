package io.github.arthurw31.citations

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar

/** Fausse galerie du téléphone : 8 photos de Shanghai en novembre 2026, 4 captures en août 2026. */
class FakeMedia : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, columns: Array<String>?, sel: String?, args: Array<String>?, sort: String?): Cursor {
        val c = MatrixCursor(columns)
        for (id in 1..12) {
            val shanghai = id <= 8
            val time = Calendar.getInstance().apply {
                set(2026, if (shanghai) Calendar.NOVEMBER else Calendar.AUGUST, 20 - id, 12, 0, 0)
            }.timeInMillis
            // Les captures n'ont pas de date de prise de vue, comme sur un vrai téléphone.
            c.addRow(arrayOf<Any?>(id, if (shanghai) "Shanghai" else "Screenshots", "IMG_$id.jpg", if (shanghai) time else null, time / 1000))
        }
        return c
    }
    override fun openTypedAssetFile(uri: Uri, type: String, opts: Bundle?) = open(uri)
    override fun openAssetFile(uri: Uri, mode: String) = open(uri)
    private fun open(uri: Uri): AssetFileDescriptor {
        val id = uri.lastPathSegment!!.toInt()
        val f = File(context!!.cacheDir, "m$id.jpg")
        val bmp = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.HSVToColor(floatArrayOf(id * 30f, 0.5f, 0.8f)))
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return AssetFileDescriptor(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), 0, f.length())
    }
    override fun getType(uri: Uri) = "image/jpeg"
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h914dp-xhdpi")
class DeviceGalleryTest {
    @get:Rule
    val rule = createEmptyComposeRule()
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test
    fun searchAndPickFromPhoneGallery() {
        Robolectric.buildContentProvider(FakeMedia::class.java).create("media")

        // Recherche seule : album, date, plusieurs mots, accents et majuscules.
        val all = DeviceGallery.load(ctx)
        assertEquals(12, all.size)
        // Une première miniature seule : le décodeur du simulateur plante si plusieurs tâches le démarrent ensemble.
        assertNotNull(DeviceGallery.thumbnail(ctx, all.first().uri))
        assertEquals("novembre 2026", all.first().month)
        assertEquals(8, DeviceGallery.search(all, "SHANGHAI").size)
        assertEquals(4, DeviceGallery.search(all, "Août 2026").size)
        assertEquals(4, DeviceGallery.search(all, "aout").size)
        assertEquals(1, DeviceGallery.search(all, "19 novembre").size)
        assertEquals(0, DeviceGallery.search(all, "shanghai août").size)
        assertEquals(4, DeviceGallery.search(all, "", "Screenshots").size)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            rule.waitUntil(20_000) { runCatching { rule.onNodeWithText("Choisir une photo").performClick() }.isSuccess }
            rule.onNodeWithText("Toute ma galerie").performClick()
            // Sans autorisation, l'appli explique et propose un bouton.
            rule.onNodeWithText("Autoriser l'accès aux photos").assertExists()
            rule.onNodeWithText("Mes fonds").performClick()
            shadowOf(ctx).grantPermissions(*DeviceGallery.permissions)
            rule.onNodeWithText("Toute ma galerie").performClick()

            val nov = "Photo de novembre 2026, Shanghai"
            val aug = "Photo de août 2026, Screenshots"
            rule.waitUntil(20_000) { rule.onAllNodesWithContentDescription(nov).fetchSemanticsNodes().size == 8 }
            Thread.sleep(1500)
            shot(scenario)

            rule.onNode(hasSetTextAction()).performTextInput("août")
            rule.waitUntil(20_000) { rule.onAllNodesWithContentDescription(nov).fetchSemanticsNodes().isEmpty() }
            rule.onAllNodesWithContentDescription(aug).onFirst().performClick()
            rule.waitUntil(20_000) { Photo.applied(ctx) != null }
            assertEquals(1, Photo.all(ctx).size)
            assertEquals(Photo.all(ctx).single().name, Photo.applied(ctx))

            // Retoucher la même photo ne la copie pas une deuxième fois.
            rule.waitUntil(20_000) { rule.onAllNodesWithText("C'est fait", substring = true).fetchSemanticsNodes().isNotEmpty() }
            rule.onAllNodesWithContentDescription(aug).onFirst().performClick()
            Thread.sleep(1500)
            rule.waitForIdle()
            assertEquals(1, Photo.all(ctx).size)
        }
    }

    private fun shot(scenario: ActivityScenario<MainActivity>) {
        val dir = System.getProperty("renderOut") ?: return
        File(dir).mkdirs()
        rule.waitForIdle()
        scenario.onActivity { a ->
            val v = a.window.decorView
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            File(dir, "recherche.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
