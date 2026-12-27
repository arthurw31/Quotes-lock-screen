package io.github.arthurw31.citations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Parcours complet dans la vraie appli : ouvrir la galerie, toucher une photo, en retirer une. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h914dp-xhdpi")
class GalleryTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun addPhotos(n: Int) {
        val dir = File(ctx.filesDir, "photos").apply { mkdirs() }
        repeat(n) { i ->
            val bmp = Bitmap.createBitmap(900, 1600, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.HSVToColor(floatArrayOf(i * 360f / n, 0.45f, 0.85f)))
            c.drawCircle(450f, 1500f, 650f, Paint().apply { color = Color.HSVToColor(floatArrayOf(i * 360f / n, 0.6f, 0.4f)) })
            File(dir, "p%02d.jpg".format(i)).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
    }

    private fun shot(scenario: ActivityScenario<MainActivity>, name: String) {
        val dir = System.getProperty("renderOut") ?: return
        File(dir).mkdirs()
        rule.waitForIdle()
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun galleryJourney() {
        addPhotos(11)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            rule.waitUntil(20_000) { runCatching { rule.onNodeWithText("Choisir une photo").performClick() }.isSuccess }
            rule.waitUntil(20_000) { rule.onAllNodesWithContentDescription("Photo 5").fetchSemanticsNodes().isNotEmpty() }

            // Les plus récentes d'abord : « Photo 5 » est p06.jpg.
            rule.onNodeWithContentDescription("Photo 5").performClick()
            rule.waitUntil(20_000) { Photo.applied(ctx) == "p06.jpg" }
            rule.onNodeWithContentDescription("Photo 5").assertIsSelected()
            assertEquals("p06.jpg", Photo.current(ctx)?.name)
            assertEquals(Schedule.photoDay(), Photo.lastDay(ctx))
            Thread.sleep(1500)
            shot(scenario, "galerie")

            rule.onNodeWithContentDescription("Photo 5").performTouchInput { longClick() }
            rule.onNodeWithText("Retirer").performClick()
            rule.waitUntil(20_000) { Photo.all(ctx).size == 10 && Photo.applied(ctx) != "p06.jpg" }
            assertNotEquals("p06.jpg", Photo.current(ctx)?.name)

            // Plusieurs touchers rapides : c'est la dernière photo touchée qui reste (« Photo 4 » est p07.jpg).
            for (i in 1..4) rule.onNodeWithContentDescription("Photo $i").performClick()
            rule.waitUntil(20_000) { Photo.applied(ctx) == "p07.jpg" }
            Thread.sleep(1000)
            assertEquals("p07.jpg", Photo.applied(ctx))
        }
    }
}
