package com.anchor.data.export

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import com.anchor.di.AppModule
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

/**
 * The store against a real documents provider: a folder on disk served the
 * way the system's file picker serves the one the user chose.
 */
@RunWith(RobolectricTestRunner::class)
class SafDocumentStoreTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var root: File

    private val tree: Uri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")

    @Before
    fun setUp() {
        root = Files.createTempDirectory("anchor-saf").toFile()
        folder = root
        Robolectric.buildContentProvider(FolderProvider::class.java).create(
            ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
            }
        )
    }

    private fun store() = AppModule.provideDocumentStoreFactory(app)(tree.toString())!!

    @Test
    fun `a new day is created, then read back and rewritten whole`() {
        val store = store()
        assertThat(store.read("2026-12-04.md")).isNull()

        assertThat(store.write("2026-12-04.md", "# Morning\n")).isTrue()
        assertThat(File(root, "2026-12-04.md").readText()).isEqualTo("# Morning\n")
        assertThat(store.read("2026-12-04.md")).isEqualTo("# Morning\n")

        assertThat(store.write("2026-12-04.md", "# Day\n")).isTrue()
        assertThat(store.read("2026-12-04.md")).isEqualTo("# Day\n")
    }

    @Test
    fun `a folder that is gone is nothing to read or write`() {
        root.deleteRecursively()
        val store = store()
        assertThat(store.read("2026-12-04.md")).isNull()
        assertThat(store.write("2026-12-04.md", "x")).isFalse()
    }

    @Test
    fun `a file the provider will not make is a failed write`() {
        refuseCreate = true
        try {
            assertThat(store().write("2026-12-04.md", "x")).isFalse()
        } finally {
            refuseCreate = false
        }
    }

    @Test
    fun `a malformed folder address is no store`() {
        assertThat(AppModule.provideDocumentStoreFactory(app)("not a uri")?.read("a.md")).isNull()
    }

    /**
     * Serves [folder] as a one-level document tree with id "root", answering
     * the URIs and the create call a documents provider would. Not a
     * DocumentsProvider itself: Robolectric queries with the pre-O signature,
     * which that class refuses.
     */
    class FolderProvider : ContentProvider() {
        override fun onCreate() = true

        private fun fileFor(id: String) = if (id == "root") folder else File(folder, id)

        private fun row(cursor: MatrixCursor, id: String) {
            val file = fileFor(id)
            if (!file.exists()) return
            cursor.newRow()
                .add(Document.COLUMN_DOCUMENT_ID, id)
                .add(Document.COLUMN_DISPLAY_NAME, if (id == "root") "Anchor" else file.name)
                .add(Document.COLUMN_MIME_TYPE, if (file.isDirectory) Document.MIME_TYPE_DIR else "text/markdown")
                .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE or Document.FLAG_DIR_SUPPORTS_CREATE)
        }

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: COLUMNS).also { cursor ->
            if (uri.lastPathSegment == "children") {
                folder.list()?.forEach { row(cursor, it) }
            } else {
                row(cursor, DocumentsContract.getDocumentId(uri))
            }
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method != "android:createDocument" || refuseCreate) return null
            val name = extras!!.getString(Document.COLUMN_DISPLAY_NAME)!!
            File(folder, name).createNewFile()
            val parent = extras.getParcelable("uri", Uri::class.java)!!
            return Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(parent, name)) }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(fileFor(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode))

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    companion object {
        const val AUTHORITY = "com.anchor.test.documents"
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS,
        )
        lateinit var folder: File
        var refuseCreate = false
    }
}
