package io.github.arthurw31.citations

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PhotoTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun writeJpeg(f: File) {
        f.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Test
    fun migratesOldSinglePhoto() {
        writeJpeg(File(ctx.filesDir, "photo.jpg"))
        assertEquals(1, Photo.all(ctx).size)
        assertTrue(!File(ctx.filesDir, "photo.jpg").exists())
        assertNotNull(Photo.load(ctx, 1))
    }

    @Test
    fun rotatesThroughAllBeforeRepeating() {
        val dir = File(ctx.filesDir, "photos")
        listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg").forEach { writeJpeg(File(dir, it)) }
        val first = Photo.current(ctx)!!.name
        val seen = mutableSetOf(first)
        repeat(3) { _ ->
            val before = Photo.current(ctx)!!.name
            Photo.advance(ctx)
            val after = Photo.current(ctx)!!.name
            assertNotEquals(before, after)
            seen += after
        }
        assertEquals(4, seen.size)
    }

    @Test
    fun removingCurrentPicksAnother() {
        val dir = File(ctx.filesDir, "photos")
        listOf("a.jpg", "b.jpg").forEach { writeJpeg(File(dir, it)) }
        val current = Photo.current(ctx)!!.name
        Photo.remove(ctx, current)
        assertEquals(1, Photo.all(ctx).size)
        assertNotEquals(current, Photo.current(ctx)!!.name)
    }

    @Test
    fun appliedPhotoIsRemembered() {
        val dir = File(ctx.filesDir, "photos")
        listOf("a.jpg", "b.jpg").forEach { writeJpeg(File(dir, it)) }
        Photo.setApplied(ctx, "a.jpg")
        assertEquals("a.jpg", Photo.applied(ctx))
    }
}
