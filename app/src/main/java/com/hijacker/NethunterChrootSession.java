package com.hijacker;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import android.util.Log;

/**
 * Single long-lived {@code su → chroot bash} for NetHunter. Bootstrapped after setup;
 * {@link #awaitPrimed(long)} and {@link #runWhenReady(Runnable)} avoid fixed delays.
 * <p>
 * Airodump is <em>not</em> run here: it needs a dedicated {@code chroot bash -c '…'} process with a direct
 * stdout pipe (high-volume TTY output + {@code \r} redraws do not multiplex cleanly on one shared bash
 * stdin/stdout). {@link Shell#execSuC} routes other chroot payloads here when possible (not
 * airodump-ng / script / reaver).
 * </p>
 */
final class NethunterChrootSession{
    private static final Object SESSION_LOCK = new Object();
    private static final Object QUEUE_LOCK = new Object();
    private static final AtomicInteger STATE = new AtomicInteger(0);
    private static final int ST_NOT_STARTED = 0;
    private static final int ST_BOOTING = 1;
    private static final int ST_PRIMED = 2;
    private static final int ST_FAILED = 3;

    private static Process proc;
    private static PrintWriter stdin;
    private static BufferedReader stdout;
    private static final List<Runnable> readyQueue = new ArrayList<>();

    private NethunterChrootSession(){}

    static boolean isPrimed(){
        return STATE.get() == ST_PRIMED;
    }

    /** For logs (e.g. {@code HIJACKER/autostart}). */
    static String stateLabel(){
        return stateName(STATE.get());
    }

    private static String stateName(int s){
        if(s == ST_NOT_STARTED) return "NOT_STARTED";
        if(s == ST_BOOTING) return "BOOTING";
        if(s == ST_PRIMED) return "PRIMED";
        if(s == ST_FAILED) return "FAILED";
        return "UNKNOWN(" + s + ')';
    }

