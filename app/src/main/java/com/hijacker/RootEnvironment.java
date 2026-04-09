package com.hijacker;

import java.io.File;

/**
 * Detects common root layouts (SuperSU / Magisk / generic su) so first-run checks work on Android 15.
 */
final class RootEnvironment {
    private RootEnvironment() {}

    static boolean hasTypicalSuBinary() {
        return new File("/su").exists()
                || new File("/sbin/su").exists()
                || new File("/system/bin/su").exists()
                || new File("/system/xbin/su").exists()
                || new File("/vendor/bin/su").exists();
    }
}
