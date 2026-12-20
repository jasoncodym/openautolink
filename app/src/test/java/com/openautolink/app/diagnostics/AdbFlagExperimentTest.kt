package com.openautolink.app.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
class AdbFlagExperimentTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun sendsExactlyGmsBroadcast() {
        AdbFlagExperiment.send(app, true)
        AdbFlagExperiment.send(app, false)
        val sent = shadowOf(app).broadcastIntents
        assertEquals(2, sent.size)
        sent.forEach { assertEquals(AdbFlagExperiment.ACTION, it.action); assertEquals(null, it.`package`) }
        assertEquals("true", sent[0].getStringExtra("LAST_ADB_STATUS"))
        assertEquals("false", sent[1].getStringExtra("LAST_ADB_STATUS"))
    }

    @Test fun parsesGetprop() {
        val m = AdbFlagExperiment.parseGetprop("[init.svc.adbd]: [stopped]\n[sys.usb.config]: [diag,mtp]\nnoise\n[empty]: []")
        assertEquals("stopped", m["init.svc.adbd"])
        assertEquals("diag,mtp", m["sys.usb.config"])
        assertEquals("", m["empty"])
    }

    @Test fun statusListsWatchedValues() {
        val s = AdbFlagExperiment.status(app)
        assertTrue(s.contains("adb_enabled"))
        AdbFlagExperiment.WATCHED_PROPS.forEach { assertTrue(it, s.contains(it)) }
    }
}
