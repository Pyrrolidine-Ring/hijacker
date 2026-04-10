package com.hijacker;

import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;

import static com.hijacker.MainActivity.debug;
import static com.hijacker.MainActivity.disable_monMode;
import static com.hijacker.MainActivity.enable_monMode;
import static com.hijacker.MainActivity.iface;
import static com.hijacker.MainActivity.monCheckCmd;
import static com.hijacker.Shell.getFreeShell;
import static com.hijacker.Shell.runOne;

/**
 * Wi‑Fi monitor mode for Hijacker’s capture path. Idempotency uses an explicit root shell check command
 * ({@link MainActivity#monCheckCmd}): <strong>exit status 0 means monitor mode is active</strong>, any other
 * exit code means not (or the check failed — we treat as “not sure” and still run enable/disable when needed).
 */
final class MonitorMode{

    private static final long PROBE_CACHE_TTL_MS = 400L;
    private static volatile long probeCacheAtMs;
    /** Cached tri-state: {@code null} = unknown / no command; {@code true} = exit 0; {@code false} = non-zero exit. */
    private static volatile Boolean probeCacheInMon;

    /** Last exit code from {@link #monCheckCmd}, or {@link Integer#MIN_VALUE} if not run. For Settings UI. */
    static volatile int lastMonCheckExit = Integer.MIN_VALUE;

    private MonitorMode(){}

    /** Replace {@code ${IFACE}} with {@link MainActivity#iface} or {@code wlan0}. */
    private static String expandDisableCommand(String cmd){
        if(cmd == null) return null;
        String ifc = iface;
        if(ifc == null || ifc.trim().isEmpty()) ifc = "wlan0";
        return cmd.replace("${IFACE}", ifc);
    }

    private static void runDisableMonCmd(){
        if(disable_monMode == null) return;
        String t = disable_monMode.trim();
        if(t.isEmpty()) return;
        runOne(expandDisableCommand(t));
    }

    static void invalidateProbeCache(){
        probeCacheAtMs = 0L;
        probeCacheInMon = null;
    }

    /**
     * Run {@link MainActivity#monCheckCmd} under the pooled root shell; capture exit status of that command only.
     *
     * @return {@code true} if exit 0 (in monitor), {@code false} if non-zero, {@code null} if no command or parse error
     */
    static Boolean probeInMonitorMode(){
        long now = System.currentTimeMillis();
        if(now - probeCacheAtMs < PROBE_CACHE_TTL_MS && probeCacheInMon != null){
            return probeCacheInMon;
        }
        if(monCheckCmd == null || monCheckCmd.trim().isEmpty()){
            lastMonCheckExit = Integer.MIN_VALUE;
            probeCacheAtMs = now;
            probeCacheInMon = null;
            return null;
        }
        Shell shell = getFreeShell();
        try{
            String end = "HJ_MCHK_" + System.nanoTime();
            /*
             * Run user check, then always print exit code (do not use && so a failing check still prints $?).
             */
            shell.run(monCheckCmd.trim() + "; echo HJEXIT_$?; echo " + end);
            BufferedReader out = shell.getShell_out();
            Integer exitParsed = null;
            String line;
            while(true){
                line = out.readLine();
                if(line == null) break;
                if(line.equals(end)) break;
                if(line.startsWith("HJEXIT_")){
                    try{
                        exitParsed = Integer.parseInt(line.substring("HJEXIT_".length()).trim());
                    }catch(NumberFormatException ignored){
                        exitParsed = null;
                    }
                }
            }
            if(exitParsed == null){
                lastMonCheckExit = Integer.MIN_VALUE;
                probeCacheAtMs = now;
                probeCacheInMon = null;
                return null;
            }
            lastMonCheckExit = exitParsed;
            boolean inMon = exitParsed == 0;
            probeCacheAtMs = now;
            probeCacheInMon = inMon;
            return inMon;
        }catch(IOException e){
            if(debug) Log.d("HIJACKER/Mon", "probe read failed: " + e.getMessage());
            lastMonCheckExit = Integer.MIN_VALUE;
            probeCacheAtMs = now;
            probeCacheInMon = null;
            return null;
        }finally{
            shell.done();
        }
    }

    static void ensureMonitorModeBeforeCapture(){
        Boolean inMon = probeInMonitorMode();
        if(Boolean.TRUE.equals(inMon)){
            if(debug) Log.d("HIJACKER/Mon", "mon_check exit 0; skip enable_monMode");
            return;
        }
        if(debug) Log.d("HIJACKER/Mon", "enable_monMode (inMon=" + inMon + " exit=" + lastMonCheckExit + ')');
        runOne(enable_monMode);
        invalidateProbeCache();
    }

    static void ensureDisabledForExit(){
        if(disable_monMode == null || disable_monMode.trim().isEmpty()) return;
        Boolean inMon = probeInMonitorMode();
        if(Boolean.FALSE.equals(inMon)){
            if(debug) Log.d("HIJACKER/Mon", "mon_check non-zero; skip disable_monMode");
            return;
        }
        if(debug) Log.d("HIJACKER/Mon", "disable_monMode (inMon=" + inMon + " exit=" + lastMonCheckExit + ')');
        runDisableMonCmd();
        invalidateProbeCache();
    }

    /**
     * After killing airodump, always run {@link MainActivity#disable_monMode} when configured.
     * {@link #ensureDisabledForExit()} can skip when {@code mon_check} exits non-zero even though the
     * driver is still in monitor mode or the netdev is gone — leaving {@code wlan0} missing until reboot.
     */
    static void ensureDisabledAfterAirodumpStop(){
        if(disable_monMode == null || disable_monMode.trim().isEmpty()) return;
        if(debug) Log.d("HIJACKER/Mon", "restore managed mode after airodump stop");
        runDisableMonCmd();
        invalidateProbeCache();
    }
}