    static void startBootstrapIfNeeded(){
        if(!MainActivity.toolsFromNethunterChroot) return;
        for(;;){
            int s = STATE.get();
            if(s == ST_PRIMED || s == ST_BOOTING){
                if(MainActivity.debug){
                    Log.d("HIJACKER/autostart", "nhSession startBootstrapIfNeeded no-op state=" + stateName(s));
                }
                return;
            }
            if(s != ST_NOT_STARTED && s != ST_FAILED){
                Log.w("HIJACKER/autostart", "nhSession startBootstrapIfNeeded unexpected state=" + stateName(s));
                return;
            }
            if(STATE.compareAndSet(s, ST_BOOTING)){
                if(MainActivity.debug){
                    Log.d("HIJACKER/autostart", "nhSession startBootstrapIfNeeded starting thread (from " + stateName(s) + ")");
                }
                break;
            }
        }
        new Thread(new Runnable(){
            @Override
            public void run(){
                if(MainActivity.debug){
                    Log.d("HIJACKER/autostart", "nhSession bootstrap thread run() begin");
                }
                try{
                    MainActivity.blockingBootstrapKaliForSession();
                    if(MainActivity.debug){
                        Log.d("HIJACKER/autostart", "nhSession bootstrap bootkali phase returned, opening chroot bash");
                    }
                    synchronized(SESSION_LOCK){
                        String chrootBash = "chroot " + MainActivity.chroot_dir + " /bin/bash --norc --noprofile";
                        Process p;
                        try{
                            p = Shell.execSuCImpl("su -mm -c " + shSingleQuote(chrootBash));
                        }catch(IOException e){
                            p = Shell.execSuCImpl("su -c " + shSingleQuote(chrootBash));
                        }
                        proc = p;
                        stdin = new PrintWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8), true);
                        stdout = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));

                        stdin.println("export PS1='' PROMPT_COMMAND='' HISTFILE=/dev/null");
                        stdin.flush();

                        String marker = "HJ_PRI_" + System.nanoTime();
                        String env = MainActivity.getChrootEnv(null);
                        stdin.print(env);
                        stdin.print(" echo ");
                        stdin.print(marker);
                        stdin.print('\n');
                        stdin.flush();
                        readUntilMarker(stdout, marker);
                        STATE.set(ST_PRIMED);
                        if(MainActivity.debug){
                            Log.d("HIJACKER/autostart", "nhSession bootstrap PRIMED (marker ok)");
                        }
                    }
                }catch(Exception e){
                    Log.e("HIJACKER/nhSession", "bootstrap failed", e);
                    synchronized(SESSION_LOCK){
                        STATE.set(ST_FAILED);
                        if(proc != null){
                            proc.destroy();
                            proc = null;
                        }
                        stdin = null;
                        stdout = null;
                    }
                    Log.w("HIJACKER/nhSession", "nhSession bootstrap FAILED state set");
                }finally{
                    /*
                     * Always run queued runnables after bootstrap finishes (primed or failed). They use
                     * one-shot su + embedded bootkali when the session is unusable; dropping the queue on
                     * ST_FAILED broke NetHunter autostart and left parallel bootkali vs. the first airodump.
                     */
                    if(MainActivity.debug){
                        Log.d("HIJACKER/autostart", "nhSession bootstrap finally nhState=" + stateLabel() + " (drain runWhenReady queue)");
                    }
                    drainReadyQueueToMainThread();
                }
            }
        }, "HIJACKER/nh-chroot-bootstrap").start();
    }

    /** Move everything in {@link #readyQueue} to the main {@link Handler}; caller must not hold {@link #QUEUE_LOCK}. */
    private static void drainReadyQueueToMainThread(){
        final ArrayList<Runnable> toRun = new ArrayList<>();
        synchronized(QUEUE_LOCK){
            toRun.addAll(readyQueue);
            readyQueue.clear();
        }
        if(!toRun.isEmpty() && MainActivity.debug){
            Log.d("HIJACKER/autostart", "nhSession drainReadyQueueToMainThread count=" + toRun.size());
        }
        if(toRun.isEmpty()){
            return;
        }
        MainActivity.runInHandler(new Runnable(){
            @Override
            public void run(){
                for(Runnable r : toRun){
                    try{
                        r.run();
                    }catch(Throwable t){
                        Log.e("HIJACKER/nhSession", "ready callback", t);
                    }
                }
            }
        });
    }

    /**
     * If bootstrap already finished between {@link #isPrimed()}=false and enqueue, {@code finally} drained
     * an empty queue and the runnable would sit forever. Flush any late enqueue when session is idle.
     */
    private static void drainReadyQueueIfBootComplete(){
        int s = STATE.get();
        if(s != ST_PRIMED && s != ST_FAILED){
            return;
        }
        if(MainActivity.debug){
            Log.d("HIJACKER/autostart", "nhSession drainReadyQueueIfBootComplete state=" + stateName(s));
        }
        drainReadyQueueToMainThread();
    }

    static void runWhenReady(Runnable r){
        if(!MainActivity.toolsFromNethunterChroot){
            MainActivity.runInHandler(r);
            return;
        }
        if(isPrimed()){
            if(MainActivity.debug){
                Log.d("HIJACKER/autostart", "nhSession runWhenReady immediate post (already PRIMED)");
            }
            MainActivity.runInHandler(r);
            return;
        }
        synchronized(QUEUE_LOCK){
            readyQueue.add(r);
            if(MainActivity.debug){
                Log.d("HIJACKER/autostart", "nhSession runWhenReady queued size=" + readyQueue.size() + " nhState=" + stateLabel());
            }
        }
        startBootstrapIfNeeded();
        drainReadyQueueIfBootComplete();
    }

    static void awaitPrimed(long timeoutMs) throws IOException{
        if(!MainActivity.toolsFromNethunterChroot) return;
        startBootstrapIfNeeded();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while(System.currentTimeMillis() < deadline){
            if(isPrimed()) return;
            if(STATE.get() == ST_FAILED){
                throw new IOException("NetHunter chroot session failed to start");
            }
            try{
                Thread.sleep(50);
            }catch(InterruptedException ie){
                Thread.currentThread().interrupt();
                throw new IOException(ie);
            }
        }
        throw new IOException("NetHunter chroot session not ready in time");
    }

    static void shutdown(){
        synchronized(SESSION_LOCK){
            if(proc != null){
                proc.destroy();
                proc = null;
            }
            stdin = null;
            stdout = null;
            STATE.set(ST_NOT_STARTED);
        }
    }

    static Process tryExecViaSession(String shellCommand) throws IOException{
        if(!MainActivity.toolsFromNethunterChroot || shellCommand == null) return null;
        String inner = extractBashCInner(stripLeadingBootkaliInitAnd(shellCommand));
        if(inner == null) return null;
        if(inner.contains("airodump-ng") || inner.contains("script -q")){
            return null;
        }
        /* Reaver runs until stopped; needs a separate process with a live stream (legacy exec). */
        if(inner.contains("reaver ")){
            return null;
        }
        awaitPrimed(120_000);
        synchronized(SESSION_LOCK){
            if(STATE.get() != ST_PRIMED || stdin == null || stdout == null){
                return null;
            }
            if(inner.contains("aircrack-ng")){
                return runWithPipedStdout(inner);
            }
            return runFireAndForget(inner);
        }
    }

    /** Undo {@link MainActivity#nethunterChrootToolOneShot} prefix so {@link #extractBashCInner} matches. */
    private static String stripLeadingBootkaliInitAnd(String shellCommand){
        if(shellCommand == null) return null;
        if(!MainActivity.isNetHunterScriptsBootkaliPath(MainActivity.bootkali_init_bin)){
            return shellCommand;
        }
        String p = MainActivity.bootkali_init_bin + " && ";
        if(shellCommand.startsWith(p)){
            return shellCommand.substring(p.length());
        }
        return shellCommand;
    }

    private static String extractBashCInner(String shellCommand){
        String prefix = "chroot " + MainActivity.chroot_dir + " /bin/bash -c '";
        if(!shellCommand.startsWith(prefix) || !shellCommand.endsWith("'")){
            return null;
        }
        return shellCommand.substring(prefix.length(), shellCommand.length() - 1);
    }

    private static Process runFireAndForget(String inner){
        stdin.println("(" + inner + ") >/dev/null 2>&1 &");
        stdin.flush();
        return new DummySessionProcess();
    }

    /** Blocking until aircrack exits and the marker line is read (caller should be a worker thread). */
    private static Process runWithPipedStdout(String inner) throws IOException{
        String marker = "HJ_CMD_" + System.nanoTime();
        PipedInputStream pin = new PipedInputStream(1 << 16);
        final PipedOutputStream pout = new PipedOutputStream(pin);
        stdin.println(inner + "; echo " + marker);
        stdin.flush();
        try{
            String line;
            while((line = stdout.readLine()) != null){
                if(marker.equals(line) || marker.equals(line.trim())){
                    break;
                }
                pout.write((line + '\n').getBytes(StandardCharsets.UTF_8));
                pout.flush();
            }
        }finally{
            try{
                pout.close();
            }catch(IOException ignored){}
        }
        final Runnable kill = new Runnable(){
            @Override
            public void run(){
                try{
                    stdin.println("killall -9 aircrack-ng 2>/dev/null || true");
                    stdin.flush();
                }catch(Exception ignored){}
            }
        };
        return new SessionPipedProcess(pin, kill);
    }

    private static void readUntilMarker(BufferedReader r, String marker) throws IOException{
        String line;
        while((line = r.readLine()) != null){
            if(marker.equals(line) || marker.equals(line.trim())){
                return;
            }
        }
        throw new IOException("chroot bash init marker missing: " + marker);
    }

    private static String shSingleQuote(String arg){
        return "'" + arg.replace("'", "'\"'\"'") + "'";
    }

    private static final class DummySessionProcess extends Process{
        @Override
        public OutputStream getOutputStream(){
            return new OutputStream(){
                @Override
                public void write(int b){}
            };
        }

        @Override
        public InputStream getInputStream(){
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public InputStream getErrorStream(){
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor(){
            return 0;
        }

        @Override
        public int exitValue(){
            return 0;
        }

        @Override
        public void destroy(){}
    }

    private static final class SessionPipedProcess extends Process{
        private final InputStream in;
        private final Runnable destroyAction;
        private volatile boolean destroyed;

        SessionPipedProcess(InputStream in, Runnable destroyAction){
            this.in = in;
            this.destroyAction = destroyAction;
        }

        @Override
        public OutputStream getOutputStream(){
            return new OutputStream(){
                @Override
                public void write(int b){}
            };
        }

        @Override
        public InputStream getInputStream(){
            return in;
        }

        @Override
        public InputStream getErrorStream(){
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() throws InterruptedException{
            byte[] buf = new byte[4096];
            try{
                while(in.read(buf) >= 0){}
            }catch(IOException ignored){}
            return 0;
        }

        @Override
        public int exitValue(){
            if(!destroyed){
                throw new IllegalThreadStateException("still open");
            }
            return 0;
        }

        @Override
        public void destroy(){
            if(destroyed) return;
            destroyed = true;
            destroyAction.run();
            try{
                in.close();
            }catch(IOException ignored){}
        }
    }
}
