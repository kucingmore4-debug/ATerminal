package lauz.dev.data.rootfs

import android.content.Context
import lauz.dev.data.rootfs.RootfsInstaller
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import java.io.File
import java.io.IOException

/**
 * Menjalankan perintah di Ubuntu lewat proot, baik sebagai
 * TerminalSession (PTY) maupun Process biasa (pipe stdin/stdout,
 * dipakai ACP agent dan installer).
 * Binary proot dan loader adalah libproot.so / libloader.so di
 * nativeLibraryDir (satu-satunya isi jniLibs selain libtermux.so dari
 * terminal-emulator).
 */
object ProotLauncher {

    /**
     * PATH guest, termasuk tempat installer agent menaruh binary dan
     * toolchain permanen /opt/toolchain (NDK + CMake/Ninja dari
     * Settings). Path toolchain selalu dicantumkan: bila belum
     * terpasang, foldernya tidak ada dan shell mengabaikannya.
     */
    @JvmField
    val GUEST_PATH: String =
        "/opt/toolchain/ndk/toolchains/llvm/prebuilt/linux-arm64/bin" +
            ":/opt/toolchain/ndk:/opt/toolchain/cmake/bin" +
            ":/root/.local/bin:/root/.opencode/bin:/root/.bun/bin" +
            ":/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    @JvmStatic
    @Throws(IOException::class)
    fun createSession(context: Context,
                      client: TerminalSessionClient): TerminalSession {
        val args = prootArgs(context, "/root",
            listOf("/bin/bash", "--login"))
        return TerminalSession(
            args[0],
            context.filesDir.absolutePath,
            args.toTypedArray(),
            prootEnv(context),
            5000, // transcript rows
            client)
    }

    /**
     * Jalankan perintah guest sebagai Process dengan pipe.
     * guestCommand adalah argv di dalam Ubuntu, mis.
     * ["/bin/bash", "-lc", "opencode acp"].
     */
    @JvmStatic
    @Throws(IOException::class)
    fun startProcess(context: Context, workDir: String?,
                     guestCommand: List<String>): Process {
        val args = prootArgs(context, workDir, guestCommand)
        val builder = ProcessBuilder(args)
        builder.directory(context.filesDir)
        for (entry in prootEnv(context)) {
            val split = entry.indexOf('=')
            builder.environment()[entry.substring(0, split)] =
                entry.substring(split + 1)
        }
        return builder.start()
    }

    @Throws(IOException::class)
    private fun prootArgs(context: Context, workDir: String?,
                          guestCommand: List<String>): List<String> {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libloader.so")
        if (!proot.exists() || !loader.exists()) {
            throw IOException("libproot.so/libloader.so not found in " +
                nativeDir + ". Make sure useLegacyPackaging is enabled.")
        }

        // Patch rootfs lama (group Android, prompt) tanpa reinstall.
        RootfsInstaller.ensureRuntimeConfig(context)

        val rootfs = RootfsInstaller.rootfsDir(context)
        val tmp = RootfsInstaller.tmpDir(context)
        if (!tmp.exists()) tmp.mkdirs()

        val args = mutableListOf(
            proot.absolutePath,
            "--kill-on-exit",
            "-0",               // fake root
            "--link2symlink",   // hardlink tidak selalu bisa di fs Android
            "-r", rootfs.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", tmp.absolutePath + ":/tmp",
            "-w", if (workDir.isNullOrEmpty()) "/root" else workDir,
            "/usr/bin/env", "-i",
            "HOME=/root",
            "USER=root",
            "LOGNAME=root",
            "HOSTNAME=ubuntu",
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "LANG=C.UTF-8",
            "PATH=" + GUEST_PATH)
        // ANDROID_NDK_* hanya bila NDK benar-benar terpasang, supaya
        // tool tidak menunjuk folder kosong. CMAKE_TOOLCHAIN_FILE
        // sengaja TIDAK diset lewat env: CMake menginisialisasi
        // variabel itu dari env, jadi semua build CMake (termasuk
        // proyek host Linux) ikut ke-cross-compile Android. Build
        // Android cukup pakai -DCMAKE_TOOLCHAIN_FILE=
        // $ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake
        if (File(rootfs, "opt/toolchain/ndk/ndk-build").isFile) {
            args.add("ANDROID_NDK_HOME=/opt/toolchain/ndk")
            args.add("ANDROID_NDK_ROOT=/opt/toolchain/ndk")
        }
        args.addAll(guestCommand)
        return args
    }

    private fun prootEnv(context: Context): Array<String> {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val loader = File(nativeDir, "libloader.so")
        val tmp = RootfsInstaller.tmpDir(context)
        return arrayOf(
            "PROOT_LOADER=" + loader.absolutePath,
            "PROOT_TMP_DIR=" + tmp.absolutePath,
            "TMPDIR=" + tmp.absolutePath,
            "HOME=" + context.filesDir.absolutePath,
            "TERM=xterm-256color")
    }
}
