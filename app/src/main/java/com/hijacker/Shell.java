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
/*
    Class to handle su shells

    It starts a shell when needed, and when it's no longer needed (done() has been called for it)
    its output is reset and it's saved to be used later, when a new one is needed
    without starting a new one.

    To get a Shell call getFreeShell();
    run commands with shell.run(command);
    and when you're done with it, call shell.done() for it to be registered as free
    so it can be used later.
 */

import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

import static com.hijacker.MainActivity.debug;

class Shell{
    private Process shell;
    private PrintWriter shell_in;
    private BufferedReader shell_out;
    private static final List<Shell> free = new ArrayList<>();
    private static int total=0;
    private boolean valid = true;
    Shell(){
        total++;
        try{
            ProcessBuilder temp = new ProcessBuilder("su", "-mm");
            temp.redirectErrorStream(true);
            shell = temp.start();
            shell_in = new PrintWriter(shell.getOutputStream());
            shell_out = new BufferedReader(new InputStreamReader(shell.getInputStream()));
        }catch(IOException e){
            try{
                Log.w("HIJACKER/Shell", "su -mm open failed, using plain su");
                ProcessBuilder temp = new ProcessBuilder("su");
                temp.redirectErrorStream(true);
                shell = temp.start();
                shell_in = new PrintWriter(shell.getOutputStream());
                shell_out = new BufferedReader(new InputStreamReader(shell.getInputStream()));
            }catch(IOException e2){
                Log.e("HIJACKER/Shell", "Error opening shell");
            }
        }
        if(debug) Log.d("HIJACKER/Shell", "New shell: total=" + total + " free:" + free.size());
        if(free.size()>5) exitAll();
    }
    BufferedReader getShell_out(){ return this.shell_out; }
    Process getShell(){ return this.shell; }
    void run(String cmd){
        if(!valid){
            throw new IllegalStateException("Shell has been registered as free");
        }
        this.shell_in.print(cmd + '\n');
        this.shell_in.flush();
    }
    void done(){
        if(!valid){
            throw new IllegalStateException("Shell has already been registered as free");
        }
        String term_str = "ENDOFCLEAR" + System.currentTimeMillis();    //Use unique string
        run("echo; echo " + term_str);
        MainActivity.getLastLine(shell_out, term_str);      //This will read up to the last line and stop, effectively clearing shell_out
        synchronized(free){
            if(!free.contains(this)) free.add(this);
            valid = false;
        }
    }
    static synchronized Shell getFreeShell(){
        if(free.isEmpty()) return new Shell();
        else{
            Shell temp = free.get(0);
            free.remove(0);
            temp.valid = true;
            return temp;
        }
    }
    static void runOne(String cmd){
        Shell shell = getFreeShell();
        shell.run(cmd);
        shell.done();
    }

    /**
     * Runs {@code cmd} exactly once as {@code su -mm -c} (fallback {@code su -c}) on the Android host.
     * Does not use the pooled interactive shell, {@link MainActivity#prepareNethunterChrootBeforeExec}, or
     * {@link NethunterChrootSession} — required for monitor-mode sysfs / {@code ip link} so behavior matches
     * a manual root shell.
     */
    static void runOneShotHostRoot(String cmd){
        if(cmd == null || cmd.isEmpty()){
            return;
        }
        Process p = null;
        try{
            p = execSuCImpl(cmd);
            if(p == null){
                return;
            }
            try(InputStream in = p.getInputStream()){
                byte[] buf = new byte[8192];
                while(in.read(buf) != -1){
                    // drain so the child cannot block on a full pipe
                }
            }
            p.waitFor();
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
        }catch(IOException e){
            Log.e("HIJACKER/Shell", "runOneShotHostRoot failed", e);
        }finally{
            if(p != null){
                p.destroy();
            }
        }
    }

    /**
     * One-shot root command. Prefer {@code su -mm -c} (Magisk / KernelSU mount-master) so
     * {@code /data/data/...} matches {@code adb shell su}; never use {@code Runtime.exec("su -c " + cmd)}
     * (single-string form splits on spaces). Falls back to plain {@code su -c} if {@code -mm} cannot start.
     */
    static Process execSuC(String shellCommand) throws IOException{
        MainActivity.prepareNethunterChrootBeforeExec(shellCommand);
        Process sessionProc = NethunterChrootSession.tryExecViaSession(shellCommand);
        if(sessionProc != null){
            MainActivity.last_action = System.currentTimeMillis();
            return sessionProc;
        }
        Process p = execSuCImpl(shellCommand);
        MainActivity.last_action = System.currentTimeMillis();
        return p;
    }

    /** Root one-shot without NetHunter prep (used to run {@code bootkali_init} from prep). */
    static Process execSuCImpl(String shellCommand) throws IOException{
        try{
            ProcessBuilder pb = new ProcessBuilder("su", "-mm", "-c", shellCommand);
            pb.redirectErrorStream(true);
            return pb.start();
        }catch(IOException e){
            ProcessBuilder pb = new ProcessBuilder("su", "-c", shellCommand);
            pb.redirectErrorStream(true);
            return pb.start();
        }
    }
    static void exitAll(){
        total -= free.size();
        for(int i=0;i<free.size();i++){
            free.get(i).valid = true;
            free.get(i).run("exit");
            free.get(i).shell.destroy();
        }
    }
}
