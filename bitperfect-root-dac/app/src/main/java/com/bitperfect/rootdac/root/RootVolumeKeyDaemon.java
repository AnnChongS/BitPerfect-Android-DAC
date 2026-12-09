package com.bitperfect.rootdac.root;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Out-of-process uid=0 daemon launched via `su -c "CLASSPATH=<apk> exec app_process64 ..."`.
 * Loads libbitperfect_volkey.so (pure C, zero libc++_shared dependency) and runs the safe
 * evdev + uinput volume-key interceptor loop (works Screen-ON & Screen-OFF).
 */
public final class RootVolumeKeyDaemon {

    private static final String SO_NAME = "libbitperfect_volkey.so";
    private static final String ZIP_ENTRY = "lib/arm64-v8a/" + SO_NAME;

    private static native int nativeRunEvdevLoop();

    public static void main(String[] args) {
        if (args == null || args.length < 1 || args[0] == null || args[0].isEmpty()) {
            System.out.println("ERR MISSING_APK_PATH");
            System.out.flush();
            System.exit(1);
            return;
        }
        String apkPath = args[0];
        String nativeLibDir = (args.length >= 2 && args[1] != null) ? args[1] : "";

        try {
            loadNativeLibrary(apkPath, nativeLibDir);
        } catch (Throwable t) {
            System.err.println("Failed to load " + SO_NAME + ": " + t);
            System.out.println("ERR LOAD_LIB_FAILED");
            System.out.flush();
            System.exit(3);
            return;
        }

        int rc = nativeRunEvdevLoop();
        System.exit(rc);
    }

    private static void loadNativeLibrary(String apkPath, String nativeLibDir) throws Exception {
        // Tier 1: Extracted nativeLibraryDir (if installed with extractNativeLibs=true)
        if (!nativeLibDir.isEmpty()) {
            File extracted = new File(nativeLibDir, SO_NAME);
            if (extracted.isFile() && extracted.canRead()) {
                System.load(extracted.getAbsolutePath());
                return;
            }
        }

        // Tier 2: Direct zero-copy bionic zip-entry mmap from 16KB-aligned ZIP_STORED APK
        try {
            System.load(apkPath + "!/" + ZIP_ENTRY);
            return;
        } catch (UnsatisfiedLinkError directErr) {
            System.err.println("Direct APK dlopen fallback: " + directErr.getMessage());
        }

        // Tier 3: Temporary extract into /data/local/tmp + immediate unlink after dlopen
        File tmpFile = new File("/data/local/tmp/.bitperfect_volkey_" + android.os.Process.myPid() + ".so");
        try (ZipFile zf = new ZipFile(apkPath)) {
            ZipEntry entry = zf.getEntry(ZIP_ENTRY);
            if (entry == null) {
                throw new IllegalStateException("Missing " + ZIP_ENTRY + " in APK");
            }
            try (InputStream in = zf.getInputStream(entry);
                 FileOutputStream out = new FileOutputStream(tmpFile)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }
        }
        tmpFile.setReadable(true, true);
        tmpFile.setExecutable(true, true);
        try {
            System.load(tmpFile.getAbsolutePath());
        } finally {
            // Safe to unlink immediately on Linux after dlopen() maps the inode
            // noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
        }
    }
}
