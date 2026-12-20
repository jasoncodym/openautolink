package com.openautolink.app.diagnostics

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Fork addition: read-only kernel-feasibility recon for the owner's own head unit.
 *
 * Collects the facts that decide whether a known local-kernel vulnerability class is even
 * reachable from this app's sandbox, before any attempt is made:
 *  - the kernel config flags that gate the bug (from /proc/config.gz, if readable),
 *  - the sandbox limits (SELinux mode, seccomp, capabilities),
 *  - pointer-leak protection (kptr_restrict, kallsyms, dmesg_restrict).
 *
 * It reads only. It triggers nothing and changes nothing.
 */
object KernelRecon {

    /** Config flags that matter for the posix-cpu-timers UAF (CVE-2025-38352) and for exploitability in general. */
    private val CONFIG_KEYS = listOf(
        "CONFIG_POSIX_CPU_TIMERS_TASK_WORK", // if =y, the CVE-2025-38352 path is not exploitable
        "CONFIG_POSIX_TIMERS",
        "CONFIG_PREEMPT",
        "CONFIG_PREEMPT_RT",
        "CONFIG_ARM64_MTE",                  // memory tagging — kills many UAF exploits
        "CONFIG_KASAN",
        "CONFIG_SLAB_FREELIST_HARDENED",
        "CONFIG_SLAB_FREELIST_RANDOM",
        "CONFIG_RANDOMIZE_BASE",             // KASLR
        "CONFIG_ARM64_PTR_AUTH",
        "CONFIG_ARM64_BTI",
        "CONFIG_CFI_CLANG",
        "CONFIG_SHADOW_CALL_STACK",
        "CONFIG_KALLSYMS_ALL",
        "CONFIG_DEBUG_LIST",
        "CONFIG_HARDENED_USERCOPY",
        "CONFIG_PARAVIRT",                   // guest-under-hypervisor hints
        "CONFIG_KVM_GUEST",
    )

    private val SYSCTL_FILES = listOf(
        "/proc/sys/kernel/kptr_restrict",
        "/proc/sys/kernel/dmesg_restrict",
        "/proc/sys/kernel/perf_event_paranoid",
        "/proc/sys/kernel/unprivileged_bpf_disabled",
        "/proc/sys/kernel/yama/ptrace_scope",
        "/proc/sys/vm/mmap_min_addr",
        "/proc/sys/vm/unprivileged_userfaultfd",
    )

    data class Report(
        val verdict: String,
        val text: String,
        /** Raw bytes of the live SELinux policy, if the sandbox could read it. Null otherwise. */
        val policyBytes: ByteArray? = null,
    )

    /** Candidate locations for the loaded SELinux policy, most authoritative first. */
    private val POLICY_PATHS = listOf(
        "/sys/fs/selinux/policy",
        "/vendor/etc/selinux/precompiled_sepolicy",
        "/odm/etc/selinux/precompiled_sepolicy",
    )

    /** Read-only: the loaded policy decides whether adbd may reach an app-owned socket. */
    private fun readPolicy(sb: StringBuilder): ByteArray? {
        for (p in POLICY_PATHS) {
            val f = File(p)
            val bytes = runCatching { if (f.canRead()) f.readBytes() else null }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                sb.append("SELinux policy: ").append(p).append(" readable, ").append(bytes.size).append(" bytes\n")
                return bytes
            }
            sb.append("SELinux policy: ").append(p).append(" unreadable\n")
        }
        return null
    }

    fun run(): Report {
        val sb = StringBuilder()
        sb.append("Kernel recon at ").append(java.util.Date()).append("\n\n")

        // 1. Version
        val version = readText("/proc/version")?.trim() ?: "unreadable"
        sb.append("version: ").append(version).append('\n')
        sb.append("page size: ").append(runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(-1)).append('\n')
        sb.append('\n')

        // 2. Config
        val config = readConfig()
        var gateFlag: String? = null
        if (config == null) {
            sb.append("config: /proc/config.gz NOT readable (cannot confirm the gate flag from here)\n")
        } else {
            sb.append("config (").append(config.size).append(" lines read):\n")
            CONFIG_KEYS.forEach { k ->
                val v = config[k] ?: if (config.containsKey("# $k is not set")) "not set" else "absent"
                if (k == "CONFIG_POSIX_CPU_TIMERS_TASK_WORK") gateFlag = v
                sb.append("  ").append(k).append(" = ").append(v).append('\n')
            }
        }
        sb.append('\n')

        // 3. Sandbox limits
        sb.append("SELinux enforce: ").append(readText("/sys/fs/selinux/enforce")?.trim() ?: "unreadable").append('\n')
        val status = readText("/proc/self/status") ?: ""
        listOf("Seccomp", "Seccomp_filters", "CapEff", "CapBnd", "NoNewPrivs").forEach { field ->
            val line = status.lineSequence().firstOrNull { it.startsWith("$field:") }
            sb.append("  ").append(line?.trim() ?: "$field: unreadable").append('\n')
        }
        sb.append('\n')

        // 4. Leak protection
        SYSCTL_FILES.forEach { f -> sb.append(f).append(" = ").append(readText(f)?.trim() ?: "unreadable").append('\n') }
        val kallsyms = readText("/proc/kallsyms")?.lineSequence()?.firstOrNull()
        val kallsymsLeaks = kallsyms != null && !kallsyms.startsWith("0000000000000000")
        sb.append("kallsyms first line: ").append(kallsyms?.take(60) ?: "unreadable").append('\n')
        val policyBytes = readPolicy(sb)
        sb.append('\n')

        // Verdict
        val verdict = when {
            gateFlag == "y" ->
                "STOP: CONFIG_POSIX_CPU_TIMERS_TASK_WORK=y — CVE-2025-38352 is NOT exploitable on this kernel."
            config == null ->
                "INCONCLUSIVE: kernel config not readable from the app sandbox; the gate flag is unknown."
            gateFlag == "not set" || gateFlag == "absent" ->
                "WORTH INVESTIGATING: gate flag is off, so the CVE-2025-38352 path is not ruled out." +
                    (if (!kallsymsLeaks) " But kallsyms gives no pointer leak, so an info-leak primitive is still needed." else "")
            else -> "REVIEW: see the config and sandbox values above."
        }
        sb.append("VERDICT: ").append(verdict).append('\n')
        return Report(verdict, sb.toString(), policyBytes)
    }

    private fun readConfig(): Map<String, String>? = runCatching {
        val f = File("/proc/config.gz")
        if (!f.canRead()) return null
        val map = LinkedHashMap<String, String>()
        GZIPInputStream(f.inputStream()).bufferedReader().forEachLine { line ->
            when {
                line.startsWith("CONFIG_") && line.contains('=') -> {
                    val i = line.indexOf('='); map[line.substring(0, i)] = line.substring(i + 1)
                }
                line.startsWith("# CONFIG_") && line.endsWith(" is not set") -> map[line] = "not set"
            }
        }
        map
    }.getOrNull()

    private fun readText(path: String): String? = runCatching {
        val f = File(path)
        if (!f.canRead()) null else f.readText()
    }.getOrNull()
}
