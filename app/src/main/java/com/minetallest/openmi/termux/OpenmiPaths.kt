package com.minetallest.openmi.termux

import android.content.Context
import android.os.Build
import com.minetallest.openmi.BuildConfig
import java.io.File

/** Active execution runtime resolved by [OpenmiPaths]. */
enum class ShellMode {
    NATIVE_TERMUX,
    ANDROID_SH,
}

/**
 * Canonical filesystem paths, shell resolution, and environment builders
 * for Openmi's on-device native Termux Linux runtime.
 *
 * Resolution priority:
 * 1. **Primary — Native Termux prefix:** `files/usr/bin/{bash,sh,login}` (when extracted & patched).
 * 2. **Fallback — Android `/system/bin/sh`** (before bootstrap setup or when user skips setup).
 */
class OpenmiPaths(context: Context) {
    val appPackage: String = context.packageName
    val termuxPrefixAppId: String = BuildConfig.TERMUX_PREFIX_APP_ID
    val filesDir: File = context.filesDir
    /** Root folder containing the on-device Linux runtime (`usr`, `home`, `tmp`). */
    val linuxRootDir: File = filesDir
    val nativeLibDir: File = File(context.applicationInfo.nativeLibraryDir)

    // Primary Native Termux prefix paths (in-place patched to TERMUX_PREFIX_APP_ID)
    val prefixDir: File = File(filesDir, "usr")
    val stagingPrefixDir: File = File(filesDir, "usr-staging")
    val binDir: File = File(prefixDir, "bin")
    val libDir: File = File(prefixDir, "lib")
    val etcDir: File = File(prefixDir, "etc")
    val prefixTmpDir: File = File(prefixDir, "tmp")
    val tmpDir: File = File(filesDir, "tmp")
    val homeDir: File = File(filesDir, "home")
    val projectsDir: File = File(homeDir, "projects")
    val memoryFile: File = File(homeDir, ".openmi_memory.md")

    val bashFile: File = File(binDir, "bash")
    val shFile: File = File(binDir, "sh")
    val loginFile: File = File(binDir, "login")
    val devPackMarkerFile: File = File(prefixDir, ".openmi_dev_pack_installed")
    val devPackStateFile: File = File(prefixDir, ".openmi_dev_pack_state.json")

    /**
     * Resolves Termux's `libtermux-exec` preload library so upstream shebangs like
     * `#!/usr/bin/env bash` and `#!/bin/sh` are transparently redirected to `$PREFIX/bin`.
     */
    val termuxExecPreloadLib: File?
        get() = listOf(
            File(libDir, "libtermux-exec-ld-preload.so"),
            File(libDir, "libtermux-exec.so"),
        ).firstOrNull { it.exists() }

    fun ensureBaseDirs() {
        homeDir.mkdirs()
        projectsDir.mkdirs()
        tmpDir.mkdirs()
        if (prefixDir.exists()) {
            prefixTmpDir.mkdirs()
        }
    }

    val isTermuxPatchCompatible: Boolean
        get() = termuxPrefixAppId.length == TermuxPathPatcher.TERMUX_PACKAGE.length &&
            termuxPrefixAppId.all { it.code in 0x21..0x7E && it != '/' }

    /** True when a Termux shell binary is present under `files/usr/bin`. */
    val isTermuxPrefixPresent: Boolean
        get() = (bashFile.exists() && bashFile.canExecute()) ||
            (shFile.exists() && shFile.canExecute()) ||
            (loginFile.exists() && loginFile.canExecute())

    /** True when the primary native Termux prefix is extracted and in-place patched. */
    val isNativeTermuxInstalled: Boolean
        get() = isTermuxPrefixPresent && TermuxPathPatcher.isPatched(prefixDir, termuxPrefixAppId)

    /** True when the required AI Dev Pack (git, curl, jq, python, node, ripgrep) is installed. */
    val isAiDevPackInstalled: Boolean
        get() = isNativeTermuxInstalled && (
            devPackMarkerFile.isFile ||
                REQUIRED_DEV_PACK_BINS.all { bin ->
                    val f = File(binDir, bin)
                    f.exists() && f.canExecute()
                }
            )

    /** True when the core native Termux Linux prefix is ready to enter the app. */
    val isCoreLinuxSetupReady: Boolean
        get() = isNativeTermuxInstalled

    /** True when both native Termux and the AI Dev Pack are installed/settled. */
    val isFullLinuxSetupReady: Boolean
        get() = isNativeTermuxInstalled && isAiDevPackInstalled

    val isBootstrapInstalled: Boolean
        get() = isNativeTermuxInstalled

    fun resolveShellMode(): ShellMode =
        if (isNativeTermuxInstalled) ShellMode.NATIVE_TERMUX else ShellMode.ANDROID_SH

