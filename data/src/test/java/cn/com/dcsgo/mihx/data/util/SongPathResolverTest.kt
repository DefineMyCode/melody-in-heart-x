package cn.com.dcsgo.mihx.data.util

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongPathResolverTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun untrustedProviderCannotMapAnExternalStorageDocumentId() {
        val file = createExternalFile("r43-untrusted.mp3")
        val uri = documentUri(
            authority = "evil.example.documents",
            kind = "document",
            docId = "primary:Music/${file.name}",
        )

        assertTrue(file.exists())
        assertNull(SongPathResolver.resolveRealPath(context, uri))
    }

    @Test
    fun trustedTreeUriDecodesPlusAndPercentExactlyOnce() {
        val file = createExternalFile("a+b%2F.mp3")
        val docId = "primary:Music/${file.name}"
        val uri = documentUri(
            authority = EXTERNAL_STORAGE_AUTHORITY,
            kind = "tree",
            docId = docId,
        )

        assertEquals(docId, SongPathResolver.documentIdFromUri(uri))
        assertEquals(file.canonicalPath, SongPathResolver.resolveRealPath(context, uri))
    }

    @Test
    fun documentIdCannotEscapeCanonicalStorageRoot() {
        val root = Environment.getExternalStorageDirectory()
        val outside = File(root.parentFile, "r43-outside.mp3").apply {
            writeBytes(byteArrayOf(1))
        }
        val uri = documentUri(
            authority = EXTERNAL_STORAGE_AUTHORITY,
            kind = "document",
            docId = "primary:../${outside.name}",
        )

        assertTrue(outside.exists())
        assertNull(SongPathResolver.resolveRealPath(context, uri))
    }

    private fun createExternalFile(name: String): File {
        val music = File(Environment.getExternalStorageDirectory(), "Music").apply { mkdirs() }
        return File(music, name).apply { writeBytes(byteArrayOf(1)) }
    }

    private fun documentUri(authority: String, kind: String, docId: String): Uri =
        Uri.Builder()
            .scheme("content")
            .authority(authority)
            .appendPath(kind)
            .appendPath(docId)
            .build()

    private companion object {
        const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    }
}
