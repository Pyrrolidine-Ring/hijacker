package com.hijacker;

/*
    Copyright (C) 2016  Christos Kyriakopoylos

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <http://www.gnu.org/licenses/>
 */

import com.google.android.material.snackbar.Snackbar;
import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static com.hijacker.AP.getAPByMac;
import static com.hijacker.MainActivity.PROCESS_AIREPLAY;
import static com.hijacker.MainActivity.PROCESS_AIRODUMP;
import static com.hijacker.MainActivity.cmdAirodump;
import static com.hijacker.MainActivity.toolsFromNethunterChroot;
import static com.hijacker.MainActivity.always_cap;
import static com.hijacker.MainActivity.busybox;
import static com.hijacker.MainActivity.cap_dir;
import static com.hijacker.MainActivity.debug;
import static com.hijacker.MainActivity.delete_extra;
import static com.hijacker.MainActivity.enable_on_airodump;
import static com.hijacker.MainActivity.getLastLine;
import static com.hijacker.MainActivity.iface;
import static com.hijacker.MainActivity.last_action;
import static com.hijacker.MainActivity.notification;
import static com.hijacker.MainActivity.refreshState;
import static com.hijacker.MainActivity.rootView;
import static com.hijacker.MainActivity.runInHandler;
import static com.hijacker.MainActivity.menu;
import static com.hijacker.MainActivity.stopWPA;
import static com.hijacker.ST.getSTByMac;
import static com.hijacker.Shell.execSuC;
import static com.hijacker.Shell.getFreeShell;
import static com.hijacker.Shell.runOne;

class Airodump{
    /** CSI: ESC + control sequence (airodump-ncurses pollutes lines; breaks fixed-column JNI parse). */
    private static final Pattern TERMINAL_CSI7 = Pattern.compile("\u001B\\[[\\x30-\\x3F]*[\\x20-\\x2F]*[\\x40-\\x7E]");
    private static final Pattern TERMINAL_OSC = Pattern.compile("\u001B\\][^\u0007]*\u0007");
    /** If ESC is lost in the stream, erase-in-line fragments like {@code [0K} still shift columns. */
    private static final Pattern ORPHAN_ERASE_LINE = Pattern.compile("\\[[0-9;]*K");
    private static final Pattern ORPHAN_ERASE_DISP = Pattern.compile("\\[[0-9;]*J");

    static String stripAirodumpTerminalEscapes(String line){
        if(line == null || line.isEmpty()) return line;
        String s = TERMINAL_CSI7.matcher(line).replaceAll("");
        s = TERMINAL_OSC.matcher(s).replaceAll("");
        s = ORPHAN_ERASE_LINE.matcher(s).replaceAll("");
        s = ORPHAN_ERASE_DISP.matcher(s).replaceAll("");
        return s;
    }

    /**
     * Drain airodump's merged stdout/stderr into {@link #main(String, int)}.
     * Uses {@code \r} and {@code \n} as line boundaries — {@code readLine()} alone can block forever
     * on ncurses-style redraws.
     */
    /** Bumped on every {@link #stop(boolean)} and each {@link #start()} so stale workers exit after blocking in {@code execSuC}/prepare. */
    private static volatile int airodumpWorkerEpoch = 0;
    /** One-shot: next {@link #startInner} worker emits extra {@code HIJACKER/nhWatch} logs (NH Watch AP path). */
    private static volatile boolean nhWatchTraceNextWorker;

