package com.openautolink.app.diagnostics

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Fork addition: owner experiment that talks to the head unit's own adbd over loopback.
 *
 * The unit ships persist.adb.tcp.port=5555, so when the factory "USB debugging" switch
 * starts adbd it also listens locally. Nothing here leaves the unit: the app connects to
 * 127.0.0.1, authenticates with a key the owner approves on the unit's own prompt, and
 * runs only the commands the owner taps.
 */
object LocalAdbExperiment {
    const val DEFAULT_PORT = 5555
    const val KEY_NAME = "openautolink@car"
    private const val APPROVAL_TIMEOUT_MS = 90_000
    private const val MAX_OUTPUT = 64 * 1024
    private val HOSTS = listOf("127.0.0.1", "::1")

    /** GM's ADB gate asks these of its auth service; the sockets accept any local client. */
    private val GM_AUTH_SOCKETS = listOf("gmauthmanagerservice.socket.adb", "gmauthmanagerservice.socket.util")
    private val GM_AUTH_QUERIES = listOf("MEC", "SBAT")

    /** Binaries the earlier dump skipped; needed to read how this unit's adbd gates services. */
    val ADBD_FILES = listOf(
        "/system/apex/com.android.adbd.capex",
        "/system/lib64/libadbd_auth.so",
        "/system/lib64/libadbd_fs.so",
        "/system/lib64/libadb_protos.so",
    )

    fun myUserId(): Int = Process.myUid() / 100_000

    fun installExistingCommand(pkg: String, user: Int = myUserId()): String = "pm install-existing --user $user $pkg"

    fun uninstallForUserCommand(pkg: String, user: Int = myUserId()): String = "pm uninstall --user $user $pkg"

    /** Loads the app's ADB key, creating it on first use, so one approval on the unit sticks. */
    fun keyPair(dir: File): KeyPair {
        val priv = File(dir, "local-adb.pk8")
        val pub = File(dir, "local-adb.x509")
        val kf = KeyFactory.getInstance("RSA")
        if (priv.isFile && pub.isFile) {
            runCatching {
                return KeyPair(
                    kf.generatePublic(X509EncodedKeySpec(pub.readBytes())),
                    kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes())),
                )
            }
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        priv.writeBytes(kp.private.encoded)
        pub.writeBytes(kp.public.encoded)
        return kp
    }

    /** Read-only: asks GM's auth service the same questions its adbd asks. Never sends AUTH. */
    fun gmAuthProbe(): String = buildString {
        for (name in GM_AUTH_SOCKETS) {
            append(name).append(":\n")
            for (query in GM_AUTH_QUERIES) {
                val reply = runCatching { gmAuthQuery(name, query) }
                    .getOrElse { "error: ${it.javaClass.simpleName}: ${it.message}" }
                append("  ").append(query).append(" -> ").append(reply).append('\n')
            }
        }
    }

    private fun gmAuthQuery(socketName: String, query: String): String {
        LocalSocket().use { s ->
            s.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
            s.soTimeout = 4_000
            s.outputStream.write("$query\n".toByteArray())
            s.outputStream.flush()
            val buf = ByteArray(256)
            var n = 0
            while (n < buf.size) {
                val r = runCatching { s.inputStream.read(buf, n, buf.size - n) }.getOrDefault(-1)
                if (r <= 0) break
                n += r
                if (buf[n - 1] == '\n'.code.toByte()) break
            }
            return if (n == 0) "(no reply)" else printable(buf.copyOf(n))
        }
    }

    internal fun printable(bytes: ByteArray): String = buildString {
        for (b in bytes) {
            val c = b.toInt() and 0xff
            when {
                c == '\n'.code -> append("\\n")
                c in 0x20..0x7e -> append(c.toChar())
                else -> append("\\x%02x".format(c))
            }
        }
    }

    /**
     * Connects to the local adbd, authenticates, and runs [commands] as "shell:" services.
     * Always reports what the unit answered, including which service types it refuses.
     */
    fun run(context: Context, port: Int, commands: List<String>, log: (String) -> Unit) {
        val keys = runCatching { keyPair(context.filesDir) }.getOrElse {
            log("\u2717 could not create key: ${it.message}"); return
        }
        var client: LocalAdbClient? = null
        for (host in HOSTS) {
            val attempt = runCatching { LocalAdbClient.connect(host, port, 3_000) }
            if (attempt.isSuccess) {
                client = attempt.getOrNull()
                log("Connected to $host:$port")
                break
            }
            log("$host:$port \u2192 ${attempt.exceptionOrNull()?.javaClass?.simpleName}: ${attempt.exceptionOrNull()?.message}")
        }
        if (client == null) {
            log("\u2717 adbd is not listening locally. Check 'USB debugging' is on and init.svc.adbd is running.")
            return
        }
        client.use { c ->
            val result = runCatching {
                c.handshake(keys.private, keys.public as RSAPublicKey, KEY_NAME, APPROVAL_TIMEOUT_MS) { log(it) }
            }.getOrElse { log("\u2717 handshake failed: ${it.javaClass.simpleName}: ${it.message}"); return }
            if (result != LocalAdbClient.Handshake.ONLINE) {
                log("\u2717 handshake ended: $result")
                return
            }
            log("\u2713 ADB session online")
            var shellWorks = true
            for (command in listOf("id") + commands) {
                val r = runCatching { c.open("shell:$command", 30_000, MAX_OUTPUT) }
                    .getOrElse { log("\u2717 '$command' failed: ${it.javaClass.simpleName}: ${it.message}"); return }
                log("$ $command")
                when {
                    !r.opened -> { log("  \u2717 service refused"); if (command == "id") shellWorks = false }
                    else -> log(r.text().trimEnd().ifEmpty { "(no output)" }.prependIndent("  ") + if (r.timedOut) "\n  (timed out)" else "")
                }
                if (!shellWorks) break
            }
            if (!shellWorks) {
                // Map which service families this adbd still allows before GM's own auth.
                for (service in listOf("exec:id", "shell,v2,raw:id", "sync:")) {
                    val r = runCatching { c.open(service, 5_000, 4_096) }.getOrNull() ?: break
                    log("probe $service \u2192 ${if (r.opened) "OPENED" else "refused"} ${printable(r.output.copyOf(minOf(r.output.size, 80)))}")
                }
            }
        }
    }
}
