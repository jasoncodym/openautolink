package com.openautolink.app.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
class SystemDumpServerTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var secret: File
    private lateinit var server: SystemDumpServer

    @Before fun setUp() {
        root = tmp.newFolder("system")
        File(root, "etc/init").mkdirs()
        File(root, "etc/init/gm.rc").writeText("on property:vendor.gm.test.adb=1\n    start adbd\n")
        File(root, "build.prop").writeText("ro.build.type=user\n")
        secret = tmp.newFolder("data").resolve("creds.txt").apply { writeText("psk") }
        server = SystemDumpServer(
            context = ApplicationProvider.getApplicationContext<Application>(),
            roots = listOf(root.path),
            extraFiles = emptySet(),
            token = "testtoken23",
        )
        server.start(port = 0, bind = InetAddress.getLoopbackAddress())
    }

    @After fun tearDown() = server.stop()

    private fun get(path: String): Pair<Int, ByteArray> {
        val c = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
        return try {
            val code = c.responseCode
            code to ((if (code < 400) c.inputStream else c.errorStream)?.readBytes() ?: ByteArray(0))
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    @Test fun tokenIsRequired() {
        assertEquals(403, get("/").first)
        assertEquals(403, get("/?t=wrong").first)
        assertEquals(200, get("/?t=testtoken23").first)
    }

    @Test fun servesFilesUnderRoot() {
        val (code, body) = get("/file?t=testtoken23&p=${enc(File(root, "build.prop").path)}")
        assertEquals(200, code)
        assertEquals("ro.build.type=user\n", String(body))
    }

    @Test fun refusesPathsOutsideRoots() {
        assertEquals(403, get("/file?t=testtoken23&p=${enc(secret.path)}").first)
        val traversal = "${root.path}/../data/creds.txt"
        assertEquals(403, get("/file?t=testtoken23&p=${enc(traversal)}").first)
        assertNull(server.allowedPath("relative/path"))
        assertNull(server.allowedPath(""))
    }

    @Test fun refusesSymlinkEscape() {
        val link = File(root, "escape")
        java.nio.file.Files.createSymbolicLink(link.toPath(), secret.parentFile!!.toPath())
        assertNull(server.allowedPath("${link.path}/creds.txt"))
    }

    @Test fun zipsDirectory() {
        val (code, body) = get("/zip?t=testtoken23&p=${enc(File(root, "etc").path)}")
        assertEquals(200, code)
        val names = mutableListOf<String>()
        ZipInputStream(body.inputStream()).use { z -> while (true) { names += (z.nextEntry ?: break).name } }
        assertTrue(names.any { it.endsWith("etc/init/gm.rc") })
        assertTrue("_unreadable.txt" in names)
    }

    @Test fun inventoryListsFiles() {
        val text = String(get("/inventory.tsv?t=testtoken23").second)
        assertTrue(text.startsWith("type\tmode"))
        assertTrue(text.contains("${root.path}/etc/init/gm.rc"))
        assertFalse(text.contains("creds.txt"))
    }

    @Test fun unknownCommandIsRejected() {
        assertEquals(404, get("/cmd?t=testtoken23&c=${enc("rm -rf /")}").first)
    }

    @Test fun onlyGetIsAllowed() {
        val c = URL("http://127.0.0.1:${server.port}/?t=testtoken23").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.outputStream.use { it.write(1) }
        assertEquals(405, c.responseCode)
        c.disconnect()
    }

    @Test fun tokenShape() {
        val t = SystemDumpServer.newToken()
        assertEquals(10, t.length)
        assertTrue(t.all { it in "abcdefghjkmnpqrstuvwxyz23456789" })
        assertTrue(server.tokenMatches("testtoken23"))
        assertFalse(server.tokenMatches(null))
    }

    @Test fun splitTargetDecodes() {
        val (path, q) = SystemDumpServer.splitTarget("/file?p=%2Fsystem%2Fa+b&t=x")
        assertEquals("/file", path)
        assertEquals("/system/a b", q["p"])
        assertEquals("x", q["t"])
    }

    @Test fun pushStreamsZipToReceiver() {
        val receiver = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val names = mutableListOf<String>()
        val reader = Thread {
            receiver.accept().use { s ->
                ZipInputStream(s.getInputStream()).use { z -> while (true) { names += (z.nextEntry ?: break).name } }
            }
        }.apply { start() }
        var last: SystemDumpServer.PushProgress? = null
        server.pushTo("127.0.0.1", receiver.localPort) { last = it }
        reader.join(30_000)
        receiver.close()
        assertTrue(last!!.done)
        assertTrue(names.any { it.endsWith("etc/init/gm.rc") })
        assertTrue(names.any { it.endsWith("build.prop") })
        assertTrue("_meta/inventory.tsv" in names)
        assertTrue("_meta/apks.json" in names)
        assertTrue("_meta/cmd-id.txt" in names)
        assertFalse(names.any { it.contains("creds") })
    }

    @Test fun pushExtrasOnlySendsJustTheExtras() {
        val receiver = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val names = mutableListOf<String>()
        val reader = Thread {
            receiver.accept().use { s ->
                ZipInputStream(s.getInputStream()).use { z -> while (true) { names += (z.nextEntry ?: break).name } }
            }
        }.apply { start() }
        server.pushTo("127.0.0.1", receiver.localPort, mapOf("content-probe.txt" to "hi".toByteArray()), extrasOnly = true) { }
        reader.join(30_000)
        receiver.close()
        assertEquals(listOf("_extra/content-probe.txt"), names)
    }

    @Test fun stopClosesServer() {
        server.stop()
        assertFalse(server.isRunning)
    }
}