    private static void pumpAirodumpUiStream(InputStream rawIn, int layout, int workerEpoch) throws IOException{
        InputStreamReader isr = new InputStreamReader(rawIn, StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(1024);
        boolean nhFirstByteNoted = false;
        while(Airodump.isRunning() && workerEpoch == airodumpWorkerEpoch){
            int c = isr.read();
            if(c < 0) break;
            if(toolsFromNethunterChroot && !nhFirstByteNoted){
                nhFirstByteNoted = true;
                noteChrootAirodumpStreamAlive();
            }
            if(c == '\r' || c == '\n'){
                flushAirodumpUiLine(sb, layout);
            }else if(sb.length() < 32768){
                sb.append((char)c);
            }
        }
        flushAirodumpUiLine(sb, layout);
    }

    /** First byte from merged stdout/stderr: cancel NH watchdog without waiting for a full line (\\r/\\n). */
    private static void noteChrootAirodumpStreamAlive(){
        if(!toolsFromNethunterChroot || chrootStreamLatched) return;
        MainActivity.handler.removeCallbacks(chrootFirstOutputTimeoutRunnable);
        chrootStreamLatched = true;
        last_action = System.currentTimeMillis();
    }

    private static void flushAirodumpUiLine(StringBuilder sb, int layout){
        if(sb.length() == 0) return;
        if(toolsFromNethunterChroot && !chrootStreamLatched){
            noteChrootAirodumpStreamAlive();
        }
        main(stripAirodumpTerminalEscapes(sb.toString()), layout);
        sb.setLength(0);
    }

    /**
     * If {@link R.integer#nh_chroot_airodump_first_output_deadline_ms} is unavailable (e.g. tests), use this.
     */
    private static final int NH_CHROOT_FIRST_OUTPUT_FALLBACK_MS = 120_000;
    private static int channel = 0;
    private static boolean forWPA = false, forWEP = false;
    /** Written from main thread in {@link #startInner}; read from pump thread — must be visible across threads. */
    private static volatile boolean running = false;
    /** Set when first line is read from the chroot airodump stream. */
    private static volatile boolean chrootStreamLatched;
    /** Fires on main thread if chroot airodump produces no stdout before deadline; cancelled on first line. */
    private static final Runnable chrootFirstOutputTimeoutRunnable = new Runnable(){
        @Override
        public void run(){
            if(!toolsFromNethunterChroot || !running || chrootStreamLatched)
                return;
            MainActivity.dismissScanBusySnackbar();
            Context ctx = MainActivity.appContext;
            String title = ctx != null
                    ? ctx.getString(R.string.airodump_chroot_start_timeout)
                    : "Airodump chroot produced no output in time.";
            MainActivity.publishWatchdogError(title);
            MainActivity.stop(PROCESS_AIRODUMP);
        }
    };
    private static String mac = null;
    private static String capFile = null;
    final static Runnable cap_runnable = new Runnable(){
        @Override
        public void run(){
            /*
                This runnable will find the .cap file that is created by airodump and save it in capFile
                This gets called only if airodump is actually writing to a file
            */
            Shell shell = getFreeShell();
            try{
                Thread.sleep(1000);

                String file_prefix;
                if(forWPA) file_prefix = "/handshake";
                else if(forWEP) file_prefix = "/wep_ivs";
                else if(always_cap) file_prefix = "/cap";
                else throw new IllegalStateException("Airodump is not supposed to be writing to a file");

                shell.run("ls " + cap_dir + file_prefix + "*.cap; echo ENDOFLS");
                capFile = getLastLine(shell.getShell_out(), "ENDOFLS");

                if(capFile.equals("ENDOFLS")){
                    capFile = null;
                }else{
                    Snackbar.make(rootView, "Cap file is " + capFile, Snackbar.LENGTH_LONG).show();
                }
            }catch(InterruptedException ignored){
            }finally{
                shell.done();
            }
        }
    };
    static Thread cap_thread = new Thread(cap_runnable);

    static void reset(){
        stop(false);
        clearScanOptions();
    }

    /**
     * Reset BSSID/channel/capture flags without {@link #stop(boolean)}. Use when the caller already tore
     * the scan down (e.g. {@link MainActivity#main()} after {@link #stop(boolean)}) so autostart matches
     * toolbar {@link #start()} — one {@code stop} + spawn instead of {@link #reset()} + {@link #start()}
     * (two stops), which chained badly with NetHunter {@code killall}/su and produced immediate EOF.
     */
    static void clearScanOptions(){
        channel = 0;
        forWPA = false;
        forWEP = false;
        mac = null;
        capFile = null;
    }
    static void setChannel(int ch){
        if(isRunning()){
            Log.e("HIJACKER/Airodump", "Can't change settings while airodump is running");
            throw new IllegalStateException("Airodump is still running");
        }
        channel = ch;
    }
    static void setMac(String new_mac){
        if(isRunning()){
            Log.e("HIJACKER/Airodump", "Can't change settings while airodump is running");
            throw new IllegalStateException("Airodump is still running");
        }
        mac = new_mac;
    }
    static void setForWPA(boolean bool){
        if(isRunning()){
            Log.e("HIJACKER/Airodump", "Can't change settings while airodump is running");
            throw new IllegalStateException("Airodump is still running");
        }
        if(forWEP){
            Log.e("HIJACKER/Airodump", "Can't set forWPA when forWEP is enabled");
            throw new IllegalStateException("Tried to set forWPA when forWEP is enabled");
        }
        forWPA = bool;
    }
    static void setForWEP(boolean bool){
        if(isRunning()){
            Log.e("HIJACKER/Airodump", "Can't change setting while airodump is running");
            throw new IllegalStateException("Airodump is still running");
        }
        if(forWPA){
            Log.e("HIJACKER/Airodump", "Can't set forWEP when forWPA is enabled");
            throw new IllegalStateException("Tried to set forWEP when forWPA is enabled");
        }
        forWEP = bool;
    }
    static void setAP(AP ap){
        if(isRunning()){
            Log.e("HIJACKER/Airodump", "Can't change setting while airodump is running");
            throw new IllegalStateException("Airodump is still running");
        }
        mac = ap.mac;
        channel = ap.ch;
    }
    static int getChannel(){ return channel; }
    static String getMac(){ return mac; }
    static String getCapFile(){
        while(cap_thread.isAlive()){}
        return capFile;
    }
    static boolean writingToFile(){ return getCapFile()!=null; }
    static void startClean(){
        reset();
        start();
    }
    static void startClean(AP ap){
        reset();
        setAP(ap);
        start();
    }
    static void startClean(int ch){
        reset();
        setChannel(ch);
        start();
    }

    private static void scheduleChrootFirstOutputDeadline(){
        if(!toolsFromNethunterChroot) return;
        MainActivity.handler.removeCallbacks(chrootFirstOutputTimeoutRunnable);
        int ms = NH_CHROOT_FIRST_OUTPUT_FALLBACK_MS;
        if(MainActivity.appContext != null){
            ms = MainActivity.appContext.getResources().getInteger(R.integer.nh_chroot_airodump_first_output_deadline_ms);
        }
        MainActivity.handler.postDelayed(chrootFirstOutputTimeoutRunnable, ms);
    }

    static void start(){
        startInner(true);
    }

    /**
     * After {@link MainActivity#main()}: {@link MainActivity#main()} already ran
     * {@link MonitorMode#ensureMonitorModeBeforeCapture()} and {@link #stop(boolean)}. No leading stop;
     * before spawn, {@link MonitorMode#ensureMonitorModeBeforeCapture()} runs again only if
     * {@link MainActivity#enable_on_airodump} — {@link MonitorMode} runs Mon check; exit 0 skips redundant enable.
     */
    static void startAfterMainStopped(){
        startInner(false);
    }

    /**
     * NetHunter Watch AP: caller already {@link #stop(boolean)}'d and waited on the main {@link android.os.Handler}.
     * Avoids {@link #startClean(AP)}'s stacked stops; uses the same {@link #startInner(boolean)} path as autostart
     * (no leading stop) with idempotent monitor ensure when the pref is on.
     */
    static void nhWatchRestartAfterStop(AP ap){
        if(debug){
            Log.d("HIJACKER/nhWatch", "nhWatchRestartAfterStop enter bssid=" + ap.mac + " ch=" + ap.ch
                    + " isRunning=" + isRunning() + " epoch=" + airodumpWorkerEpoch + " iface=" + iface);
        }
        clearScanOptions();
        setAP(ap);
        if(debug){
            Log.d("HIJACKER/nhWatch", "nhWatchRestartAfterStop after setAP channel=" + channel + " mac=" + mac
                    + " spawn=startInner(false) enable_on_airodump=" + enable_on_airodump);
        }
        nhWatchTraceNextWorker = true;
        startInner(false);
    }

    /**
     * @param leadingStop if true, {@link #stop(boolean)} before monitor ensure and worker spawn (toolbar Start).
     */
    private static void startInner(boolean leadingStop){
        if(!MainActivity.isMonitorDependentsEnabled()){
            if(debug) Log.d("HIJACKER/Airodump", "startInner blocked (monitor FAB gate)");
            MainActivity.runInHandler(new Runnable(){
                @Override
                public void run(){
                    MainActivity.toastMonitorFabBlocked();
                }
            });
            return;
        }
        final boolean nhWatchWorkerTrace = nhWatchTraceNextWorker;
        nhWatchTraceNextWorker = false;
        // Entire argv tail must be inside one cmdAirodump() call so NetHunter chroot's
        // bash -c '…' single-quoted string is not closed before iface (see HIJACKER/Airodump.start log).
        StringBuilder tail = new StringBuilder("--update 1 --berlin 1 ");
        if(forWPA) tail.append("-w ").append(cap_dir).append("/handshake ");
        else if(forWEP) tail.append("--ivs -w ").append(cap_dir).append("/wep_ivs ");
        else if(always_cap) tail.append("-w ").append(cap_dir).append("/cap ");
        if(channel != 0) tail.append("--channel ").append(channel).append(' ');
        if(mac != null) tail.append("--bssid ").append(mac).append(' ');
        tail.append(iface);
        String cmd = cmdAirodump(tail.toString());

        if(leadingStop){
            stop(false);
        }
        if(enable_on_airodump){
            if(nhWatchWorkerTrace && debug){
                Log.d("HIJACKER/nhWatch", "startInner: MonitorMode.ensureMonitorModeBeforeCapture() before worker");
            }
            MonitorMode.ensureMonitorModeBeforeCapture();
        }

        final String final_cmd = cmd;
        final int workerEpoch = ++airodumpWorkerEpoch;
        running = true;
        chrootStreamLatched = false;
        /* Bundled binary: short PID grace. Chroot: latch + {@link #chrootFirstOutputTimeoutRunnable}, not pidof. */
        MainActivity.watchdogAirodumpGraceUntilMs = toolsFromNethunterChroot
                ? 0L
                : System.currentTimeMillis() + 14000L;
        scheduleChrootFirstOutputDeadline();
        /*
         * Post Stop toolbar/snackbar before starting the worker. If the worker exits very quickly (NH
         * pipeline EOF), its finally{} posts Start; a Stop runnable queued after worker.start() would run
         * after that and leave the menu stuck on Stop while {@link #running} is false (e.g. NH Watch).
         */
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(menu!=null){
                    menu.getItem(1).setIcon(R.drawable.stop_drawable);
                    menu.getItem(1).setTitle(R.string.stop);
                }
                refreshState();
                notification();
            }
        });
        new Thread(new Runnable(){
            @Override
            public void run(){
                try{
                    // JNI: 0/1 legacy fixed grid; 2 multi-chan; 3 single-chan (+RXQ). Kali uses dynamic-width rows.
                    int layout;
                    if(toolsFromNethunterChroot){
                        layout = channel == 0 ? 2 : 3;
                    }else{
                        layout = channel == 0 ? 0 : 1;
                    }
                    last_action = System.currentTimeMillis();
                    /*
                     * NetHunter: always a dedicated {@code su → chroot bash -c 'script…'} process.
                     * Streaming airodump through the persistent session bash + pipe relay is fragile (pipe
                     * backpressure deadlock, shared BufferedReader, TTY redraws).
                     */
                    if(debug){
                        Log.d("HIJACKER/autostart", "Airodump worker execSuC begin epoch=" + workerEpoch + " nhChroot=" + toolsFromNethunterChroot + " leadingStop=" + leadingStop);
                    }
                    if(nhWatchWorkerTrace && debug){
                        Log.d("HIJACKER/nhWatch", "worker execSuC begin epoch=" + workerEpoch + " layout=" + layout
                                + " channel=" + channel + " mac=" + mac + " iface=" + iface);
                    }
                    Process process = execSuC(final_cmd);
                    if(workerEpoch != airodumpWorkerEpoch){
                        Log.w("HIJACKER/autostart", "Airodump worker discarding process (stale epoch) mine=" + workerEpoch + " current=" + airodumpWorkerEpoch);
                        process.destroy();
                        return;
                    }
                    if(debug) Log.d("HIJACKER/Airodump.start", "su -c " + final_cmd);
                    InputStream airoStream = process.getInputStream();
                    last_action = System.currentTimeMillis();
                    pumpAirodumpUiStream(airoStream, layout, workerEpoch);
                    if(debug){
                        Log.d("HIJACKER/autostart", "Airodump pump exit epoch=" + workerEpoch + " running=" + isRunning()
                                + " epochMatch=" + (workerEpoch == airodumpWorkerEpoch)
                                + " (if running+match, stream hit EOF — child exited or closed stdout)");
                    }
                    if(nhWatchWorkerTrace && debug){
                        Log.d("HIJACKER/nhWatch", "worker pump exit epoch=" + workerEpoch
                                + " running=" + isRunning() + " epochMatch=" + (workerEpoch == airodumpWorkerEpoch)
                                + " chrootStreamLatched=" + isChrootStreamLatched());
                    }
                    if(workerEpoch == airodumpWorkerEpoch){
                        try{
                            int exitCode = process.waitFor();
                            if(debug){
                                Log.d("HIJACKER/autostart", "Airodump su/chroot pipeline waitFor exitCode=" + exitCode);
                            }
                            if(nhWatchWorkerTrace && debug){
                                Log.d("HIJACKER/nhWatch", "worker waitFor exitCode=" + exitCode);
                            }
                        }catch(InterruptedException ie){
                            Thread.currentThread().interrupt();
                            Log.w("HIJACKER/autostart", "Airodump process.waitFor interrupted");
                        }
                    }
                }catch(IOException e){
                    Log.e("HIJACKER/Exception", "Caught Exception in Airodump.start() read thread: " + e.toString());
                    Log.e("HIJACKER/autostart", "Airodump worker IOException epoch=" + workerEpoch + " msg=" + e.getMessage());
                }
                finally{
                    if(workerEpoch != airodumpWorkerEpoch){
                        return;
                    }
                    MainActivity.handler.removeCallbacks(chrootFirstOutputTimeoutRunnable);
                    MainActivity.dismissScanBusySnackbar();
                    running = false;
                    chrootStreamLatched = false;
                    MainActivity.watchdogAirodumpGraceUntilMs = 0;
                    last_action = System.currentTimeMillis();
                    runInHandler(new Runnable(){
                        @Override
                        public void run(){
                            if(menu!=null){
                                menu.getItem(1).setIcon(R.drawable.start_drawable);
                                menu.getItem(1).setTitle(R.string.start);
                            }
                            refreshState();
                            notification();
                        }
                    });
                }
            }
        }).start();
        if(forWPA || forWEP || always_cap){
            if(cap_thread.isAlive()){
                //Need to restart it so it will wait again for airodump to start
                cap_thread.interrupt();
            }
            cap_thread = new Thread(cap_runnable);
            cap_thread.start();
        }else capFile = null;
    }

    static void stop(){
        stop(true);
    }

    /**
     * {@link MainActivity#stop(int)} for aireplay uses host {@code pidof} only; NetHunter runs {@code aireplay-ng}
     * inside the Kali chroot, so we {@code killall} there first. Injection tools must release the iface before
     * {@link MonitorMode#ensureDisabledAfterAirodumpStop()} runs {@code disable_monMode}.
     */
    private static void stopAireplayBeforeMonRestore(){
        if(MainActivity.aireplay_running == 0) return;
        MainActivity.logMonTeardown("stop phase=aireplay_teardown nhChroot=" + toolsFromNethunterChroot
                + " aireplay_running=" + MainActivity.aireplay_running);
        if(toolsFromNethunterChroot){
            runOne(MainActivity.nethunterChrootToolOneShot(null,
                    "killall aireplay-ng 2>/dev/null; sleep 0.15; killall -9 aireplay-ng 2>/dev/null; pkill -9 aireplay-ng 2>/dev/null; true"));
        }
        MainActivity.stop(PROCESS_AIREPLAY);
    }

    /**
     * @param updateUi {@code false} when tearing down immediately before {@link #start()} (avoids toolbar flicker).
     */
    static void stop(boolean updateUi){
        airodumpWorkerEpoch++;
        MainActivity.handler.removeCallbacks(chrootFirstOutputTimeoutRunnable);
        last_action = System.currentTimeMillis();
        running = false;
        chrootStreamLatched = false;
        if(updateUi){
            MainActivity.watchdogAirodumpGraceUntilMs = 0;
            MainActivity.dismissScanBusySnackbar();
            MainActivity.showScanBusySnackbar(R.string.airodump_stopping_scan);
            runInHandler(new Runnable(){
                @Override
                public void run(){
                    if(menu!=null){
                        menu.getItem(1).setIcon(R.drawable.start_drawable);
                        menu.getItem(1).setTitle(R.string.start);
                    }
                }
            });
        }
        stopWPA();
        final boolean restoreIfaceAfterKill = updateUi;
        final Runnable shellAndSave = new Runnable(){
            @Override
            public void run(){
                final int ar0 = MainActivity.aireplay_running;
                MainActivity.logMonTeardown("stop phase=begin updateUi=" + restoreIfaceAfterKill
                        + " workerEpoch=" + airodumpWorkerEpoch + " aireplay_running=" + ar0
                        + " nhChroot=" + toolsFromNethunterChroot + " | " + MainActivity.formatHostCaptureProcs()
                        + " | " + MainActivity.ipLinkOneLineRoot());
                stopAireplayBeforeMonRestore();
                if(toolsFromNethunterChroot){
                    runOne(MainActivity.nethunterChrootToolOneShot(null,
                            "killall airodump-ng 2>/dev/null; sleep 0.2; killall -9 airodump-ng 2>/dev/null; pkill -9 airodump-ng 2>/dev/null; true"));
                }
                Shell shell = getFreeShell();
                if(delete_extra && (forWPA || forWEP || always_cap)){
                    String file_prefix = getCapFile();
                    if(file_prefix!=null){
                        file_prefix = file_prefix.substring(0, file_prefix.lastIndexOf("."));
                        shell.run(busybox + " rm -rf " + file_prefix + "*.csv");
                        shell.run(busybox + " rm -rf " + file_prefix + "*.netxml");
                    }
                }
                shell.run(busybox + " kill $(" + busybox + " pidof airodump-ng)");
                shell.done();
                MainActivity.logMonTeardown("stop phase=after_kills | " + MainActivity.formatHostCaptureProcs()
                        + " | " + MainActivity.ipLinkOneLineRoot());
                AP.saveAll();
                ST.saveAll();
                if(restoreIfaceAfterKill){
                    try{
                        Thread.sleep(450);
                    }catch(InterruptedException ie){
                        Thread.currentThread().interrupt();
                    }
                    MainActivity.logMonTeardown("stop phase=before_disable_mon | " + MainActivity.formatHostCaptureProcs()
                            + " | " + MainActivity.ipLinkOneLineRoot());
                    MonitorMode.ensureDisabledAfterAirodumpStop();
                    MainActivity.logMonTeardown("stop phase=after_disable_mon | " + MainActivity.formatHostCaptureProcs()
                            + " | " + MainActivity.ipLinkOneLineRoot());
                }
            }
        };
        if(updateUi){
            new Thread(new Runnable(){
                @Override
                public void run(){
                    try{
                        shellAndSave.run();
                    }finally{
                        runInHandler(new Runnable(){
                            @Override
                            public void run(){
                                MainActivity.dismissScanBusySnackbar();
                                refreshState();
                                notification();
                            }
                        });
                    }
                }
            }, "HIJACKER/airodump-stop").start();
        }else{
            shellAndSave.run();
        }
    }
    static boolean isRunning(){
        return running;
    }

    /** Debug only (e.g. {@code HIJACKER/nhWatch}): current {@link #airodumpWorkerEpoch}. */
    static int peekWorkerEpochForDebug(){
        return airodumpWorkerEpoch;
    }

    /** NetHunter watchdog: first stdout line seen — do not use host {@code pidof} as ground truth. */
    static boolean isChrootStreamLatched(){
        return chrootStreamLatched;
    }
    public static void addAP(String essid, String mac, String enc, String cipher, String auth,
                             int pwr, int beacons, int data, int ivs, int ch){
        AP temp = getAPByMac(mac);
        if(temp==null) new AP(essid, mac, enc, cipher, auth, pwr, beacons, data, ivs, ch);
        else temp.update(essid, enc, cipher, auth, pwr, beacons, data, ivs, ch);
    }
    public static void addST(String mac, String bssid, String probes, int pwr, int lost, int frames){
        ST temp = getSTByMac(mac);
        if (bssid.equals("na")) bssid=null;
        if (temp == null) new ST(mac, bssid, pwr, lost, frames, probes);
        else temp.update(bssid, pwr, lost, frames, probes);
    }

    public static native int main(String str, int off);
}
