package com.hijacker;

import android.util.Log;

import java.io.BufferedReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.hijacker.MainActivity.debug;
import static com.hijacker.MainActivity.disable_monMode;
import static com.hijacker.MainActivity.enable_monMode;
import static com.hijacker.MainActivity.getLastLine;
import static com.hijacker.Shell.getFreeShell;
import static com.hijacker.Shell.runOne;

/**
 * Wi‑Fi monitor mode for Hijacker’s capture path ({@link Airodump}, NetHunter chroot or bundled tools).
 * <p>
 * Hijacker is a wireless security / lab tool: packet capture, handshakes, and attacks assume
 * {@link MainActivity#iface} can be placed in monitor mode via user‑configured root commands
 * ({@code enable_monMode} / {@code disable_monMode}, often Broadcom {@code con_mode} sysfs).
 * </p>
 * <p>
 * Operations are <strong>idempotent when we can read sysfs</strong>: the enable command string is parsed
 * for {@code > /sys/.../con_mode}; we {@code cat} that path and skip enable/disable if already at the
 * target value. Removes redundant {@code su} work and avoids re‑toggling mon before each NH
 * {@code execSuC}. If no path is inferred, behavior matches legacy unconditional {@link Shell#runOne(String)}.
 * </p>
 */
final class MonitorMode{

    private static final Pattern ECHO_DIGIT = Pattern.compile("echo\\s+[\"']?(\\d+)[\"']?");
    private static final Pattern REDIRECT_SYSFS = Pattern.compile(">\\s*(/sys/\\S+)");

    private static final long PROBE_CACHE_TTL_MS = 400L;
    private static volatile long probeCacheAtMs;
    private static volatile Integer probeCacheValue;

    private MonitorMode(){}

    static void invalidateProbeCache(){
        probeCacheAtMs = 0L;
        probeCacheValue = null;
    }

    static String sysfsProbePath(){
        if(enable_monMode == null || enable_monMode.isEmpty()) return null;
        Matcher m = REDIRECT_SYSFS.matcher(enable_monMode);
        if(m.find()) return m.group(1);
        return null;
    }

    static int expectedMonitorConModeValue(){
        if(enable_monMode == null) return 4;
        Matcher m = ECHO_DIGIT.matcher(enable_monMode);
        if(m.find()) return Integer.parseInt(m.group(1));
        return 4;
    }

    static int expectedStationConModeValue(){
        if(disable_monMode == null) return 0;
        Matcher m = ECHO_DIGIT.matcher(disable_monMode);
        if(m.find()) return Integer.parseInt(m.group(1));
        return 0;
    }

    /**
     * Current {@code con_mode} (or null). Short TTL cache avoids double {@code su} on the same UI tick.
     */
    static Integer probeConModeValue(){
        long now = System.currentTimeMillis();
        if(now - probeCacheAtMs < PROBE_CACHE_TTL_MS && probeCacheValue != null){
            return probeCacheValue;
        }
        String path = sysfsProbePath();
        if(path == null){
            probeCacheAtMs = now;
            probeCacheValue = null;
            return null;
        }
        Shell shell = getFreeShell();
        try{
            String end = "HJ_MON_" + System.nanoTime();
            shell.run("cat " + path + " 2>/dev/null; echo " + end);
            BufferedReader out = shell.getShell_out();
            String last = getLastLine(out, end);
            if(last == null || last.equals(end) || last.trim().isEmpty()){
                probeCacheAtMs = now;
                probeCacheValue = null;
                return null;
            }
            String tok = last.trim().split("\\s+")[0];
            int v = Integer.parseInt(tok);
            probeCacheAtMs = now;
            probeCacheValue = v;
            return v;
        }catch(NumberFormatException e){
            probeCacheAtMs = now;
            probeCacheValue = null;
            return null;
        }finally{
            shell.done();
        }
    }

    static void ensureMonitorModeBeforeCapture(){
        int want = expectedMonitorConModeValue();
        Integer now = probeConModeValue();
        if(now != null && now == want){
            if(debug) Log.d("HIJACKER/Mon", "con_mode=" + now + " already monitor target; skip enable_monMode");
            return;
        }
        if(debug) Log.d("HIJACKER/Mon", "enable_monMode (probe=" + now + " want=" + want + ')');
        runOne(enable_monMode);
        invalidateProbeCache();
    }

    static void ensureDisabledForExit(){
        if(disable_monMode == null || disable_monMode.isEmpty()) return;
        int station = expectedStationConModeValue();
        Integer now = probeConModeValue();
        if(now != null && now == station){
            if(debug) Log.d("HIJACKER/Mon", "con_mode=" + now + " already station target; skip disable_monMode");
            return;
        }
        if(debug) Log.d("HIJACKER/Mon", "disable_monMode (probe=" + now + " want=" + station + ')');
        runOne(disable_monMode);
        invalidateProbeCache();
    }
}
