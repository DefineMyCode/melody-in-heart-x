package cn.com.dcsgo.mihx.data.repository

import android.net.Uri
import cn.com.dcsgo.mihx.core.model.Song
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongFileOpsTest {
    @Test
    fun emptyFingerprintRequestsBaselineInitializationWithoutReportingFileChange() {
        val song = song(fileFingerprint = null)

        assertFalse(SongFileOps.hasFileFingerprintChanged(ctx = null, song = song))
        assertTrue(SongFileOps.shouldInspectForQuickValidation(ctx = null, song = song))
    }

    @Test
    fun unchangedMetadataStillAllowsFingerprintInitializationAndRefresh() {
        assertTrue(
            SongFileOps.shouldPersistMetadataRefresh(
                metadataChanged = false,
                previousFingerprint = null,
                currentFingerprint = "123/456",
            ),
        )
        assertTrue(
            SongFileOps.shouldPersistMetadataRefresh(
                metadataChanged = false,
                previousFingerprint = "100/456",
                currentFingerprint = "123/456",
            ),
        )
        assertFalse(
            SongFileOps.shouldPersistMetadataRefresh(
                metadataChanged = false,
                previousFingerprint = "123/456",
                currentFingerprint = "123/456",
            ),
        )
    }

    private fun song(fileFingerprint: String?): Song = Song(
        id = 1,
        title = "Song",
        artist = "Artist",
        sampleRate = 44_100,
        uri = Uri.parse("content://test/song/1"),
        fileFingerprint = fileFingerprint,
    )
}