    val activeShellMode: ShellMode
        get() = resolveShellMode()

    val installedDistroId: String
        get() = if (isNativeTermuxInstalled) "termux" else ""

    val nativeTermuxShellPath: String
        get() = when {
            bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
            shFile.exists() && shFile.canExecute() -> shFile.absolutePath
            loginFile.exists() && loginFile.canExecute() -> loginFile.absolutePath
            else -> "/system/bin/sh"
        }

    val interactiveShellPath: String
        get() = when (activeShellMode) {
            ShellMode.NATIVE_TERMUX -> when {
                loginFile.exists() && loginFile.canExecute() -> loginFile.absolutePath
                bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
                shFile.exists() && shFile.canExecute() -> shFile.absolutePath
                else -> "/system/bin/sh"
            }
            ShellMode.ANDROID_SH -> "/system/bin/sh"
        }

    val commandShellPath: String
        get() = when (activeShellMode) {
            ShellMode.NATIVE_TERMUX -> nativeTermuxShellPath
            ShellMode.ANDROID_SH -> "/system/bin/sh"
        }

    /** Returns the native Termux `rg` (ripgrep) binary if installed and executable. */
    val nativeRipgrepBin: File?
        get() = File(binDir, "rg").takeIf { isNativeTermuxInstalled && it.isFile && it.canExecute() }

    /** Maps Android primary ABI to Termux arch name (`aarch64`, `arm`, `x86_64`, `i686`). */
    val termuxArch: String
        get() {
            for (abi in Build.SUPPORTED_ABIS) {
                when (abi) {
                    "arm64-v8a" -> return "aarch64"
                    "armeabi-v7a" -> return "arm"
                    "x86_64" -> return "x86_64"
                    "x86" -> return "i686"
                }
            }
            return "aarch64"
        }

    /** Environment variables for direct execution against the native Termux prefix. */
    fun buildNativeTermuxEnvMap(): Map<String, String> {
        ensureBaseDirs()
        prefixTmpDir.mkdirs()
        val env = LinkedHashMap<String, String>()
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["HOME"] = homeDir.absolutePath
        env["PREFIX"] = prefixDir.absolutePath
        env["TMPDIR"] = prefixTmpDir.absolutePath
        env["LANG"] = "en_US.UTF-8"
        env["SHELL"] = nativeTermuxShellPath
        env["PATH"] = binDir.absolutePath
        env["LD_LIBRARY_PATH"] = libDir.absolutePath
        termuxExecPreloadLib?.let { env["LD_PRELOAD"] = it.absolutePath }
        env["TERMUX_VERSION"] = "openmi-1.0.0"
        env["TERMUX_APP_PACKAGE"] = appPackage
        env["OPENMI_ANDROID"] = "1"
        env["OPENMI_SHELL_MODE"] = "native_termux"
        env["OPENMI_WORKSPACE"] = projectsDir.absolutePath
        System.getenv("ANDROID_ROOT")?.let { env["ANDROID_ROOT"] = it }
        System.getenv("ANDROID_DATA")?.let { env["ANDROID_DATA"] = it }
        System.getenv("EXTERNAL_STORAGE")?.let { env["EXTERNAL_STORAGE"] = it }
        return env
    }

    fun buildEnvironmentMap(): Map<String, String> = when (activeShellMode) {
        ShellMode.NATIVE_TERMUX -> buildNativeTermuxEnvMap()
        ShellMode.ANDROID_SH -> {
            ensureBaseDirs()
            val env = LinkedHashMap<String, String>()
            val existingPath = System.getenv("PATH") ?: "/system/bin:/system/xbin"
            env["TERM"] = "xterm-256color"
            env["COLORTERM"] = "truecolor"
            env["HOME"] = homeDir.absolutePath
            env["TMPDIR"] = tmpDir.absolutePath
            env["LANG"] = "en_US.UTF-8"
            env["SHELL"] = "/system/bin/sh"
            env["PATH"] = existingPath
            env["OPENMI_ANDROID"] = "1"
            env["OPENMI_SHELL_MODE"] = "android_sh"
            env["OPENMI_WORKSPACE"] = projectsDir.absolutePath
            System.getenv("ANDROID_ROOT")?.let { env["ANDROID_ROOT"] = it }
            System.getenv("ANDROID_DATA")?.let { env["ANDROID_DATA"] = it }
            System.getenv("EXTERNAL_STORAGE")?.let { env["EXTERNAL_STORAGE"] = it }
            env
        }
    }

    fun buildEnvironmentArray(): Array<String> =
        buildEnvironmentMap().entries.map { "${it.key}=${it.value}" }.toTypedArray()

    companion object {
        val REQUIRED_DEV_PACK_BINS: List<String> = listOf("git", "curl", "jq", "rg", "node", "python")
    }
}
