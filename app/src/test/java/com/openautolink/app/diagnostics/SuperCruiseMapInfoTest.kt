package com.openautolink.app.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [34])
class SuperCruiseMapInfoTest {
    private val body = """{"HDMapVersion":"24Q3.1","ServerSWVersion":"5.2.0","ProtocolVersion":"2.0","RouteLength":"3000"}"""

    @Test fun parsesModuleReply() {
        val info = SuperCruiseMapInfo.parse(body)!!
        assertEquals("24Q3.1", info.mapVersion)
        assertEquals("5.2.0", info.softwareVersion)
        assertEquals("2.0", info.protocolVersion)
        assertEquals("3000", info.routeLengthM)
    }

    @Test fun rejectsNonJson() {
        assertNull(SuperCruiseMapInfo.parse("<html>nope</html>"))
    }

    @Test fun missingFieldsAreNull() {
        val info = SuperCruiseMapInfo.parse("""{"HDMapVersion":""}""")!!
        assertNull(info.mapVersion)
        assertNull(info.softwareVersion)
    }

    @Test fun historyRecordsOnlyChanges() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val first = SuperCruiseMapInfo.parse(body)!!
        assertTrue(SuperCruiseMapInfo.recordIfChanged(ctx, first, Date(0)))
        assertFalse(SuperCruiseMapInfo.recordIfChanged(ctx, first, Date(1000)))
        val newMap = SuperCruiseMapInfo.parse(body.replace("24Q3.1", "24Q4.0"))!!
        assertTrue(SuperCruiseMapInfo.recordIfChanged(ctx, newMap, Date(2000)))
        val newSw = SuperCruiseMapInfo.parse(body.replace("24Q3.1", "24Q4.0").replace("5.2.0", "5.3.0"))!!
        assertTrue(SuperCruiseMapInfo.recordIfChanged(ctx, newSw, Date(3000)))
        val h = SuperCruiseMapInfo.history(ctx)
        assertEquals(listOf("24Q3.1", "24Q4.0", "24Q4.0"), h.map { it.mapVersion })
        assertEquals("5.3.0", h.last().softwareVersion)
    }

    @Test fun noMapVersionIsNotRecorded() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        assertFalse(SuperCruiseMapInfo.recordIfChanged(ctx, SuperCruiseMapInfo.parse("{}")!!))
    }
}
