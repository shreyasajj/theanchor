package com.anchor.ui.home

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.anchor.data.settings.AnchorSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What has been granted, as read from Robolectric's framework. */
@RunWith(RobolectricTestRunner::class)
class PermissionReaderTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ANotes"

    @Test
    fun `the export folder counts only while its write grant is kept`() {
        val reader = PermissionReader(app)
        assertThat(reader.read(AnchorSettings(exportTreeUri = tree)).exportFolderChosen).isFalse()

        app.contentResolver.takePersistableUriPermission(
            Uri.parse(tree), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        assertThat(reader.read(AnchorSettings(exportTreeUri = tree)).exportFolderChosen).isTrue()
        assertThat(reader.read(AnchorSettings(exportTreeUri = "content://other")).exportFolderChosen).isFalse()
        assertThat(reader.read(AnchorSettings()).exportFolderChosen).isFalse()
    }
}
