package com.openautolink.app.diagnostics

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(manifest = Config.NONE, sdk = [32, 34])
class KernelReconTest {

    @Test fun runProducesVerdictAndText() {
        val r = KernelRecon.run()
        assertNotNull(r.verdict)
        assertTrue(r.verdict.isNotBlank())
        assertTrue(r.text.contains("VERDICT:"))
        assertTrue(r.text.contains("Kernel recon at"))
    }

    @Test fun readsOnlyAndNeverThrows() {
        // Running twice must not throw even when /proc files are absent on the JVM host.
        KernelRecon.run()
        val r = KernelRecon.run()
        assertTrue(r.text.contains("SELinux enforce:"))
        assertTrue(r.text.contains("kptr_restrict"))
    }
}
