package com.openautolink.app.diagnostics

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

class FakeDeviceProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
        MatrixCursor(arrayOf("dev_uname", "wp_device_supported", "blob")).apply {
            addRow(arrayOf<Any?>("Pixel", 1, byteArrayOf(1, 2, 3)))
            addRow(arrayOf<Any?>("x".repeat(500), null, null))
        }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, v: ContentValues?): Uri? = throw AssertionError("probe must not write")
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = throw AssertionError("probe must not write")
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = throw AssertionError("probe must not write")
}

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
class ContentProbeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun readsRowsAndTruncates() {
        Robolectric.setupContentProvider(FakeDeviceProvider::class.java, "test.ddb")
        val out = ContentProbe.query(app, "content://test.ddb/devices")
        assertTrue(out, out.contains("rows: 2"))
        assertTrue(out, out.contains("dev_uname=Pixel"))
        assertTrue(out, out.contains("wp_device_supported=1"))
        assertTrue(out, out.contains("<blob 3 bytes>"))
        assertTrue(out, out.contains("…"))
        assertTrue(out, out.contains("wp_device_supported=null"))
    }

    @Test fun rejectsNonContentAddress() {
        assertTrue(ContentProbe.query(app, "file:///data/x").startsWith("✗"))
    }

    @Test fun missingProviderIsReportedNotThrown() {
        val out = ContentProbe.query(app, "content://nobody.here/x")
        assertTrue(out, out.contains("✗"))
    }

    @Test fun queryAllCoversEveryPreset() {
        val out = ContentProbe.queryAll(app)
        ContentProbe.PRESETS.forEach { assertTrue(it.uri, out.contains(it.uri)) }
    }

    @Test fun includesAapUpdaterTables() {
        val uris = ContentProbe.PRESETS.map { it.uri }
        listOf("APPSTATETABLE", "APP_DETAILS", "BUNDLE_DETAILS", "SYSTEM_DETAILS").forEach { table ->
            assertTrue(table, uris.any { it == "content://com.gm.aapupdater.contentprovider/$table" })
        }
    }
}
