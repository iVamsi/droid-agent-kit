package com.droidagentkit.network

import com.droidagentkit.core.ShellQuote

/**
 * Manages the device's global HTTP proxy (`settings global http_proxy`) around an interception
 * session. The prior value is saved before we install our own proxy and restored on every
 * terminal path (success, cancel, timeout, crash) by the managed-job cleanup hook.
 *
 * Android uses the sentinel `:none` to mean "no proxy"; an empty value is treated the same way.
 * All commands are built here and executed through [NetworkCommandExecutor] so the controller is
 * hermetically testable.
 */
class ProxyController(
    private val adbPath: String,
) {
    /** Read the current global proxy. Returns null when no proxy is set. */
    fun readProxy(
        exec: NetworkCommandExecutor,
        serial: String,
    ): String? {
        val out =
            runCatching {
                exec.run(listOf(adbPath, "-s", serial, "shell", "settings", "get", "global", "http_proxy"))
            }.getOrDefault(ByteArray(0))
        return String(out).trim().takeIf { it.isNotBlank() && it != ":none" }
    }

    /** Save the prior proxy and install [host]:[port] as the device global proxy. */
    fun installProxy(
        exec: NetworkCommandExecutor,
        serial: String,
        host: String,
        port: Int,
    ): ProxySnapshot {
        val prior = readProxy(exec, serial)
        val proxy = "$host:$port"
        putProxy(exec, serial, proxy)
        return ProxySnapshot(priorProxy = prior, installedProxy = proxy)
    }

    /**
     * Restore the prior proxy (or clear it), retrying once and verifying the result.
     * Returns a non-null error message when verification fails after retries.
     */
    fun restoreProxy(
        exec: NetworkCommandExecutor,
        serial: String,
        priorProxy: String?,
    ): String? {
        // The prior value was read from the device. It is not a proxy just because settings
        // returned it: a value with shell metacharacters would run as a second command when adb
        // rejoins the argv. Anything that is not a single proxy token is cleared instead.
        val restoring = priorProxy?.takeIf { SAFE_PROXY.matches(it) }
        val expected = restoring
        repeat(2) { attempt ->
            try {
                putProxy(exec, serial, restoring ?: ":none")
            } catch (error: Exception) {
                if (attempt == 1) return "proxy-restore-failed: ${error.message}"
                return@repeat
            }
            val current = readProxy(exec, serial)
            if (current == expected) return null
            if (attempt == 1) {
                return "proxy-restore-unverified: expected '${expected ?: ":none"}' but device reports '${current ?: ":none"}'"
            }
        }
        return "proxy-restore-unverified"
    }

    private companion object {
        val SAFE_PROXY = Regex("^[A-Za-z0-9._:\\[\\]]{1,200}$")
    }

    /**
     * `adb shell` rejoins arguments and re-parses them. The proxy value is the only one that is
     * not a fixed word, so it is single-quoted, and it has to match [SAFE_PROXY] first.
     */
    private fun putProxy(
        exec: NetworkCommandExecutor,
        serial: String,
        value: String,
    ) {
        val safe = if (SAFE_PROXY.matches(value)) value else ":none"
        exec.run(
            listOf(adbPath, "-s", serial, "shell", "settings", "put", "global", "http_proxy", ShellQuote.quote(safe)),
        )
    }

    /** True when a leftover global HTTP proxy is set (useful as a preflight warning). */
    fun hasLeftoverProxy(
        exec: NetworkCommandExecutor,
        serial: String,
    ): Boolean = readProxy(exec, serial) != null
}
