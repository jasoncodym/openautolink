package com.openautolink.app.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Fork addition: a read-only, token-protected HTTP server that lets the owner copy the head
 * unit's readable system files (APKs, init scripts, configs) to a computer on the car's Wi-Fi.
 *
 * Safety rules:
 *  - Read-only. GET only. No command input: [COMMANDS] is a fixed list.
 *  - Only paths under [roots] (system partitions) or in [extraFiles] are served, after
 *    resolving symlinks and "..", so the app's own data (/data, credentials) is never reachable.
 *    The owner-initiated push additionally includes other apps' installed APK files (which
 *    Android makes readable to every app) so over-the-air GM apps can be studied too.
 *  - Every request needs the random one-time token shown on the car screen.
 *  - Stops after [idleTimeoutMs] without requests, or when the owner switches it off.
 */
class SystemDumpServer(
    private val context: Context?,
    private val roots: List<String> = DEFAULT_ROOTS,
    private val extraFiles: Set<String> = DEFAULT_EXTRA_FILES,
    private val idleTimeoutMs: Long = 30 * 60 * 1000L,
    val token: String = newToken(),
) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var lastActivity = System.currentTimeMillis()
    private var pool: ExecutorService? = null
    @Volatile var requestCount = 0
        private set
    @Volatile var stoppedReason: String? = null
        private set

    val port: Int get() = server?.localPort ?: -1
    val isRunning: Boolean get() = server?.isClosed == false

    private val canonicalRoots: List<String> = roots.mapNotNull { r ->
        runCatching { File(r).canonicalPath }.getOrNull()
    }.distinct()

    @Synchronized
    fun start(port: Int = DEFAULT_PORT, bind: InetAddress? = null) {
        if (isRunning) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(java.net.InetSocketAddress(bind, port), 8)
        socket.soTimeout = 15_000
        server = socket
        stoppedReason = null
        lastActivity = System.currentTimeMillis()
        val workers = Executors.newFixedThreadPool(3)
        pool = workers
        Thread({ acceptLoop(socket, workers) }, "oal-system-dump").apply { isDaemon = true }.start()
        OalLog.i(TAG, "System dump server listening on port ${socket.localPort}")
    }

    @Synchronized
    fun stop(reason: String = "stopped") {
        val s = server ?: return
        server = null
        stoppedReason = reason
        runCatching { s.close() }
        pool?.shutdownNow()
        pool = null
        OalLog.i(TAG, "System dump server $reason after $requestCount requests")
    }

    private fun acceptLoop(socket: ServerSocket, workers: ExecutorService) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                lastActivity = System.currentTimeMillis()
                workers.execute { handle(client) }
            } catch (_: SocketTimeoutException) {
                if (System.currentTimeMillis() - lastActivity > idleTimeoutMs) {
                    stop("auto-stopped (idle)")
                    return
                }
            } catch (_: Exception) {
                if (!socket.isClosed) stop("stopped (socket error)")
                return
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 30_000
            val out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
            try {
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                while (true) { val h = reader.readLine() ?: break; if (h.isEmpty()) break }
                val parts = requestLine.split(" ")
                if (parts.size < 2 || parts[0] != "GET") { respondText(out, 405, "GET only\n"); return }
                val (path, query) = splitTarget(parts[1])
                if (!tokenMatches(query["t"])) { respondText(out, 403, "Wrong or missing token\n"); return }
                requestCount++
                lastActivity = System.currentTimeMillis()
                route(path, query, out)
            } catch (_: Exception) {
                // Client went away or a read failed mid-stream; nothing more to send.
            } finally {
                runCatching { out.flush() }
            }
        }
    }

    internal fun tokenMatches(candidate: String?): Boolean =
        candidate != null && MessageDigest.isEqual(candidate.toByteArray(), token.toByteArray())

    private fun route(path: String, q: Map<String, String>, out: OutputStream) {
        when (path) {
            "/" -> respond(out, 200, "text/html; charset=utf-8") { it.write(indexHtml().toByteArray()) }
            "/inventory.tsv" -> respond(out, 200, "text/tab-separated-values; charset=utf-8") { writeInventory(it) }
            "/apks.json" -> respond(out, 200, "application/json") { writeApkSummary(it) }
            "/file" -> serveFile(q["p"], out)
            "/zip" -> serveZip(q["p"], out)
            "/cmd" -> serveCommand(q["c"], out)
            else -> respondText(out, 404, "Not found\n")
        }
    }

    // ── path policy ──

    /** Returns the canonical path if it may be served, else null. */
    internal fun allowedPath(raw: String?): String? {
        if (raw.isNullOrBlank() || !raw.startsWith("/")) return null
        if (raw in extraFiles) return raw
        val canonical = runCatching { File(raw).canonicalPath }.getOrNull() ?: return null
        if (canonical in extraFiles) return canonical
        return if (canonicalRoots.any { root -> canonical == root || canonical.startsWith("$root/") }) canonical else null
    }

    private fun serveFile(raw: String?, out: OutputStream) {
        val path = allowedPath(raw) ?: return respondText(out, 403, "Path not allowed\n")
        val f = File(path)
        if (!f.isFile) return respondText(out, 404, "Not a readable file\n")
        val stream = runCatching { FileInputStream(f) }.getOrNull()
            ?: return respondText(out, 403, "Unreadable (permission or SELinux)\n")
        stream.use { input ->
            respond(out, 200, "application/octet-stream", extraHeader = "Content-Disposition: attachment; filename=\"${f.name.replace("\"", "")}\"") {
                input.copyTo(it, 64 * 1024)
            }
        }
    }

    private fun serveZip(raw: String?, out: OutputStream) {
        val path = allowedPath(raw) ?: return respondText(out, 403, "Path not allowed\n")
        val dir = File(path)
        if (!dir.isDirectory) return respondText(out, 404, "Not a directory\n")
        respond(out, 200, "application/zip") { body ->
            val zip = ZipOutputStream(body)
            val skipped = StringBuilder()
            walk(dir, 0) { f, st ->
                if (st != null && OsConstants.S_ISREG(st.st_mode)) {
                    val input = runCatching { FileInputStream(f) }.getOrNull()
                    if (input == null) { skipped.append(f.path).append('\n'); return@walk }
                    input.use {
                        zip.putNextEntry(ZipEntry(f.path.removePrefix("/")))
                        it.copyTo(zip, 64 * 1024)
                        zip.closeEntry()
                    }
                }
            }
            zip.putNextEntry(ZipEntry("_unreadable.txt"))
            zip.write(skipped.toString().toByteArray())
            zip.closeEntry()
            zip.finish()
        }
    }

    private fun serveCommand(name: String?, out: OutputStream) {
        val argv = COMMANDS[name] ?: return respondText(out, 404, "Unknown command. Allowed: ${COMMANDS.keys.joinToString()}\n")
        respond(out, 200, "text/plain; charset=utf-8") { body -> runCommand(argv, body) }
    }

    private fun runCommand(argv: List<String>, body: OutputStream) {
        val proc = runCatching { ProcessBuilder(argv).redirectErrorStream(true).start() }.getOrElse {
            body.write("could not run: ${it.message}\n".toByteArray()); return
        }
        proc.outputStream.close()
        proc.inputStream.use { it.copyTo(body) }
        if (!proc.waitFor(20, TimeUnit.SECONDS)) proc.destroyForcibly()
    }

    // ── push mode: the car connects out and streams one zip ──

    data class PushProgress(val files: Int, val bytes: Long, val current: String, val done: Boolean, val error: String? = null)

    /**
     * Connects out to [host]:[port] and streams a zip of everything the HTTP endpoints offer.
     * For head units whose firewall drops incoming connections. Outgoing only; the
     * receiver is the owner's own machine (for example `nc -l -p PORT > dump.zip`).
     */
    fun pushTo(
        host: String,
        port: Int,
        extras: Map<String, ByteArray> = emptyMap(),
        extrasOnly: Boolean = false,
        onProgress: (PushProgress) -> Unit,
    ) {
        var files = 0
        var bytes = 0L
        var lastReport = 0L
        fun report(current: String, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (force || now - lastReport > 500) { lastReport = now; onProgress(PushProgress(files, bytes, current, false)) }
        }
        Socket().use { sock ->
            sock.connect(java.net.InetSocketAddress(host, port), 10_000)
            sock.soTimeout = 60_000
            val counting = object : java.io.FilterOutputStream(BufferedOutputStream(sock.getOutputStream(), 256 * 1024)) {
                override fun write(b: Int) { out.write(b); bytes++ }
                override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); bytes += len }
            }
            val zip = ZipOutputStream(counting)
            fun entry(name: String, body: (OutputStream) -> Unit) {
                report(name, force = true)
                zip.putNextEntry(ZipEntry(name))
                val guard = object : java.io.FilterOutputStream(zip) {
                    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len) }
                    override fun close() { flush() }
                }
                body(guard)
                guard.flush()
                zip.closeEntry()
                files++
            }
            extras.forEach { (name, bytes) -> entry("_extra/$name") { it.write(bytes) } }
            if (extrasOnly) {
                zip.finish()
                zip.flush()
                return@use
            }
            COMMANDS.forEach { (name, argv) -> entry("_meta/cmd-$name.txt") { runCommand(argv, it) } }
            entry("_meta/inventory.tsv") { writeInventory(it) }
            entry("_meta/apks.json") { writeApkSummary(it) }
            val unreadable = StringBuilder()
            fun addFile(f: File) {
                val input = runCatching { FileInputStream(f) }.getOrNull()
                if (input == null) { unreadable.append(f.path).append('\n'); return }
                input.use { s -> entry(f.path.removePrefix("/")) { s.copyTo(it, 64 * 1024) } }
                report(f.path)
            }
            extraFiles.forEach { p -> File(p).takeIf { it.isFile }?.let { addFile(it) } }
            for (root in roots) walk(File(root), 0) { f, st ->
                if (st != null && OsConstants.S_ISREG(st.st_mode) && PUSH_EXTENSIONS.any { f.name.endsWith(it) }) addFile(f)
            }
            // Apps installed outside the system image (GM's over-the-air apps, updated GM apps).
            val installed = installedPackages()
            entry("_meta/installed-packages.tsv") { it.write(installedListing(installed).toByteArray()) }
            for (pkg in installed) {
                if (pkg.packageName.startsWith("com.google.") || pkg.packageName == context?.packageName) continue
                for (apk in pkg.apkPaths) {
                    if (canonicalRoots.any { apk.startsWith("$it/") }) continue // already dumped with the system image
                    val file = File(apk)
                    val input = runCatching { FileInputStream(file) }.getOrNull()
                    if (input == null) { unreadable.append(apk).append('\n'); continue }
                    input.use { st -> entry("data-app/${pkg.packageName}/${file.name}") { st.copyTo(it, 64 * 1024) } }
                    report(apk)
                }
            }
            entry("_meta/unreadable.txt") { it.write(unreadable.toString().toByteArray()) }
            zip.finish()
            zip.flush()
        }
        onProgress(PushProgress(files, bytes, "", true))
        OalLog.i(TAG, "System dump pushed: $files files, $bytes bytes to $host:$port")
    }

    // ── inventory ──

    private fun walk(dir: File, depth: Int, visit: (File, android.system.StructStat?) -> Unit) {
        if (depth > MAX_DEPTH) return
        val children = dir.listFiles() ?: return
        children.sortBy { it.name }
        for (f in children) {
            if (Thread.currentThread().isInterrupted) return
            val st = runCatching { Os.lstat(f.path) }.getOrNull()
            visit(f, st)
            if (st != null && OsConstants.S_ISDIR(st.st_mode) && !f.name.contains('@')) walk(f, depth + 1, visit)
        }
    }

    private fun writeInventory(out: OutputStream) {
        val w = out.bufferedWriter()
        w.write("type\tmode\tuid\tgid\tsize\treadable\tlabel\tpath\tlink\n")
        val extras = extraFiles.map { File(it) }
        val visit: (File, android.system.StructStat?) -> Unit = { f, st ->
            val mode = st?.st_mode ?: 0
            val type = when {
                st == null -> "?"
                OsConstants.S_ISLNK(mode) -> "l"
                OsConstants.S_ISDIR(mode) -> "d"
                OsConstants.S_ISREG(mode) -> "f"
                else -> "o"
            }
            val label = runCatching { String(Os.getxattr(f.path, "security.selinux")).trimEnd('\u0000') }.getOrDefault("")
            val link = if (type == "l") runCatching { Os.readlink(f.path) }.getOrDefault("") else ""
            w.write("$type\t${Integer.toOctalString(mode and 0xFFF)}\t${st?.st_uid ?: ""}\t${st?.st_gid ?: ""}\t${st?.st_size ?: ""}\t${if (f.canRead()) 1 else 0}\t$label\t${f.path}\t$link\n")
        }
        for (root in roots) {
            val r = File(root)
            visit(r, runCatching { Os.lstat(root) }.getOrNull())
            walk(r, 0, visit)
        }
        extras.forEach { visit(it, runCatching { Os.lstat(it.path) }.getOrNull()) }
        w.flush()
    }

    private class InstalledPackage(
        val packageName: String,
        val versionName: String?,
        val installedForUser: Boolean,
        val enabled: Boolean,
        val system: Boolean,
        val updatedSystem: Boolean,
        val apkPaths: List<String>,
    )

    /** Packages visible to this app, including ones installed but not for the current user. */
    @Suppress("DEPRECATION") // PackageInfoFlags needs API 33; OAL supports 31
    private fun installedPackages(): List<InstalledPackage> {
        val pm = context?.packageManager ?: return emptyList()
        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
        val infos = runCatching { pm.getInstalledPackages(flags) }.getOrDefault(emptyList())
        return infos.mapNotNull { info ->
            val ai = info.applicationInfo ?: return@mapNotNull null
            val apks = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            InstalledPackage(
                packageName = info.packageName,
                versionName = info.versionName,
                installedForUser = ai.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED != 0,
                enabled = ai.enabled,
                system = ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0,
                updatedSystem = ai.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
                apkPaths = apks,
            )
        }.sortedBy { it.packageName }
    }

    private fun installedListing(pkgs: List<InstalledPackage>): String = buildString {
        append("package\tversion\tinstalled_for_user\tenabled\tsystem\tupdated_system\tapks\n")
        for (p in pkgs) {
            append(p.packageName).append('\t').append(p.versionName ?: "").append('\t')
                .append(p.installedForUser).append('\t').append(p.enabled).append('\t')
                .append(p.system).append('\t').append(p.updatedSystem).append('\t')
                .append(p.apkPaths.joinToString(";")).append('\n')
        }
    }

    private fun writeApkSummary(out: OutputStream) {
        val pm = context?.packageManager
        val w = out.bufferedWriter()
        w.write("[\n")
        var first = true
        for (root in roots) walk(File(root), 0) { f, st ->
            if (st == null || !OsConstants.S_ISREG(st.st_mode) || !f.name.endsWith(".apk")) return@walk
            val obj = JSONObject().put("path", f.path).put("size", st.st_size)
            if (pm != null) runCatching { describeApk(pm, f.path, obj) }.onFailure { obj.put("error", it.toString()) }
            w.write(if (first) "" else ",\n"); first = false
            w.write(obj.toString())
            w.flush()
        }
        w.write("\n]\n")
        w.flush()
    }

    @Suppress("DEPRECATION")
    private fun describeApk(pm: PackageManager, path: String, obj: JSONObject) {
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PERMISSIONS or PackageManager.MATCH_DISABLED_COMPONENTS
        val info = pm.getPackageArchiveInfo(path, flags) ?: run { obj.put("error", "unparseable"); return }
        obj.put("package", info.packageName).put("versionName", info.versionName)
            .put("sharedUserId", info.sharedUserId)
        info.requestedPermissions?.let { obj.put("uses", JSONArray(it.toList())) }
        info.permissions?.let { perms ->
            obj.put("defines", JSONArray(perms.map { JSONObject().put("name", it.name).put("protection", it.protectionLevel) }))
        }
        fun comps(key: String, list: Array<out android.content.pm.ComponentInfo>?, perm: (android.content.pm.ComponentInfo) -> String?) {
            list ?: return
            obj.put(key, JSONArray(list.map { c ->
                JSONObject().put("name", c.name).put("exported", c.exported).put("enabled", c.enabled).put("permission", perm(c))
            }))
        }
        comps("activities", info.activities) { (it as android.content.pm.ActivityInfo).permission }
        comps("services", info.services) { (it as android.content.pm.ServiceInfo).permission }
        comps("receivers", info.receivers) { (it as android.content.pm.ActivityInfo).permission }
        info.providers?.let { list ->
            obj.put("providers", JSONArray(list.map { p ->
                JSONObject().put("name", p.name).put("authority", p.authority).put("exported", p.exported)
                    .put("read", p.readPermission).put("write", p.writePermission).put("grantUri", p.grantUriPermissions)
            }))
        }
    }

    // ── HTTP helpers ──

    private fun indexHtml(): String {
        val t = enc(token)
        fun link(href: String, text: String) = "<li><a href=\"$href${if (href.contains('?')) "&" else "?"}t=$t\">$text</a></li>"
        return buildString {
            append("<!DOCTYPE html><html><head><meta charset=utf-8><title>OAL system dump</title></head><body>")
            append("<h1>OpenAutoLink system dump (read-only)</h1><ul>")
            append(link("/inventory.tsv", "inventory.tsv: every file under the system partitions"))
            append(link("/apks.json", "apks.json: every system APK with its exported components"))
            append(link("/zip?p=${enc("/system/etc/init")}", "zip of /system/etc/init"))
            append(link("/zip?p=${enc("/vendor/etc/init")}", "zip of /vendor/etc/init"))
            COMMANDS.keys.forEach { append(link("/cmd?c=${enc(it)}", "command: $it")) }
            append("</ul><p>/file?p=PATH and /zip?p=DIR serve anything readable under: ")
            append(roots.joinToString(", ")).append("</p></body></html>")
        }
    }

    private fun respondText(out: OutputStream, code: Int, text: String) =
        respond(out, code, "text/plain; charset=utf-8") { it.write(text.toByteArray()) }

    private inline fun respond(out: OutputStream, code: Int, type: String, extraHeader: String? = null, body: (OutputStream) -> Unit) {
        val status = when (code) { 200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; else -> "Error" }
        val head = StringBuilder("HTTP/1.0 $code $status\r\nContent-Type: $type\r\nConnection: close\r\nCache-Control: no-store\r\n")
        if (extraHeader != null) head.append(extraHeader).append("\r\n")
        head.append("\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        body(out)
        out.flush()
    }

    companion object {
        private const val TAG = "SystemDump"
        const val DEFAULT_PORT = 8765
        private const val MAX_DEPTH = 24
        private const val TOKEN_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

        val DEFAULT_ROOTS = listOf(
            "/system", "/system_ext", "/product", "/vendor", "/odm", "/apex",
            "/vendor_dlkm", "/odm_dlkm", "/system_dlkm", "/oem",
        )
        val DEFAULT_EXTRA_FILES = setOf(
            "/proc/version", "/proc/cmdline", "/proc/mounts", "/proc/filesystems",
            "/proc/self/attr/current", "/proc/self/status", "/sys/fs/selinux/enforce",
        )

        /** Fixed commands only; no user input reaches a shell. */
        val COMMANDS: Map<String, List<String>> = linkedMapOf(
            "getprop" to listOf("getprop"),
            "id" to listOf("id"),
            "service-list" to listOf("service", "list"),
            "cmd-list" to listOf("cmd", "-l"),
            "ps" to listOf("ps", "-A", "-Z"),
            "mounts" to listOf("mount"),
            "uname" to listOf("uname", "-a"),
        )

        /** File types copied by push mode: apps, framework code, scripts and config. */
        val PUSH_EXTENSIONS = listOf(".apk", ".jar", ".sh", ".rc", ".prop", ".cil", ".conf", ".json", ".xml", ".cfg", ".ini", ".txt")

        fun newToken(length: Int = 10): String {
            val rnd = SecureRandom()
            return (1..length).map { TOKEN_ALPHABET[rnd.nextInt(TOKEN_ALPHABET.length)] }.joinToString("")
        }

        internal fun splitTarget(target: String): Pair<String, Map<String, String>> {
            val q = target.indexOf('?')
            if (q < 0) return target to emptyMap()
            val params = target.substring(q + 1).split('&').filter { it.isNotEmpty() }.associate { pair ->
                val eq = pair.indexOf('=')
                val k = if (eq < 0) pair else pair.substring(0, eq)
                val v = if (eq < 0) "" else pair.substring(eq + 1)
                dec(k) to dec(v)
            }
            return target.substring(0, q) to params
        }

        private fun dec(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        /** IPv4 addresses the server can be reached on, e.g. "ap_br_swlan0 10.206.241.145". */
        fun reachableAddresses(): List<Pair<String, String>> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { nif ->
                nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nif.name to it.hostAddress.orEmpty() }
            }
        }.getOrDefault(emptyList())
    }
}

/** Process-wide holder so the server survives screen changes. */
object SystemDumpHolder {
    @Volatile var current: SystemDumpServer? = null
    @Volatile var push: SystemDumpServer.PushProgress? = null
    @Volatile var pushing = false
    @Volatile var lastHost = ""
    @Volatile var lastPort = "9000"
}
