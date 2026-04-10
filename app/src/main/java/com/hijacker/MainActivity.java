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

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Fragment;
import android.app.NotificationChannel;
import android.app.FragmentManager;
import android.app.FragmentTransaction;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import androidx.annotation.NonNull;
import com.google.android.material.snackbar.Snackbar;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static com.hijacker.AP.getAPByMac;
import static com.hijacker.CustomAction.TYPE_ST;
import static com.hijacker.Device.trimMac;
import static com.hijacker.IsolatedFragment.is_ap;
import static com.hijacker.MDKFragment.ados;
import static com.hijacker.MDKFragment.bf;
import static com.hijacker.Shell.execSuC;
import static com.hijacker.Shell.getFreeShell;
import static com.hijacker.Shell.runOne;

public class MainActivity extends AppCompatActivity{
    /**
     * NetHunter script directories (not on root's default PATH). Newer builds use {@code .../scripts/};
     * older used {@code .../files/scripts/}.
     */
    static final String[] NETHUNTER_SCRIPTS_DIRS = {
            "/data/data/com.offsec.nethunter/scripts/",
            "/data/data/com.offsec.nethunter/files/scripts/",
    };
    /** Try most specific names first; some NH builds expose only {@code bootkali}. */
    static final String[] NETHUNTER_BOOTKALI_NAMES = { "bootkali_init", "bootkali_bash", "bootkali" };

    static boolean isNetHunterScriptsBootkaliPath(String path){
        if(path == null) return false;
        return path.contains("/com.offsec.nethunter/scripts/")
                || path.contains("/com.offsec.nethunter/files/scripts/");
    }
    static final int BUFFER_SIZE = 1048576;
    /**
     * Bundled tools under {@code assets/} are 32-bit ARM. {@code LD_PRELOAD} must be a 32-bit
     * {@code libfakeioctl.so} even on {@code aarch64} devices, or the linker fails when starting
     * those binaries (and must not be taken from {@link ApplicationInfo#nativeLibraryDir}, which
     * follows the app's primary 64-bit ABI).
     */
    static final String BUNDLED_PRELOAD_ABI_WHEN_V7_TOOLS = "armeabi-v7a";
    static final int AIREPLAY_DEAUTH = 1, AIREPLAY_WEP = 2;
    static final int FRAGMENT_AIRODUMP = 0, FRAGMENT_MDK = 1, FRAGMENT_CRACK = 2,
            FRAGMENT_REAVER = 3, FRAGMENT_CUSTOM=4, FRAGMENT_SETTINGS = 5;                     //These need to correspond to the items in the drawer
    static final int PROCESS_AIRODUMP=0, PROCESS_AIREPLAY=1, PROCESS_MDK_BF=2, PROCESS_MDK_DOS=3, PROCESS_AIRCRACK=4, PROCESS_REAVER=5;
    static final int SORT_NOSORT = 0, SORT_ESSID = 1, SORT_BEACONS_FRAMES = 2, SORT_DATA_FRAMES = 3, SORT_PWR = 4;
    static final int CHROOT_FOUND = 0, CHROOT_BIN_MISSING = 1, CHROOT_DIR_MISSING = 2, CHROOT_BOTH_MISSING = 3;
    //State variables
    static boolean wpacheckcont = false;
    static boolean notif_on = false, background = false;    //notif_on: notification should be shown, background: the app is running in the background
    static int aireplay_running = 0, currentFragment=FRAGMENT_AIRODUMP;         //Set currentFragment in onResume of each Fragment
    //Filters
    static boolean show_ap = true, show_st = true, show_na_st = true, wpa = true, wep = true, opn = true;
    static boolean show_ch[] = {true, false, false, false, false, false, false, false, false, false, false, false, false, false, false};
    static int pwr_filter = 120;
    static String manuf_filter = "";
    //Airodump list sort 
    static int sort = SORT_NOSORT;
    static boolean sort_reverse = false;
    static boolean toSort = false;     //Variable to mark that the list must be sorted, so Tile.sort() must be called
    //Views that need to be accessible globally
    static TextView ap_count, st_count;                               //AP and ST count textviews in toolbar
    static ProgressBar progress;
    static Toolbar toolbar;
    static View rootView;
    static DrawerLayout mDrawerLayout;
    static ListView mDrawerList;
    static String[] mPlanetTitles;
    static Drawable overflow[] = {null, null, null, null, null, null, null, null};      //Drawables to use for overflow button icon
    static ImageView status[] = {null, null, null, null, null};                         //Icons in TestDialog, set in TestDialog class
    static int progress_int;
    static long last_action;                        //Timestamp for the last action. Used in watchdog to avoid false positives
    /** While {@code System.currentTimeMillis() < this}, {@link WatchdogTask} skips airodump PID checks (chroot spawn / handoff). */
    static volatile long watchdogAirodumpGraceUntilMs;
    static Thread wpa_thread;
    static Runnable wpa_runnable;
    static Menu menu;
    static MyListAdapter adapter;
    static CustomActionAdapter custom_action_adapter;
    static FileExplorerAdapter file_explorer_adapter;
    static SharedPreferences pref;
    static SharedPreferences.Editor pref_edit;
    static ClipboardManager clipboard;
    static NotificationCompat.Builder notif, error_notif, handshake_notif;
    static NotificationManager mNotificationManager;
    static FragmentManager mFragmentManager;
    static String path, data_path, actions_path, firm_backup_file, manufDBFile, arch, busybox;             //path: App files path (ends with .../files)
    static File aliases_file;
    static FileWriter aliases_in;
    static final HashMap<String, String> aliases = new HashMap<>();
    static HashMap<String, String> manufHashMap;
    /** Bump when {@code assets/oui.txt} changes so cached {@code manuf.db} is rebuilt. */
    private static final int MANUF_ASSET_VERSION = 2;
    //App and device info
    static String versionName, deviceModel;
    static int versionCode;
    static boolean init=false;      //True on first run to swap the dialogs for initialization
    static ActionBar actionBar;
    static String bootkali_init_bin = "bootkali_init";
    /**
     * When true and {@link #checkChroot()} has found Kali + bootkali, Wi‑Fi tools run inside the
     * NetHunter chroot (matching ELF class, no host {@code LD_PRELOAD} / {@code libfakeioctl}).
     */
    static boolean toolsFromNethunterChroot = false;
    //Preferences - Defaults are in strings.xml
    static String iface, prefix, airodump_dir, aireplay_dir, aircrack_dir, mdk3bf_dir, mdk3dos_dir, reaver_dir, cap_dir, chroot_dir,
            enable_monMode, disable_monMode, monCheckCmd, custom_chroot_cmd;

    /**
     * Prefix for {@code su -c} / {@link Shell#execSuC} tool commands. Uses {@code env LD_PRELOAD=...}
     * so the assignment is not parsed as a Magisk option. The preload library is copied at setup and
     * matches the bundled 32-bit tools (see {@link #BUNDLED_PRELOAD_ABI_WHEN_V7_TOOLS}).
     */
    static String prefixForExec(){
        if(prefix == null || prefix.trim().isEmpty()) return "";
        String p = prefix.trim();
        if(p.startsWith("LD_PRELOAD=") && !p.startsWith("env ")){
            return "env " + p;
        }
        return p;
    }

    /** Kali chroot environment preamble (exports, optional monstart/custom). Same as legacy Reaver helper. */
    static String getChrootEnv(Activity activity){
        String[] ENV = {
                "USER=root",
                "SHELL=/bin/bash",
                "MAIL=/var/mail/root",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "TERM=linux",
                "HOME=/root",
                "LOGNAME=root",
                "SHLVL=1",
                "YOU_KNOW_WHAT=THIS_IS_KALI_LINUX_NETHUNER_FROM_JAVA_BINKY"
        };
        String ENV_OUT = "";
        for(String aENV : ENV){
            ENV_OUT = ENV_OUT + "export " + aENV + " && ";
        }
        if(monstart){
            ENV_OUT += "source monstart-nh";
            ENV_OUT += cont_on_fail ? "; " : " && ";
        }
        if(!custom_chroot_cmd.equals("")){
            if(custom_chroot_cmd.contains("'") && activity != null){
                runInHandler(new Runnable(){
                    @Override
                    public void run(){
                        Toast.makeText(activity, activity.getString(R.string.custom_chroot_cmd_illegal), Toast.LENGTH_SHORT).show();
                    }
                });
            }else{
                ENV_OUT += custom_chroot_cmd;
                ENV_OUT += cont_on_fail ? "; " : " && ";
            }
        }
        return ENV_OUT;
    }

    private static final Object NETHUNTER_BOOT_LOCK = new Object();
    private static volatile long nethunterBootReadyMs = 0L;
    private static final long NETHUNTER_BOOT_WAIT_MS = 90000L;

    /**
     * NetHunter Watch (AP popup): after {@link Airodump#stop(boolean)} runs, wait before {@link Airodump#startClean(AP)}
     * so the prior chroot {@code su}/{@code killall} chain can finish before the next {@code execSuC}.
     */
    static final long NH_CHROOT_WATCH_RESTART_DELAY_MS = 1000L;

    /**
     * Runs {@code bootkali_init} from the NetHunter chroot session bootstrap thread only (no
     * {@link #NETHUNTER_BOOT_LOCK}) so {@link #prepareNethunterChrootBeforeExec} can await the session
     * without deadlock.
     */
    static void blockingBootstrapKaliForSession() throws IOException{
        if(!toolsFromNethunterChroot) return;
        if(!isNetHunterScriptsBootkaliPath(bootkali_init_bin)) return;
        if(debug) Log.d("HIJACKER/nethunterBoot", "session bootstrap bootkali_init: " + bootkali_init_bin);
        boolean showedBootkaliSnackbar = false;
        try{
            last_action = System.currentTimeMillis();
            Process p = Shell.execSuCImpl(bootkali_init_bin);
            if(p != null){
                long deadline = System.currentTimeMillis() + NETHUNTER_BOOT_WAIT_MS;
                try{
                    while(p.isAlive() && System.currentTimeMillis() < deadline){
                        if(!showedBootkaliSnackbar && p.isAlive()){
                            showedBootkaliSnackbar = true;
                            showBootkaliPreparingSnackbar();
                        }
                        last_action = System.currentTimeMillis();
                        try{
                            Thread.sleep(250);
                        }catch(InterruptedException ie){
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    if(p.isAlive() && debug){
                        Log.w("HIJACKER/nethunterBoot", "bootkali_init still running after " + NETHUNTER_BOOT_WAIT_MS + "ms");
                    }
                }finally{
                    if(showedBootkaliSnackbar){
                        dismissBootkaliPreparingSnackbar();
                    }
                }
            }
            nethunterBootReadyMs = System.currentTimeMillis();
        }catch(Exception e){
            throw new IOException(e);
        }
        last_action = System.currentTimeMillis();
    }

    /**
     * NetHunter {@code bootkali_init} bind-mounts dev/net into the Kali root; chroot aircrack must run
     * after it finishes. Call from {@link Shell#execSuC} before commands that contain {@code chroot }.
     */
    static void prepareNethunterChrootBeforeExec(String shellCommand){
        if(!toolsFromNethunterChroot || shellCommand == null) return;
        if(!shellCommand.contains("chroot ")) return;
        if(!isNetHunterScriptsBootkaliPath(bootkali_init_bin)) return;

        boolean traceAirodump = shellCommand.contains("airodump-ng");
        if(traceAirodump && debug){
            Log.d("HIJACKER/autostart", "prepareNH(airodump) enter nhState=" + NethunterChrootSession.stateLabel()
                    + " primed=" + NethunterChrootSession.isPrimed());
        }

        /* Outside NETHUNTER_BOOT_LOCK: bootstrap runs bootkali and must not deadlock with awaiters. */
        NethunterChrootSession.startBootstrapIfNeeded();
        if(!NethunterChrootSession.isPrimed()){
            try{
                NethunterChrootSession.awaitPrimed(NETHUNTER_BOOT_WAIT_MS);
            }catch(IOException e){
                Log.e("HIJACKER/nethunterBoot", "await session: " + e);
            }
        }
        if(NethunterChrootSession.isPrimed()){
            if(traceAirodump && debug){
                Log.d("HIJACKER/autostart", "prepareNH(airodump) exit path=sessionPrimed");
            }
            last_action = System.currentTimeMillis();
            return;
        }

        /*
         * Command already runs bootkali_init in the same su invocation as chroot (see nethunterChrootToolOneShot).
         * Do not run a separate bootkali Process here — different su sessions can lose bind mounts on some roots.
         */
        if(nhChrootCmdEmbedsBootkaliInit(shellCommand)){
            if(traceAirodump && debug){
                Log.d("HIJACKER/autostart", "prepareNH(airodump) exit path=cmdEmbedsBootkaliInit nhState=" + NethunterChrootSession.stateLabel());
            }
            last_action = System.currentTimeMillis();
            return;
        }

        synchronized(NETHUNTER_BOOT_LOCK){
            if(NethunterChrootSession.isPrimed()){
                if(traceAirodump && debug){
                    Log.d("HIJACKER/autostart", "prepareNH(airodump) exit path=becamePrimedInsideLock");
                }
                last_action = System.currentTimeMillis();
                return;
            }
            /*
             * Always run legacy bootkali when the session is not primed (removed cooldown early-return).
             * blockingBootstrapKaliForSession sets nethunterBootReadyMs even if the chroot bash step
             * fails; the old cooldown skip left one-shot airodump without fresh bind mounts.
             */
            if(traceAirodump && debug){
                Log.d("HIJACKER/autostart", "prepareNH(airodump) path=standaloneBootkaliInLock bootkali=" + bootkali_init_bin);
            }
            if(debug) Log.d("HIJACKER/nethunterBoot", "waiting for bootkali_init: " + bootkali_init_bin);
            boolean showedBootkaliSnackbar = false;
            try{
                last_action = System.currentTimeMillis();
                Process p = Shell.execSuCImpl(bootkali_init_bin);
                if(p != null){
                    long deadline = System.currentTimeMillis() + NETHUNTER_BOOT_WAIT_MS;
                    try{
                        while(p.isAlive() && System.currentTimeMillis() < deadline){
                            if(!showedBootkaliSnackbar && p.isAlive()){
                                showedBootkaliSnackbar = true;
                                showBootkaliPreparingSnackbar();
                            }
                            last_action = System.currentTimeMillis();
                            try{
                                Thread.sleep(250);
                            }catch(InterruptedException ie){
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                        if(p.isAlive() && debug){
                            Log.w("HIJACKER/nethunterBoot", "bootkali_init still running after " + NETHUNTER_BOOT_WAIT_MS + "ms");
                        }
                    }finally{
                        if(showedBootkaliSnackbar){
                            dismissBootkaliPreparingSnackbar();
                        }
                    }
                }
                nethunterBootReadyMs = System.currentTimeMillis();
            }catch(IOException e){
                Log.e("HIJACKER/nethunterBoot", e.toString());
            }
            last_action = System.currentTimeMillis();
        }
        if(traceAirodump && debug){
            Log.d("HIJACKER/autostart", "prepareNH(airodump) exit path=afterStandaloneBootkali nhState=" + NethunterChrootSession.stateLabel());
        }
    }

    /** Inner {@code su -c} payload: {@code chroot … bash -c '…'}. */
    static String nethunterChrootTool(Activity activity, String commandLine){
        return "chroot " + chroot_dir + " /bin/bash -c '" + getChrootEnv(activity) + commandLine + "'";
    }

    /**
     * NetHunter one-shot: chain {@link #bootkali_init_bin} and {@link #nethunterChrootTool} in one {@code su -c}
     * string so bind mounts from bootkali are visible to the following {@code chroot}. A separate
     * {@code su} for bootkali then chroot can break on Magisk/KernelSU mount namespaces.
     */
    static String nethunterChrootToolOneShot(Activity activity, String commandLine){
        String ch = nethunterChrootTool(activity, commandLine);
        if(!toolsFromNethunterChroot || !isNetHunterScriptsBootkaliPath(bootkali_init_bin)){
            return ch;
        }
        return bootkali_init_bin + " && " + ch;
    }

    /** True if {@code shellCommand} already starts with {@code bootkali_init_bin + " && "} (see {@link #nethunterChrootToolOneShot}). */
    static boolean nhChrootCmdEmbedsBootkaliInit(String shellCommand){
        if(shellCommand == null || !toolsFromNethunterChroot) return false;
        if(!isNetHunterScriptsBootkaliPath(bootkali_init_bin)) return false;
        return shellCommand.startsWith(bootkali_init_bin + " && ");
    }

    /**
     * When stdin is not a TTY, airodump-ng's {@code ioctl(TIOCGWINSZ)} fails and it uses 80 columns,
     * truncating each row so only a few ESSID characters remain. Run inside {@code script} and widen the pty.
     */
    private static final int AIRODUMP_SCRIPT_COLS = 512;
    private static final int AIRODUMP_SCRIPT_ROWS = 64;

    static String escapeDoubleQuotedSh(String s){
        if(s == null || s.isEmpty()) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for(int i = 0; i < s.length(); i++){
            char c = s.charAt(i);
            if(c == '\\' || c == '"' || c == '$' || c == '`'){
                b.append('\\');
            }
            b.append(c);
        }
        return b.toString();
    }

    /** {@code util-linux script(1)} + {@code stty cols}; Kali chroot only (has both binaries). */
    static String cmdAirodumpInWidePty(String shellCommandOneLine){
        /* Avoid stdbuf: not guaranteed in all NH roots; failure yields no airodump output and watchdog timeout. */
        return "script -q -c \"stty cols " + AIRODUMP_SCRIPT_COLS + " rows " + AIRODUMP_SCRIPT_ROWS
                + " 2>/dev/null; " + escapeDoubleQuotedSh(shellCommandOneLine) + "\" /dev/null";
    }

    static String cmdAirodump(String argsTail){
        if(toolsFromNethunterChroot){
            // Dumb terminal reduces ncurses/ANSI; wide pty avoids 80-col truncation of ESSIDs.
            return nethunterChrootToolOneShot(null, cmdAirodumpInWidePty("TERM=dumb airodump-ng " + argsTail));
        }
        return "env TERM=dumb " + prefixForExec() + " " + airodump_dir + " " + argsTail;
    }

    static String cmdAireplay(String argsTail){
        if(toolsFromNethunterChroot){
            return nethunterChrootToolOneShot(null, "aireplay-ng " + argsTail);
        }
        return prefixForExec() + " " + aireplay_dir + " " + argsTail;
    }

    static String cmdAircrack(String argsTail){
        if(toolsFromNethunterChroot){
            return nethunterChrootToolOneShot(null, "aircrack-ng " + argsTail);
        }
        return prefixForExec() + " " + aircrack_dir + " " + argsTail;
    }

    static String cmdMdk3Bf(String argsTail){
        if(toolsFromNethunterChroot){
            return nethunterChrootToolOneShot(null, "mdk3 " + argsTail);
        }
        return prefixForExec() + " " + mdk3bf_dir + " " + argsTail;
    }

    static String cmdMdk3Dos(String argsTail){
        if(toolsFromNethunterChroot){
            return nethunterChrootToolOneShot(null, "mdk3 " + argsTail);
        }
        return prefixForExec() + " " + mdk3dos_dir + " " + argsTail;
    }

    static String cmdReaver(String argsTail){
        return cmdReaver(null, argsTail);
    }

    static String cmdReaver(Activity activity, String argsTail){
        if(toolsFromNethunterChroot){
            return nethunterChrootToolOneShot(activity, "reaver " + argsTail);
        }
        return prefixForExec() + " " + reaver_dir + " " + argsTail;
    }

    static String mdkPidofToken(boolean dosSide){
        if(toolsFromNethunterChroot) return "mdk3";
        return dosSide ? "mdk3dos" : "mdk3bf";
    }
    static int deauthWait;
    static boolean show_notif, show_details, airOnStartup, debug, delete_extra,
            monstart, always_cap, cont_on_fail, watchdog, target_deauth, enable_on_airodump, update_on_startup;

    /** User intent from the monitor FAB (persisted). Default true until {@link #load()} runs. */
    static boolean monitorFabDesiredOn = true;
    /** Last {@link MonitorMode#probeInMonitorMode()} shown on the FAB core; drives gating when non-null. */
    static Boolean monitorFabLastDetected;
    static MonitorStateFab sMonitorFab;
    private static final String PREF_MON_FAB_DESIRED = "mon_fab_desired";
    private static final long MON_FAB_PROBE_MS = 2000L;
    private static final Object MON_FAB_ENFORCE_LOCK = new Object();

    static final String NOTIFICATION_CHANNEL_ID = "hijacker_main";

    /** Application context for package-manager lookups (e.g. NetHunter {@code dataDir}). */
    static Context appContext;
    WatchdogTask watchdogTask;
    @Override
    protected void onCreate(Bundle savedInstanceState){
        super.onCreate(savedInstanceState);
        appContext = getApplicationContext();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler(){
            @Override
            public void uncaughtException(Thread thread, Throwable throwable){
                throwable.printStackTrace();
                String stackTrace = "";
                stackTrace += throwable.getMessage() + '\n';
                for(int i=0;i<throwable.getStackTrace().length;i++){
                    stackTrace += throwable.getStackTrace()[i].toString() + '\n';
                }

                Intent intent = new Intent();
                intent.setAction("com.hijacker.SendLogActivity");
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.putExtra("exception", stackTrace);
                startActivity(intent);

                finish();
                System.exit(1);
            }
        });
        adapter = new MyListAdapter();              //ALWAYS BEFORE setContentView AND setup(), can't stress it enough...
        adapter.setNotifyOnChange(true);
        custom_action_adapter = new CustomActionAdapter();
        custom_action_adapter.setNotifyOnChange(true);
        file_explorer_adapter = new FileExplorerAdapter();
        file_explorer_adapter.setNotifyOnChange(true);
        /* Before setContentView so the first layout pass uses non–edge-to-edge insets (SDK 35). */
        WindowCompat.setDecorFitsSystemWindows(getWindow(), true);
        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q){
            getWindow().setStatusBarContrastEnforced(true);
        }
        setContentView(R.layout.activity_main);
        Toolbar tb = (Toolbar) findViewById(R.id.my_toolbar);
        setSupportActionBar(tb);
        /* Must match {@code setSupportActionBar} timing: options menu can inflate before {@link SetupTask#onPreExecute()}. */
        toolbar = tb;

        new SetupTask().executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }
    private class SetupTask extends AsyncTask<Void, String, Boolean>{
        LoadingDialog loadingDialog;
        @Override
        protected void onPreExecute(){
            pref = PreferenceManager.getDefaultSharedPreferences(MainActivity.this);
            pref_edit = pref.edit();
            if(!pref.getBoolean("disclaimerAccepted", false)){
                //First start
                new DisclaimerDialog().show(getFragmentManager(), "Disclaimer");
                // Warn if no typical su layout (SuperSU / Magisk / stock su)
                if(!RootEnvironment.hasTypicalSuBinary()){
                    ErrorDialog dialog = new ErrorDialog();
                    dialog.setTitle(getString(R.string.su_notfound_title));
                    dialog.setMessage(getString(R.string.su_notfound));
                    dialog.show(getFragmentManager(), "ErrorDialog");
                }
            }

            loadingDialog = new LoadingDialog();
            loadingDialog.setInitText(getString(R.string.starting_hijacker));
            loadingDialog.show(getFragmentManager(), "LoadingDialog");

            //Initialize the drawer
            mPlanetTitles = getResources().getStringArray(R.array.planets_array);
            mDrawerLayout = (DrawerLayout) findViewById(R.id.drawer_layout);
            mDrawerList = (ListView) findViewById(R.id.left_drawer);
            mDrawerList.setAdapter(new ArrayAdapter<String>(MainActivity.this, R.layout.drawer_list_item, R.id.navDrawerTv, mPlanetTitles){
                @Override
                public boolean isEnabled(int position){
                    if(position == FRAGMENT_CRACK || position == FRAGMENT_SETTINGS) return true;
                    return isMonitorDependentsEnabled();
                }
            });
            mDrawerList.setOnItemClickListener(new DrawerItemClickListener());
            toolbar = (Toolbar) findViewById(R.id.my_toolbar);
            toolbar.setOverflowIcon(overflow[0]);
        }
        @Override
        protected Boolean doInBackground(Void... params){
            Looper.prepare();
            //Initialize managers
            publishProgress(getString(R.string.init_managers));
            clipboard = (ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            mNotificationManager = (NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE);
            mFragmentManager = getFragmentManager();

            //Load device information
            publishProgress(getString(R.string.loading_device_information));
            PackageManager manager = MainActivity.this.getPackageManager();
            PackageInfo info = null;
            try{
                info = manager.getPackageInfo(MainActivity.this.getPackageName(), 0);
                versionName = info.versionName.replace(" ", "_");
                versionCode = info.versionCode;
            }catch(PackageManager.NameNotFoundException e){
                Log.e("HIJACKER/SetupTask", e.toString());
            }
            deviceModel = Build.MODEL;
            if(!deviceModel.startsWith(Build.MANUFACTURER)) deviceModel = Build.MANUFACTURER + " " + deviceModel;
            deviceModel = deviceModel.replace(" ", "_");
            arch = System.getProperty("os.arch");

            //Find views
            publishProgress(getString(R.string.init_views));
            ap_count = (TextView) findViewById(R.id.ap_count);
            st_count = (TextView) findViewById(R.id.st_count);
            progress = (ProgressBar) findViewById(R.id.progressBar);
            rootView = findViewById(R.id.fragment1);
            overflow[0] = getDrawable(R.drawable.overflow0);
            overflow[1] = getDrawable(R.drawable.overflow1);
            overflow[2] = getDrawable(R.drawable.overflow2);
            overflow[3] = getDrawable(R.drawable.overflow3);
            overflow[4] = getDrawable(R.drawable.overflow4);
            overflow[5] = getDrawable(R.drawable.overflow5);
            overflow[6] = getDrawable(R.drawable.overflow6);
            overflow[7] = getDrawable(R.drawable.overflow7);
            actionBar = getSupportActionBar();

            //Load defaults
            publishProgress(getString(R.string.loading_defaults));
            iface = getString(R.string.iface);
            prefix = getString(R.string.prefix);
            cap_dir = getString(R.string.cap_dir);
            enable_monMode = getString(R.string.enable_monMode);
            disable_monMode = getString(R.string.disable_monMode);
            monCheckCmd = getString(R.string.mon_check_default);
            enable_on_airodump = Boolean.parseBoolean(getString(R.string.enable_on_airodump));
            deauthWait = Integer.parseInt(getString(R.string.deauthWait));
            show_notif = Boolean.parseBoolean(getString(R.string.show_notif));
            show_details = Boolean.parseBoolean(getString(R.string.show_details));
            airOnStartup = Boolean.parseBoolean(getString(R.string.airOnStartup));
            debug = Boolean.parseBoolean(getString(R.string.debug));
            delete_extra = Boolean.parseBoolean(getString(R.string.delete_extra));
            always_cap = Boolean.parseBoolean(getString(R.string.always_cap));
            chroot_dir = getString(R.string.chroot_dir);
            monstart = Boolean.parseBoolean(getString(R.string.monstart));
            custom_chroot_cmd = "";
            cont_on_fail = Boolean.parseBoolean(getString(R.string.cont_on_fail));
            watchdog = Boolean.parseBoolean(getString(R.string.watchdog));
            target_deauth = Boolean.parseBoolean(getString(R.string.target_deauth));
            update_on_startup = Boolean.parseBoolean(getString(R.string.auto_update));

            //Load preferences
            publishProgress(getString(R.string.loading_preferences));
            load();

            //Initialize paths
            publishProgress(getString(R.string.init_files));
            path = getFilesDir().getAbsolutePath();
            File legacyHijacker = new File(Environment.getExternalStorageDirectory(), "Hijacker");
            File scopedHijacker;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                File ext = getExternalFilesDir(null);
                scopedHijacker = ext != null ? new File(ext, "Hijacker") : new File(path, "Hijacker");
                if (legacyHijacker.exists() && legacyHijacker.isDirectory() && !scopedHijacker.exists()) {
                    data_path = legacyHijacker.getAbsolutePath();
                } else {
                    data_path = scopedHijacker.getAbsolutePath();
                }
            } else {
                data_path = legacyHijacker.getAbsolutePath();
            }
            actions_path = data_path + "/actions";
            firm_backup_file = data_path + "/fw_bcmdhd.orig.bin";
            manufDBFile = path + "/manuf.db";
            File data_dir = new File(data_path);
            if(!data_dir.exists()){
                //Create directory, subdirectories and files
                data_dir.mkdir();

                //Move app files from other directories in /Hijacker
                File firm_backup_old = new File(Environment.getExternalStorageDirectory() + "/fw_bcmdhd.orig.bin");
                if(firm_backup_old.exists()){
                    firm_backup_old.renameTo(new File(data_path + "/fw_bcmdhd.orig.bin"));
                }

                File actions_dir_old = new File(Environment.getExternalStorageDirectory() + "/Hijacker-actions");
                if(actions_dir_old.exists()){
                    actions_dir_old.renameTo(new File(actions_path));
                }else{
                    new File(data_dir + "/actions").mkdir();
                }
            }

            //Initialize notifications
            publishProgress(getString(R.string.init_notifications));
            //Create intents
            Intent cancel_intent = new Intent(MainActivity.this, DismissReceiver.class);
            Intent stop_intent = new Intent(MainActivity.this, StopReceiver.class);
            Intent notificationIntent = new Intent(MainActivity.this, MainActivity.class);
            notificationIntent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent click_intent = PendingIntent.getActivity(MainActivity.this, 0, notificationIntent, piFlags);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel channel = new NotificationChannel(
                        NOTIFICATION_CHANNEL_ID,
                        getString(R.string.notification_title),
                        NotificationManager.IMPORTANCE_LOW);
                mNotificationManager.createNotificationChannel(channel);
            }

            //Create 'running' notification
            notif = new NotificationCompat.Builder(MainActivity.this, NOTIFICATION_CHANNEL_ID);
            notif.setContentTitle(getString(R.string.notification_title));
            notif.setContentText(" ");
            notif.setSmallIcon(R.drawable.ic_notification);
            if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.M){
                notif.setColor(getColor(R.color.colorAccent));
            }
            notif.setDeleteIntent(PendingIntent.getBroadcast(MainActivity.this.getApplicationContext(), 0, cancel_intent, piFlags));
            notif.addAction(R.drawable.stop_drawable, getString(R.string.stop_attacks), PendingIntent.getBroadcast(MainActivity.this.getApplicationContext(), 0, stop_intent, piFlags));
            notif.setContentIntent(click_intent);

            //Create 'error' notification (used by watchdog)
            error_notif = new NotificationCompat.Builder(MainActivity.this, NOTIFICATION_CHANNEL_ID);
            error_notif.setSmallIcon(R.drawable.ic_notification);
            if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.M){
                error_notif.setColor(getColor(android.R.color.holo_red_dark));
            }
            error_notif.setContentIntent(click_intent);
            error_notif.setVibrate(new long[]{500, 500});

            //Create 'handshake captured' notification (used by wpa_thread)
            handshake_notif = new NotificationCompat.Builder(MainActivity.this, NOTIFICATION_CHANNEL_ID);
            handshake_notif.setContentTitle(getString(R.string.handshake_captured));
            if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.M){
                handshake_notif.setColor(getColor(android.R.color.holo_green_dark));
            }
            handshake_notif.setSmallIcon(R.drawable.ic_notification);
            handshake_notif.setContentIntent(click_intent);
            handshake_notif.setVibrate(new long[]{500, 500});

            //Load strings for when they cannot be retrieved with getString or R.string
            publishProgress(getString(R.string.loading_strings));
            ST.not_connected = getString(R.string.not_connected);
            ST.paired = getString(R.string.paired) + ' ';

            //Setup tools
            publishProgress(getString(R.string.setting_up_tools));
            if(arch.equals("armv7l") || arch.equals("aarch64")){
                File bin = new File(path + "/bin");
                File lib = new File(path + "/lib");
                if(!bin.exists()){
                    if(!bin.mkdir()){
                        publishProgress(null, getString(R.string.bin_not_created));
                        return false;
                    }
                }
                if(!lib.exists()){
                    if(!lib.mkdir()){
                        publishProgress(null, getString(R.string.lib_not_created));
                        return false;
                    }
                }
                boolean install = true;
                // Tools bundle: 20 binaries in bin/ (libfakeioctl is native-built, see installBundledFakeioctl).
                if(bin.list().length==20 && info!=null){
                    if(info.versionCode==pref.getInt("tools_version", 0)){
                        if(debug) Log.d("HIJACKER/SetupTask", "Tools already installed");
                        install = false;
                    }else{
                        File manufDB = new File(manufDBFile);
                        if(manufDB.exists()) manufDB.delete();
                    }
                }
                if(install){
                    String tools_location = path + "/bin/";
                    String lib_location = path + "/lib/";
                    extract("airbase-ng", tools_location, true);
                    extract("aircrack-ng", tools_location, true);
                    extract("aireplay-ng", tools_location, true);
                    extract("airodump-ng", tools_location, true);
                    extract("besside-ng", tools_location, true);
                    extract("busybox", tools_location, true);
                    extract("ivstools", tools_location, true);
                    extract("iw", tools_location, true);
                    extract("iwconfig", tools_location, true);
                    extract("iwlist", tools_location, true);
                    extract("iwpriv", tools_location, true);
                    extract("kstats", tools_location, true);
                    extract("makeivs-ng", tools_location, true);
                    extract("mdk3", tools_location, true);
                    extract("nc", tools_location, true);
                    extract("packetforge-ng", tools_location, true);
                    extract("reaver", tools_location, true);
                    extract("reaver-wash", tools_location, true);
                    extract("wesside-ng", tools_location, true);
                    extract("wpaclean", tools_location, true);

                    runOne("cd " + path + "/bin; mv mdk3 mdk3bf; cp mdk3bf mdk3dos");

                    if(info!=null){
                        pref_edit.putInt("tools_version", info.versionCode);
                        pref_edit.apply();
                    }
                }
                busybox = path + "/bin/busybox";

                airodump_dir = path + "/bin/airodump-ng";
                aireplay_dir = path + "/bin/aireplay-ng";
                aircrack_dir = path + "/bin/aircrack-ng";
                mdk3bf_dir = path + "/bin/mdk3bf";
                mdk3dos_dir = path + "/bin/mdk3dos";
                reaver_dir = path + "/bin/reaver";
            }else{
                Log.e("HIJACKER/onCreate", "Device not armv7l or aarch64, can't install tools");
                busybox = "busybox";
                publishProgress(null, getString(R.string.not_armv7l));

                prefix = pref.getString("prefix", prefix);
                airodump_dir = "airodump-ng";
                aireplay_dir = "aireplay-ng";
                aircrack_dir = "aircrack-ng";
                mdk3bf_dir = "mdk3";
                mdk3dos_dir = "mdk3";
                reaver_dir = "reaver";
            }

            //Initialize RootFile
            publishProgress(getString(R.string.init_rootFile));
            RootFile.init();

            if(arch.equals("armv7l") || arch.equals("aarch64")){
                if(checkChroot() == CHROOT_FOUND){
                    toolsFromNethunterChroot = true;
                    prefix = "";
                    if(debug) Log.i("HIJACKER/SetupTask", "NetHunter chroot detected — aircrack-ng tools from Kali (no host LD_PRELOAD).");
                }else{
                    toolsFromNethunterChroot = false;
                    installBundledFakeioctl(path + "/lib/libfakeioctl.so", true);
                    prefix = "LD_PRELOAD=" + path + "/lib/libfakeioctl.so";
                }
            }else{
                toolsFromNethunterChroot = false;
            }

            //Initialize threads
            publishProgress(getString(R.string.init_threads));
            wpa_runnable = new Runnable(){
                @Override
                public void run(){
                    if(debug) Log.d("HIJACKER/wpa_thread", "Started wpa_thread");

                    Thread counter_thread = new Thread(new Runnable(){
                        @Override
                        public void run(){
                            if(debug) Log.d("HIJACKER/wpa_subthread", "wpa_subthread started");
                            try{
                                progress_int = 0;
                                while(progress_int<=deauthWait && wpacheckcont){
                                    Thread.sleep(1000);
                                    progress_int++;
                                    runInHandler(new Runnable(){
                                        @Override
                                        public void run(){
                                            progress.setProgress(progress_int);
                                        }
                                    });
                                }
                                if(wpacheckcont){
                                    runInHandler(new Runnable(){
                                        @Override
                                        public void run(){
                                            if(!background) Snackbar.make(findViewById(R.id.fragment1), getString(R.string.stopped_to_capture), Snackbar.LENGTH_SHORT).show();
                                            else Toast.makeText(MainActivity.this, getString(R.string.stopped_to_capture), Toast.LENGTH_SHORT).show();
                                            progress.setProgress(deauthWait);
                                            progress.setIndeterminate(true);
                                        }
                                    });
                                }
                            }catch(InterruptedException e){
                                Log.e("HIJACKER/Exception", "Caught Exception in wpa_subthread: " + e.toString());
                                runInHandler(new Runnable(){
                                    @Override
                                    public void run(){
                                        progress.setIndeterminate(false);
                                        progress.setProgress(deauthWait);
                                    }
                                });
                            }finally{
                                stop(PROCESS_AIREPLAY);
                            }
                            if(debug) Log.d("HIJACKER/wpa_subthread", "wpa_subthread finished");
                        }
                    });

                    boolean handshake_captured = false;
                    final String capfile = Airodump.getCapFile();
                    Shell shell = getFreeShell();
                    try{
                        if(capfile==null){
                            if(debug) Log.d("HIJACKER/wpa_thread", "cap file not found, airodump is probably not running...");
                        }else{
                            if(debug) Log.d("HIJACKER/wpa_thread", capfile);
                            wpacheckcont = true;
                            counter_thread.start();

                            BufferedReader out = shell.getShell_out();
                            String buffer;
                            while(!handshake_captured && wpacheckcont){
                                //Check loop
                                if(debug) Log.d("HIJACKER/wpa_thread", "Checking cap file...");
                                shell.run(cmdAircrack(capfile + "; echo ENDOFAIR"));
                                buffer = out.readLine();
                                if(buffer==null) break;
                                else{
                                    while(!buffer.equals("ENDOFAIR")){
                                        if(buffer.length()>=56){
                                            if(buffer.charAt(56)=='1' || buffer.charAt(56)=='2' || buffer.charAt(56)=='3'){
                                                handshake_captured = true;
                                                break;
                                            }
                                        }
                                        buffer = out.readLine();
                                    }
                                    Thread.sleep(700);
                                }
                            }
                        }
                    }catch(IOException | InterruptedException e){
                        Log.e("HIJACKER/Exception", "Caught Exception in wpa_thread: " + e.toString());
                    }finally{
                        wpacheckcont = false;
                        counter_thread.interrupt();
                        shell.done();
                        final boolean found = handshake_captured;
                        if(found) Airodump.startClean(is_ap);
                        runInHandler(new Runnable(){
                            @Override
                            public void run(){
                                Button crack_btn = (Button) findViewById(R.id.crack);
                                if(crack_btn!=null){
                                    //We are in IsolatedFragment
                                    crack_btn.setText(getString(R.string.crack));
                                }

                                if(found){
                                    if(!background){
                                        Snackbar s = Snackbar.make(findViewById(R.id.fragment1), getString(R.string.handshake_captured) + ' ' + capfile, Snackbar.LENGTH_LONG);
                                        s.setAction(R.string.crack, new View.OnClickListener(){
                                            @Override
                                            public void onClick(View v){
                                                CrackFragment.capfile_text = capfile;
                                                FragmentTransaction ft = mFragmentManager.beginTransaction();
                                                ft.replace(R.id.fragment1, new CrackFragment());
                                                ft.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN);
                                                ft.addToBackStack(null);
                                                ft.commitAllowingStateLoss();
                                            }
                                        });
                                        s.show();
                                    }else{
                                        handshake_notif.setContentText(getString(R.string.saved_in_file) + ' ' + capfile);
                                        mNotificationManager.notify(2, handshake_notif.build());
                                    }
                                    progress.setIndeterminate(false);
                                }
                                if(debug) Log.d("HIJACKER/wpa_thread", "wpa_thread finished");
                            }
                        });
                    }
                }
            };
            wpa_thread = new Thread(wpa_runnable);
            watchdogTask = new WatchdogTask(MainActivity.this);

            //Start threads
            publishProgress(getString(R.string.starting_threads));
            new Thread(new Runnable(){      //Thread to wait until the drawer is initialized and then highlight airodump
                @Override
                public void run(){
                    //Thread to wait for the drawer to be initialized, so that the first option (airodump) can be highlighted
                    try{
                        while(mDrawerList.getChildAt(0)==null){
                            Thread.sleep(100);
                        }
                        runInHandler(new Runnable(){
                            @Override
                            public void run(){
                                refreshDrawer();
                            }
                        });
                    }catch(InterruptedException ignored){}
                }
            }).start();

            //Start background service so the app won't get killed if it goes to the background
            publishProgress(getString(R.string.starting_pers_service));
            startService(new Intent(MainActivity.this, PersistenceService.class));

            //Load manufacturer HashMap
            publishProgress(getString(R.string.loading_manuf_db));
            manufHashMap = new HashMap<>();
            File db = new File(manufDBFile);
            if(db.exists() && pref.getInt("manuf_asset_version", 0) < MANUF_ASSET_VERSION){
                if(!db.delete()){
                    Log.e("HIJACKER/SetupTask", "Could not delete stale manufacturer database");
                }
            }
            if(!db.exists()){
                //Database has not been created
                try{
                    //Create the database
                    if(!db.createNewFile()){
                        Log.e("HIJACKER/SetupTask", "Error creating database file");
                    }else{
                        if(debug) Log.d("HIJACKER/SetupTask", "Creating manufacturer database...");
                        publishProgress(getString(R.string.building_manuf_db));
                        BufferedReader out = new BufferedReader(new InputStreamReader(getResources().getAssets().open("oui.txt")));
                        FileWriter in = new FileWriter(db);

                        //Load data from oui.txt and write to the new database file
                        final String base16Marker = "(base 16)";
                        String buffer = out.readLine();
                        while(buffer!=null){
                            String line = buffer.trim();
                            if(line.length() < 18 || !line.contains(base16Marker)){
                                buffer = out.readLine();
                                continue;
                            }
                            if(!line.substring(0, 6).matches("[0-9A-Fa-f]{6}")){
                                buffer = out.readLine();
                                continue;
                            }
                            int m = line.indexOf(base16Marker);
                            String manuf = line.substring(m + base16Marker.length()).trim();
                            if(manuf.isEmpty()){
                                buffer = out.readLine();
                                continue;
                            }
                            String mac = line.substring(0, 6).toUpperCase(Locale.US);
                            if(manufHashMap.get(mac)==null){
                                manufHashMap.put(mac, manuf);
                                in.write(mac + ";" + manuf + '\n');
                            }

                            buffer = out.readLine();
                        }
                        in.close();
                        out.close();
                        pref_edit.putInt("manuf_asset_version", MANUF_ASSET_VERSION).apply();
                        if(debug) Log.d("HIJACKER/SetupTask", "Manufacturer database built");
                    }
                }catch(IOException e){
                    Log.e("HIJACKER/SetupTask", e.toString());
                    manufHashMap = null;
                }
            }else{
                //Load database on the HashMap
                try{
                    //Database format:
                    //01B256;Manufacturer co.\n
                    BufferedReader out = new BufferedReader(new FileReader(db));

                    String buffer = out.readLine();
                    while(buffer!=null){
                        String mac = buffer.substring(0, buffer.indexOf(';')).toUpperCase(Locale.US);
                        String manuf = buffer.substring(buffer.indexOf(';')+1);
                        manufHashMap.put(mac, manuf);
                        buffer = out.readLine();
                    }
                }catch(IOException e){
                    Log.e("HIJACKER/SetupTask", e.toString());
                    manufHashMap = null;
                }
            }

            mergeUserOuiCaptureFile();
            MacVendorFallback.loadPendingFromDisk();

            boolean storageReadable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    || ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;
            if(storageReadable){
                //Load custom actions
                publishProgress(getString(R.string.loading_custom_actions));
                CustomAction.load();

                //Create or read aliases file
                publishProgress(getString(R.string.loading_aliases));
                loadAliases();
            }

            //Checking permissions
            publishProgress(getString(R.string.checking_permissions));
            ArrayList<String> permList = new ArrayList<>();
            permList.add(Manifest.permission.CHANGE_WIFI_STATE);
            permList.add(Manifest.permission.ACCESS_WIFI_STATE);
            permList.add(Manifest.permission.ACCESS_NETWORK_STATE);
            permList.add(Manifest.permission.INTERNET);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                permList.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
                permList.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permList.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            ActivityCompat.requestPermissions(MainActivity.this, permList.toArray(new String[0]), 0);

            //Check for updates
            if(update_on_startup){
                if(internetAvailable(MainActivity.this)){
                    publishProgress(getString(R.string.checking_for_updates));
                    checkForUpdate(MainActivity.this, false);
                }else{
                    //Spawn new thread to wait for internet connection
                    //This should be changed to a broadcast receiver
                    new Thread(new Runnable(){
                        @Override
                        public void run(){
                            try{
                                while(!internetAvailable(MainActivity.this)){
                                    Thread.sleep(1000);
                                }
                                checkForUpdate(MainActivity.this, false);
                            }catch(InterruptedException ignored){}
                        }
                    }).start();
                }
            }

            //Delete old report, it's not needed if no exception is thrown up to this point
            publishProgress(getString(R.string.deleting_bug_report));
            File report = new File(Environment.getExternalStorageDirectory() + "/report.txt");
            if(report.exists()) report.delete();

            return true;
        }
        @Override
        protected void onProgressUpdate(String... progress){
            if(progress[0]!=null){
                //Update loading dialog with progress[0]
                loadingDialog.setText(progress[0]);
            }else if(progress[1]!=null){
                //Show error message with progress[1]
                ErrorDialog dialog = new ErrorDialog();
                dialog.setMessage(progress[1]);
                dialog.show(getFragmentManager(), "ErrorDialog");
            }
        }
        @Override
        protected void onPostExecute(final Boolean success){
            if(!success){
                if(debug) Log.d("HIJACKER/autostart", "SetupTask.onPostExecute success=false — main() not run");
                return;
            }
            loadingDialog.setText(getString(R.string.starting_hijacker));

            if(watchdog){
                watchdogTask.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
            }

            //Load default fragment (airodump)
            if(mFragmentManager.getBackStackEntryCount()==0){
                FragmentTransaction ft = mFragmentManager.beginTransaction();
                ft.replace(R.id.fragment1, new MyListFragment());
                ft.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN);
                ft.addToBackStack(null);
                ft.commitAllowingStateLoss();
            }

            loadingDialog.dismissAllowingStateLoss();
            setupMonitorStateFab();

            //Start
            boolean disclaimerOk = pref.getBoolean("disclaimerAccepted", false);
            if(debug){
                Log.d("HIJACKER/autostart", "onPostExecute disclaimerAccepted=" + disclaimerOk
                        + " airOnStartup=" + airOnStartup + " toolsFromNethunterChroot=" + toolsFromNethunterChroot);
            }
            if(disclaimerOk){
                if(toolsFromNethunterChroot){
                    NethunterChrootSession.startBootstrapIfNeeded();
                }
                if(debug) Log.d("HIJACKER/autostart", "onPostExecute calling main()");
                main();
            }else{
                if(debug) Log.d("HIJACKER/autostart", "onPostExecute skip main() until disclaimer accepted");
            }
        }
    }

    void extract(String filename, String out_dir, boolean chmod){
        File f = new File(out_dir, filename);
        if(f.exists()) f.delete();          //Delete file in case it's outdated
        try{
            InputStream in = getResources().getAssets().open(filename);
            FileOutputStream out = new FileOutputStream(f);

            byte[] buf = new byte[BUFFER_SIZE];
            int len;
            while((len = in.read(buf))>0){
                out.write(buf, 0, len);
            }
            in.close();
            out.close();
            if(chmod){
                runOne("chmod 755 " + out_dir + "/" + filename);
            }
        }catch(IOException e){
            Log.e("HIJACKER/FileProvider", "Exception copying from assets", e);
        }
    }

    /**
     * Writes {@code libfakeioctl.so} to {@code destPath} for {@code LD_PRELOAD}. Always prefers
     * {@link #BUNDLED_PRELOAD_ABI_WHEN_V7_TOOLS} so the ELF class matches bundled 32-bit tools; the
     * app's {@code nativeLibraryDir} on 64-bit installs is arm64 and must not be used for them.
     */
    void installBundledFakeioctl(String destPath, boolean chmod){
        File out = new File(destPath);
        if(out.exists()) out.delete();
        ApplicationInfo ai = getApplicationContext().getApplicationInfo();
        try(ZipFile zf = new ZipFile(ai.sourceDir)){
            ZipEntry chosen = zf.getEntry("lib/" + BUNDLED_PRELOAD_ABI_WHEN_V7_TOOLS + "/libfakeioctl.so");
            if(chosen == null){
                for(String abi : Build.SUPPORTED_ABIS){
                    ZipEntry e = zf.getEntry("lib/" + abi + "/libfakeioctl.so");
                    if(e != null){
                        chosen = e;
                        break;
                    }
                }
            }
            if(chosen == null) throw new IOException("libfakeioctl.so missing from APK");
            try(InputStream in = zf.getInputStream(chosen);
                FileOutputStream os = new FileOutputStream(out)){
                byte[] buf = new byte[BUFFER_SIZE];
                int len;
                while((len = in.read(buf)) > 0){
                    os.write(buf, 0, len);
                }
            }
            if(chmod) runOne("chmod 755 " + destPath);
        }catch(IOException e){
            Log.e("HIJACKER/installBundledFakeioctl", "Failed to install libfakeioctl", e);
        }
    }
    public void main(){
        if(debug) Log.d("HIJACKER/autostart", "main() entry airOnStartup=" + airOnStartup + " nhChroot=" + toolsFromNethunterChroot);
        if(monitorFabDesiredOn){
            MonitorMode.ensureMonitorModeBeforeCapture();
        }
        runOne("mkdir " + cap_dir);

        Airodump.stop(false);
        stop(PROCESS_AIREPLAY);
        stop(PROCESS_MDK_BF);
        stop(PROCESS_MDK_DOS);
        stop(PROCESS_AIRCRACK);
        stop(PROCESS_REAVER);
        if(!monitorFabDesiredOn){
            new Thread(() -> {
                try{
                    Thread.sleep(400);
                }catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                }
                MonitorMode.ensureDisabledAfterAirodumpStop();
                MonitorMode.invalidateProbeCache();
            }, "monFabBootDisable").start();
        }
        if(airOnStartup && monitorFabDesiredOn){
            Runnable starter = new Runnable(){
                @Override
                public void run(){
                    boolean running = Airodump.isRunning();
                    if(debug){
                        Log.d("HIJACKER/autostart", "autostart starter run airOnStartup=" + airOnStartup + " Airodump.isRunning()=" + running);
                    }
                    if(airOnStartup && monitorFabDesiredOn && !running){
                        /*
                         * main() already called Airodump.stop(false). clearScanOptions() avoids reset()'s extra
                         * stop. startAfterMainStopped() skips start()'s leading stop — otherwise NH runs
                         * killall/su twice in a row (main stop then start stop) immediately before execSuC.
                         */
                        if(debug) Log.d("HIJACKER/autostart", "autostart clearScanOptions()+startAfterMainStopped()");
                        Airodump.clearScanOptions();
                        Airodump.startAfterMainStopped();
                    }else{
                        if(debug) Log.d("HIJACKER/autostart", "autostart skipped (pref off or scan already running)");
                    }
                }
            };
            /*
             * Do not gate autostart on {@link NethunterChrootSession#runWhenReady}: if bootstrap stays
             * ST_BOOTING (e.g. stuck reading the chroot bash marker), the starter never leaves
             * readyQueue while manual Start still works via {@code execSuC} + prepare/embedded bootkali.
             */
            if(debug){
                Log.d("HIJACKER/autostart", "main() handler.post(autostart starter) looper=" + (Looper.myLooper() == Looper.getMainLooper()));
            }
            handler.post(starter);
        }else{
            if(debug) Log.d("HIJACKER/autostart", "main() airOnStartup=false — no starter posted");
        }
    }

    public static void _startAireplay(final String str){
        if(!isMonitorDependentsEnabled()){
            toastMonitorFabBlocked();
            return;
        }
        try{
            String cmd = cmdAireplay("-D --ignore-negative-one " + str + " " + iface);
            if(debug) Log.d("HIJACKER/_startAireplay", "su -c " + cmd);
            execSuC(cmd);
            last_action = System.currentTimeMillis();
        }catch(IOException e){ Log.e("HIJACKER/Exception", "Caught Exception in _startAireplay() start block: " + e.toString()); }
        runInHandler(new Runnable(){
            @Override
            public void run(){
                menu.getItem(3).setEnabled(true);       //Enable 'Stop aireplay' button
                refreshState();
                notification();
            }
        });
    }
    public static void startAireplay(String mac){
        //Disconnect all clients from mac
        aireplay_running = AIREPLAY_DEAUTH;
        _startAireplay("--deauth 0 -a " + mac);
    }
    public static void startAireplay(String target, String client){
        //Disconnect client client from ap target
        aireplay_running = AIREPLAY_DEAUTH;
        _startAireplay("--deauth 0 -a " + target + " -c " + client);
    }
    public static void startAireplayWEP(AP ap){
        //Increase IV generation from ap mac to crack a wep network
        aireplay_running = AIREPLAY_WEP;
        _startAireplay("--fakeauth 0 -a " + ap.mac + " -e " + ap.essid);
        //_startAireplay("--arpreplay -b " + ap.mac);       //Aireplay tries to open a file at a read-only system
        //_startAireplay("--caffe-latte -b " + ap.mac);     //don't know where
    }

    //There are 2 mdk3 binaries with different names, so the app can stop each one separately
    public static void startBeaconFlooding(String str){
        if(!isMonitorDependentsEnabled()){
            toastMonitorFabBlocked();
            return;
        }
        try{
            String cmd = cmdMdk3Bf(iface + " b -m ");
            if(str!=null) cmd += str;
            if(debug) Log.d("HIJACKER/MDK3", "su -c " + cmd);
            execSuC(cmd);
        }catch(IOException e){ Log.e("HIJACKER/startBF", e.toString()); }
        last_action = System.currentTimeMillis();
        bf = true;

        runInHandler(new Runnable(){
            @Override
            public void run(){
                refreshState();
                notification();
            }
        });
    }
    public static void startAdos(String str){
        if(!isMonitorDependentsEnabled()){
            toastMonitorFabBlocked();
            return;
        }
        try{
            String cmd = cmdMdk3Dos(iface + " a -m");
            cmd += str==null ? "" : " -i " + str;
            if(debug) Log.d("HIJACKER/MDK3", "su -c " + cmd);
            execSuC(cmd);
        }catch(IOException e){ Log.e("HIJACKER/startAdos", e.toString()); }
        last_action = System.currentTimeMillis();
        ados = true;

        runInHandler(new Runnable(){
            @Override
            public void run(){
                refreshState();
                notification();
            }
        });
    }

    public static ArrayList<Integer> getPIDs(String process_name){
        if(process_name==null) return null;

        Shell shell = getFreeShell();
        ArrayList<Integer> list = new ArrayList<>();
        shell.run(busybox + " pidof " + process_name + "; echo ENDOFPIDOF");
        BufferedReader out = shell.getShell_out();
        String buffer = null;
        try{
            while(buffer==null) buffer = out.readLine();
            while(!buffer.equals("ENDOFPIDOF")){
                String[] temp = buffer.split(" ");
                try{
                    for(String tmp : temp){
                        list.add(Integer.parseInt(tmp));
                    }
                }catch(NumberFormatException e){
                    Log.e("HIJACKER/getPIDs", "Exception: " + e.toString());
                }
                buffer = out.readLine();
            }
        }catch(IOException e){
            Log.e("HIJACKER/getPIDs", "Exception: " + e.toString());
            list = null;
        }
        shell.done();
        return list;
    }

    /**
     * Low-volume INFO for monitor / iface teardown diagnosis. Filter: {@code adb logcat -s HIJACKER/monTeardown}
     */
    public static void logMonTeardown(String msg){
        Log.i("HIJACKER/monTeardown", msg);
    }

    /**
     * PIDs visible in the host namespace only — NetHunter chroot children are often absent from {@code pidof}
     * on the host even when tools are running.
     */
    public static String formatHostCaptureProcs(){
        ArrayList<Integer> ad = getPIDs("airodump-ng");
        ArrayList<Integer> ar = getPIDs("aireplay-ng");
        String adS = ad == null ? "?" : (ad.isEmpty() ? "none" : ad.toString());
        String arS = ar == null ? "?" : (ar.isEmpty() ? "none" : ar.toString());
        return "hostPids airodump-ng=" + adS + " aireplay-ng=" + arS;
    }

    /** First line of {@code ip link show} for {@link #iface} (or wlan0), from a root shell. */
    public static String ipLinkOneLineRoot(){
        String ifn = iface;
        if(ifn == null || ifn.trim().isEmpty()){
            ifn = "wlan0";
        }
        if(!ifn.matches("[a-zA-Z0-9._-]+")){
            ifn = "wlan0";
        }
        String end = "HJIP_" + System.nanoTime();
        Shell sh = getFreeShell();
        sh.run("(ip -o link show dev " + ifn + " 2>&1 || echo '<missing>') | head -1; echo " + end);
        String line = getLastLine(sh.getShell_out(), end);
        sh.done();
        return line == null ? "if=" + ifn + " <no output>" : "if=" + ifn + ' ' + line;
    }

    public static ArrayList<Integer> getPIDs(int pr){
        switch(pr){
            case PROCESS_AIRODUMP:
                return getPIDs("airodump-ng");
            case PROCESS_AIREPLAY:
                return getPIDs("aireplay-ng");
            case PROCESS_MDK_BF:
                return getPIDs(mdkPidofToken(false));
            case PROCESS_MDK_DOS:
                return getPIDs(mdkPidofToken(true));
            case PROCESS_AIRCRACK:
                return getPIDs("aircrack-ng");
            case PROCESS_REAVER:
                return getPIDs("reaver");
            default:
                Log.e("HIJACKER/getPIDs", "Method called with invalid pr code");
                throw new UnsupportedOperationException("getPIDs() called with invalid pr code");
            }
    }
    public static void stop(int pr){
        if(debug) Log.d("HIJACKER/stop", "stop(" + pr + ") called");
        last_action = System.currentTimeMillis();
        switch(pr){
            case PROCESS_AIRODUMP:
                Airodump.stop();
                return;
            case PROCESS_AIREPLAY:
                runInHandler(new Runnable(){
                    @Override
                    public void run(){
                        if(menu!=null) menu.getItem(3).setEnabled(false);
                    }
                });
                progress_int = deauthWait;
                runOne(busybox + " kill $(" + busybox + " pidof aireplay-ng)");
                if(is_ap==null && aireplay_running==AIREPLAY_DEAUTH && Airodump.isRunning()){
                    //Aireplay was just deauthenticating so airodump has locked a channel, no more needed
                    Airodump.startClean();
                }
                AP.currentTargetDeauth.clear();
                aireplay_running = 0;
                break;
            case PROCESS_MDK_BF:
                if(currentFragment==FRAGMENT_MDK){
                    runInHandler(new Runnable(){
                        @Override
                        public void run(){
                            MDKFragment.bf_switch.setChecked(false);
                        }
                    });
                }

                bf = false;
                runOne(busybox + " kill $(" + busybox + " pidof " + mdkPidofToken(false) + ')');
                break;
            case PROCESS_MDK_DOS:
                if(currentFragment==FRAGMENT_MDK){
                    runInHandler(new Runnable(){
                        @Override
                        public void run(){
                            MDKFragment.ados_switch.setChecked(false);
                        }
                    });
                }

                ados = false;
                runOne(busybox + " kill $(" + busybox + " pidof " + mdkPidofToken(true) + ')');
                break;
            case PROCESS_AIRCRACK:
                CrackFragment.stopCracking();
                runOne(busybox + " kill $(" + busybox + " pidof aircrack-ng)");
                break;
            case PROCESS_REAVER:
                ReaverFragment.stopReaver();
                runOne(busybox + " kill $(" + busybox + " pidof reaver)");
                break;
            default:
                runOne(busybox + " kill " + pr);
                break;
        }
        runInHandler(new Runnable(){
            @Override
            public void run(){
                refreshState();
                notification();
            }
        });
    }
    public static void stopWPA(){
        wpacheckcont = false;
        if(wpa_thread != null) wpa_thread.interrupt();
    }

    /**
     * Whether Wi‑Fi capture / injection features may run: FAB requests monitor on, and either we have no
     * mon probe ({@code null}) or it reports monitor active ({@code true}).
     */
    public static boolean isMonitorDependentsEnabled(){
        if(!monitorFabDesiredOn) return false;
        if(monitorFabLastDetected == null) return true;
        return Boolean.TRUE.equals(monitorFabLastDetected);
    }

    public static void toastMonitorFabBlocked(){
        if(appContext == null) return;
        Toast.makeText(appContext, R.string.monitor_fab_required, Toast.LENGTH_SHORT).show();
    }

    /**
     * Worker-thread: when the user wants monitor off, kill capture tools and run {@code disable_monMode}.
     */
    static void performMonitorDesiredOffTeardownSync(){
        MonitorMode.invalidateProbeCache();
        Boolean mon = MonitorMode.probeInMonitorMode();
        boolean procBusy = Airodump.isRunning() || aireplay_running != 0 || bf || ados;
        if(!procBusy){
            ArrayList<Integer> ad = getPIDs("airodump-ng");
            ArrayList<Integer> ar = getPIDs("aireplay-ng");
            ArrayList<Integer> mdk1 = getPIDs(mdkPidofToken(false));
            ArrayList<Integer> mdk2 = getPIDs(mdkPidofToken(true));
            ArrayList<Integer> ac = getPIDs("aircrack-ng");
            ArrayList<Integer> rv = getPIDs("reaver");
            procBusy = (ad != null && !ad.isEmpty()) || (ar != null && !ar.isEmpty())
                    || (mdk1 != null && !mdk1.isEmpty()) || (mdk2 != null && !mdk2.isEmpty())
                    || (ac != null && !ac.isEmpty()) || (rv != null && !rv.isEmpty());
        }
        if(!procBusy && !Boolean.TRUE.equals(mon)){
            return;
        }
        if(debug) Log.d("HIJACKER/monFab", "performMonitorDesiredOffTeardownSync (procBusy=" + procBusy + " mon=" + mon + ')');
        Airodump.stop(false);
        stop(PROCESS_AIREPLAY);
        stop(PROCESS_MDK_BF);
        stop(PROCESS_MDK_DOS);
        stop(PROCESS_AIRCRACK);
        stop(PROCESS_REAVER);
        try{
            Thread.sleep(400);
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
        }
        MonitorMode.ensureDisabledAfterAirodumpStop();
        MonitorMode.invalidateProbeCache();
    }

    /** Call from the main thread only. */
    static void applyMonitorDependentsEnabledState(){
        if(menu != null){
            android.view.MenuItem stopRun = menu.findItem(R.id.stop_run);
            if(stopRun != null){
                if(!isMonitorDependentsEnabled()){
                    stopRun.setIcon(R.drawable.start_drawable);
                    stopRun.setTitle(R.string.start);
                    stopRun.setEnabled(false);
                }else{
                    stopRun.setEnabled(true);
                    if(Airodump.isRunning()){
                        stopRun.setIcon(R.drawable.stop_drawable);
                        stopRun.setTitle(R.string.stop);
                    }else{
                        stopRun.setIcon(R.drawable.start_drawable);
                        stopRun.setTitle(R.string.start);
                    }
                }
            }
            android.view.MenuItem stopAr = menu.findItem(R.id.stop_aireplay);
            if(stopAr != null){
                stopAr.setEnabled(aireplay_running != 0);
            }
        }
        if(mDrawerList != null && mDrawerList.getAdapter() != null){
            ((android.widget.BaseAdapter)mDrawerList.getAdapter()).notifyDataSetChanged();
        }
        refreshMonitorFabDependentFragments();
        refreshState();
    }

    static void refreshMonitorFabDependentFragments(){
        if(mFragmentManager == null) return;
        Fragment f = mFragmentManager.findFragmentById(R.id.fragment1);
        if(f instanceof MDKFragment){
            ((MDKFragment)f).applyMonFabGating();
        }else if(f instanceof ReaverFragment){
            ((ReaverFragment)f).applyMonFabGating();
        }else if(f instanceof CustomActionFragment){
            ((CustomActionFragment)f).applyMonFabGating();
        }else if(f instanceof IsolatedFragment){
            ((IsolatedFragment)f).applyMonFabGating();
        }
    }

    /** Always main looper — static init order must not bind to a background thread's {@link Looper}. */
    public static Handler handler = new Handler(Looper.getMainLooper());
    public static void runInHandler(Runnable runnable){
        handler.post(runnable);
    }

    private static final Runnable monFabProbeRunnable = new Runnable(){
        @Override
        public void run(){
            if(sMonitorFab != null){
                new Thread(() -> {
                    try{
                        if(!monitorFabDesiredOn){
                            synchronized(MON_FAB_ENFORCE_LOCK){
                                if(!monitorFabDesiredOn){
                                    performMonitorDesiredOffTeardownSync();
                                }
                            }
                        }
                        MonitorMode.invalidateProbeCache();
                        Boolean d = MonitorMode.probeInMonitorMode();
                        final Boolean dFinal = d;
                        runInHandler(() -> {
                            monitorFabLastDetected = dFinal;
                            if(sMonitorFab != null) sMonitorFab.setDetected(dFinal);
                            applyMonitorDependentsEnabledState();
                        });
                    }catch(Throwable t){
                        if(debug) Log.e("HIJACKER/monFab", "probe/enforce: " + t);
                    }
                }, "monFabProbe").start();
            }
            handler.postDelayed(this, MON_FAB_PROBE_MS);
        }
    };

    private static Snackbar scanBusySnackbar;
    private static Snackbar bootkaliPreparingSnackbar;

    /** Bottom snackbar for long-running scan stop / start (NetHunter chroot, pipe join, su). */
    static void showScanBusySnackbar(int messageResId){
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(rootView == null) return;
                dismissScanBusySnackbar();
                scanBusySnackbar = Snackbar.make(rootView, messageResId, Snackbar.LENGTH_INDEFINITE);
                scanBusySnackbar.show();
            }
        });
    }

    static void dismissScanBusySnackbar(){
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(scanBusySnackbar != null){
                    scanBusySnackbar.dismiss();
                    scanBusySnackbar = null;
                }
            }
        });
    }

    static void showBootkaliPreparingSnackbar(){
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(rootView == null) return;
                dismissBootkaliPreparingSnackbar();
                bootkaliPreparingSnackbar = Snackbar.make(rootView, R.string.bootkali_preparing_toast, Snackbar.LENGTH_INDEFINITE);
                bootkaliPreparingSnackbar.show();
            }
        });
    }

    static void dismissBootkaliPreparingSnackbar(){
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(bootkaliPreparingSnackbar != null){
                    bootkaliPreparingSnackbar.dismiss();
                    bootkaliPreparingSnackbar = null;
                }
            }
        });
    }

    /**
     * Same UI path as {@link WatchdogTask#onProgressUpdate(String...)} for errors raised outside the task
     * (e.g. chroot airodump start deadline on the main {@link Handler}).
     */
    public static void publishWatchdogError(final String title){
        if(appContext == null) return;
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(background){
                    error_notif.setContentTitle(appContext.getString(R.string.watchdog_notif_title));
                    error_notif.setContentText(title);
                    mNotificationManager.notify(1, error_notif.build());
                }else{
                    ErrorDialog dialog = new ErrorDialog();
                    dialog.setTitle(title);
                    dialog.setMessage(appContext.getString(R.string.watchdog_message));
                    dialog.show(mFragmentManager, "ErrorDialog");
                }
            }
        });
    }

    static void load(){
        //Load Preferences
        if(debug) Log.d("HIJACKER/load", "Loading preferences...");

        iface = pref.getString("iface", iface);
        if(!(arch.equals("armv7l") || arch.equals("aarch64"))){
            prefix = pref.getString("prefix", prefix);
        }
        deauthWait = Integer.parseInt(pref.getString("deauthWait", Integer.toString(deauthWait)));
        chroot_dir = pref.getString("chroot_dir", chroot_dir);
        monstart = pref.getBoolean("monstart", monstart);
        cap_dir = pref.getString("cap_dir", cap_dir);
        enable_monMode = pref.getString("enable_monMode", enable_monMode);
        disable_monMode = pref.getString("disable_monMode", disable_monMode);
        monCheckCmd = pref.getString("mon_check", monCheckCmd);
        enable_on_airodump = pref.getBoolean("enable_on_airodump", enable_on_airodump);
        show_notif = pref.getBoolean("show_notif", show_notif);
        show_details = pref.getBoolean("show_details", show_details);
        airOnStartup = pref.getBoolean("airOnStartup", airOnStartup);
        debug = pref.getBoolean("debug", debug);
        watchdog = pref.getBoolean("watchdog", watchdog);
        target_deauth = pref.getBoolean("target_deauth", target_deauth);
        delete_extra = pref.getBoolean("delete_extra", delete_extra);
        try{
            always_cap = pref.getBoolean("always_cap", always_cap);
        }catch(ClassCastException e){
            pref_edit.putBoolean("always_cap", false);
            pref_edit.commit();
        }
        custom_chroot_cmd = pref.getString("custom_chroot_cmd", custom_chroot_cmd);
        cont_on_fail = pref.getBoolean("cont_on_fail", cont_on_fail);
        update_on_startup = pref.getBoolean("update_on_startup", update_on_startup);
        monitorFabDesiredOn = pref.getBoolean(PREF_MON_FAB_DESIRED, true);
        progress.setMax(deauthWait);
        progress.setProgress(deauthWait);
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(sMonitorFab != null) sMonitorFab.setDesiredOn(monitorFabDesiredOn);
                applyMonitorDependentsEnabledState();
            }
        });
    }
    static void loadAliases(){
        aliases_file = new File(data_path + "/aliases.txt");
        try{
            if(!aliases_file.exists()){
                aliases_file.createNewFile();
            }else{
                if(debug) Log.d("HIJACKER/loadAliases", "Reading aliases file...");
                try{
                    BufferedReader aliases_out = new BufferedReader(new FileReader(aliases_file));
                    String buffer = aliases_out.readLine();
                    while(buffer!=null){
                        //Line format: 00:11:22:33:44:55 Alias
                        if(buffer.charAt(17)==' ' && buffer.length()>18){
                            String mac = buffer.substring(0, 17);
                            String alias = buffer.substring(18);
                            aliases.put(mac, alias);
                        }else{
                            Log.e("HIJACKER/loadAliases", "Aliases file format error: " + buffer);
                        }
                        buffer = aliases_out.readLine();
                    }
                    aliases_out.close();
                }catch(IOException e){
                    Log.e("HIJACKER/loadAliases1", e.toString());
                }
            }
            aliases_in = new FileWriter(aliases_file, true);
        }catch(Exception e){
            Log.e("HIJACKER/loadAliases2", e.toString());
            aliases_in = null;
        }
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item){
        switch(item.getItemId()){
            case R.id.reset:
                Airodump.stop(false);
                Tile.clear();
                Tile.onCountsChanged();
                Airodump.startClean();
                return true;

            case R.id.stop_run:
                if(Airodump.isRunning()) stop(PROCESS_AIRODUMP);
                else Airodump.start();
                return true;

            case R.id.stop_aireplay:
                stop(PROCESS_AIREPLAY);
                return true;

            case R.id.filter:
                new FiltersDialog().show(mFragmentManager, "FiltersDialog");
                return true;

            case R.id.settings:
                if(currentFragment!=FRAGMENT_SETTINGS){
                    FragmentTransaction ft = mFragmentManager.beginTransaction();
                    ft.replace(R.id.fragment1, new SettingsFragment());
                    ft.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN);
                    ft.addToBackStack(null);
                    ft.commitAllowingStateLoss();
                }
                return true;

            case R.id.export:
                new ExportDialog().show(mFragmentManager, "ExportDialog");
                return true;

            default:
                return super.onOptionsItemSelected(item);
        }
    }
    @Override
    protected void onDestroy(){
        notif_on = false;
        mNotificationManager.cancelAll();
        CustomAction.save();
        watchdogTask.cancel(true);
        Airodump.stop(false);
        stop(PROCESS_AIREPLAY);
        stop(PROCESS_MDK_BF);
        stop(PROCESS_MDK_DOS);
        stop(PROCESS_AIRCRACK);
        stop(PROCESS_REAVER);
        MonitorMode.ensureDisabledAfterAirodumpStop();
        RootFile.finish();
        Shell.exitAll();
        stopService(new Intent(this, PersistenceService.class));
        NethunterChrootSession.shutdown();
        super.onDestroy();
        System.exit(0);
    }
    @Override
    protected void onResume(){
        super.onResume();
        notif_on = false;
        background = false;
        if(mNotificationManager!=null) mNotificationManager.cancelAll();
        handler.removeCallbacks(monFabProbeRunnable);
        handler.post(monFabProbeRunnable);
        runInHandler(new Runnable(){
            @Override
            public void run(){
                applyMonitorDependentsEnabledState();
            }
        });
    }
    @Override
    protected void onPause(){
        super.onPause();
        handler.removeCallbacks(monFabProbeRunnable);
    }

    void setupMonitorStateFab(){
        MonitorStateFab fab = findViewById(R.id.monitor_state_fab);
        if(fab == null) return;
        sMonitorFab = fab;
        fab.setDesiredOn(monitorFabDesiredOn);
        fab.setOnClickListener(new View.OnClickListener(){
            @Override
            public void onClick(View v){
                monitorFabDesiredOn = !monitorFabDesiredOn;
                pref_edit.putBoolean(PREF_MON_FAB_DESIRED, monitorFabDesiredOn).apply();
                fab.setDesiredOn(monitorFabDesiredOn);
                new Thread(() -> {
                    if(monitorFabDesiredOn){
                        MonitorMode.applyUserMonitorRequest(true);
                    }else{
                        synchronized(MON_FAB_ENFORCE_LOCK){
                            performMonitorDesiredOffTeardownSync();
                        }
                    }
                    MonitorMode.invalidateProbeCache();
                    Boolean d = MonitorMode.probeInMonitorMode();
                    runInHandler(() -> {
                        monitorFabLastDetected = d;
                        if(sMonitorFab != null) sMonitorFab.setDetected(d);
                        applyMonitorDependentsEnabledState();
                    });
                }, "monFabApply").start();
            }
        });
        handler.removeCallbacks(monFabProbeRunnable);
        handler.post(monFabProbeRunnable);
        applyMonitorDependentsEnabledState();
    }
    @Override
    protected void onStop(){
        super.onStop();
        background = true;
        if(show_notif){
            notif_on = true;
            notification();
        }
    }
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event){
        if(keyCode==KeyEvent.KEYCODE_BACK){
            if(mDrawerLayout.isDrawerOpen(mDrawerList)){
                mDrawerLayout.closeDrawer(mDrawerList);
            }else if(mFragmentManager.getBackStackEntryCount()>1){
                mFragmentManager.popBackStackImmediate();
            }else{
                new ExitDialog().show(mFragmentManager, "ExitDialog");
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
    @Override
    public boolean onCreateOptionsMenu(Menu menu){
        MainActivity.menu = menu;
        getMenuInflater().inflate(R.menu.toolbar, menu);
        if(airOnStartup){
            menu.getItem(1).setIcon(R.drawable.stop_drawable);
            menu.getItem(1).setTitle(R.string.stop);
        }
        menu.getItem(3).setEnabled(false);
        applyMonitorDependentsEnabledState();
        return true;
    }
    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String permissions[], @NonNull int[] grantResults) {
        if(requestCode==0){
            boolean storageOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
            for (int i = 0; i < permissions.length; i++) {
                if (Manifest.permission.READ_EXTERNAL_STORAGE.equals(permissions[i])) {
                    storageOk = grantResults[i] == PackageManager.PERMISSION_GRANTED;
                    break;
                }
            }
            if (storageOk) {
                CustomAction.load();
                loadAliases();
            }
        }
    }
    @SuppressLint("MissingSuperCall")
    @Override
    protected void onSaveInstanceState(Bundle outState){
        //No call for super(), avoid IllegalStateException on FragmentManagerImpl.checkStateLoss.
    }

    @Override
    public void onStart(){
        super.onStart();
    }

    private class DrawerItemClickListener implements ListView.OnItemClickListener {
        @Override
        public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
            if(currentFragment!=position){
                FragmentTransaction ft = mFragmentManager.beginTransaction();
                switch(position){
                    case FRAGMENT_AIRODUMP:
                        ft.replace(R.id.fragment1, is_ap==null ? new MyListFragment() : new IsolatedFragment());
                        break;
                    case FRAGMENT_MDK:
                        ft.replace(R.id.fragment1, new MDKFragment());
                        break;
                    case FRAGMENT_CRACK:
                        ft.replace(R.id.fragment1, new CrackFragment());
                        break;
                    case FRAGMENT_REAVER:
                        ft.replace(R.id.fragment1, new ReaverFragment());
                        break;
                    case FRAGMENT_CUSTOM:
                        ft.replace(R.id.fragment1, new CustomActionFragment());
                        break;
                    case FRAGMENT_SETTINGS:
                        ft.replace(R.id.fragment1, new SettingsFragment());
                        break;
                }
                ft.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN);
                ft.addToBackStack(null);
                ft.commitAllowingStateLoss();
                mFragmentManager.executePendingTransactions();
            }
            mDrawerLayout.closeDrawer(mDrawerList);
        }
    }
    class MyListAdapter extends ArrayAdapter<Tile>{
        MyListAdapter(){
            super(MainActivity.this, R.layout.listitem);
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent){
            // get a view to work with
            View itemview = convertView;
            if(itemview==null){
                itemview = getLayoutInflater().inflate(R.layout.listitem, parent, false);
            }

            // find the item to work with
            Tile current = Tile.tiles.get(position);

            TextView upperLeft = (TextView) itemview.findViewById(R.id.upperLeft);
            upperLeft.setText(current.device.upperLeft);
            upperLeft.setTextColor(ContextCompat.getColor(getContext(), current.device.isMarked ? R.color.colorAccent : android.R.color.white));

            TextView lowerLeft = (TextView) itemview.findViewById(R.id.lowerLeft);
            lowerLeft.setText(current.device.lowerLeft);

            TextView lowerRight = (TextView) itemview.findViewById(R.id.lowerRight);
            lowerRight.setText(current.device.lowerRight);

            TextView upperRight = (TextView) itemview.findViewById(R.id.upperRight);
            upperRight.setText(current.device.upperRight);

            //Image
            ImageView iv = (ImageView) itemview.findViewById(R.id.iv);
            if(current.device instanceof AP){
                if(((AP)current.device).isHidden) iv.setImageResource(R.drawable.ap_hidden);
                else iv.setImageResource(R.drawable.ap2);
            }else{
                iv.setImageResource(R.drawable.st2);
            }

            return itemview;
        }

        @Override
        public int getCount(){
            return Tile.tiles.size();
        }
    }
    class CustomActionAdapter extends ArrayAdapter<CustomAction>{
        CustomActionAdapter(){
            super(MainActivity.this, R.layout.listitem);
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent){
            // get a view to work with
            View itemview = convertView;
            if(itemview==null){
                itemview = getLayoutInflater().inflate(R.layout.listitem, parent, false);
            }

            // find the item to work with
            CustomAction currentItem = CustomAction.cmds.get(position);

            TextView upperLeft = (TextView) itemview.findViewById(R.id.upperLeft);
            upperLeft.setText(currentItem.getTitle());

            TextView lowerLeft = (TextView) itemview.findViewById(R.id.lowerLeft);
            lowerLeft.setText(currentItem.getStartCmd());

            TextView lowerRight = (TextView) itemview.findViewById(R.id.lowerRight);
            lowerRight.setText("");

            TextView upperRight = (TextView) itemview.findViewById(R.id.upperRight);
            upperRight.setText("");

            //Image
            ImageView iv = (ImageView) itemview.findViewById(R.id.iv);
            if(currentItem.getType()==TYPE_ST){
                iv.setImageResource(R.drawable.st2);
            }else{
                iv.setImageResource(R.drawable.ap2);
            }

            return itemview;
        }

        @Override
        public int getCount(){
            return CustomAction.cmds.size();
        }
    }
    class FileExplorerAdapter extends ArrayAdapter<RootFile>{
        FileExplorerAdapter(){
            super(MainActivity.this, R.layout.explorer_item);
        }

        @NonNull
        @Override
        public View getView(int position, View convertView, @NonNull ViewGroup parent){
            // get a view to work with
            View itemview = convertView;
            if(itemview==null){
                itemview = getLayoutInflater().inflate(R.layout.explorer_item, parent, false);
            }

            // find the item to work with
            RootFile currentItem = FileExplorerDialog.list.get(position);

            TextView firstText = (TextView) itemview.findViewById(R.id.explorer_item_tv);
            firstText.setText(currentItem.getName());

            //Image
            ImageView iv = (ImageView) itemview.findViewById(R.id.explorer_iv);
            if(currentItem.isFile()){
                iv.setImageResource(R.drawable.file);
            }else{
                iv.setImageResource(R.drawable.folder);
            }

            return itemview;
        }

        @Override
        public int getCount(){
            return FileExplorerDialog.list.size();
        }
    }
    public void onAPStats(View v){ new StatsDialog().show(mFragmentManager, "StatsDialog"); }
    public void onCrack(View v){
        //Clicked crack with isolated ap
        if(wpa_thread != null && wpa_thread.isAlive()){
            //Clicked stop
            stopWPA();
            Airodump.startClean(is_ap);
        }else{
            //Clicked crack
            is_ap.crack();
            ((TextView)v).setText(R.string.stop);
        }
    }
    public void onDisconnect(View v){
        //Clicked disconnect all with isolated ap
        stop(PROCESS_AIREPLAY);
        startAireplay(is_ap.mac);
        Toast.makeText(this, R.string.disconnect_started, Toast.LENGTH_SHORT).show();
    }
    public void onDos(View v){
        //Clicked dos with isolated ap
        if(ados){
            ((TextView)v).setText(R.string.dos);
            stop(PROCESS_MDK_DOS);
            ados = false;
        }else{
            ((TextView)v).setText(R.string.stop);
            startAdos(is_ap.mac);
        }
    }
    public void onCopy(View v){
        copy(((TextView)v).getText().toString(), v);
    }
    static void copy(String str, View view){
        clipboard.setPrimaryClip(ClipData.newPlainText("label", str));
        if(view!=null) Snackbar.make(view, "\"" + str + "\" copied to clipboard", Snackbar.LENGTH_SHORT).show();
    }
    static void notification(){
        if(notif_on && show_notif){
            if(show_details){
                String str;
                if(is_ap==null) str = "APs: " + Tile.i + " | STs: " + (Tile.tiles.size() - Tile.i);
                else str = is_ap.essid + " | STs: " + (Tile.tiles.size() - Tile.i);

                if(aireplay_running==AIREPLAY_DEAUTH) str += " | Aireplay deauthenticating...";
                else if(aireplay_running==AIREPLAY_WEP) str += " | Aireplay replaying for wep...";
                if(wpa_thread!=null){
                    if(wpa_thread.isAlive()) str += " | WPA cracking...";
                }
                if(bf) str += " | MDK3 Beacon Flooding...";
                if(ados) str += " | MDK3 Authentication DoS...";
                if(ReaverFragment.isRunning()) str += " | Reaver running...";
                if(CrackFragment.isRunning()) str += " | Cracking .cap file...";
                if(CustomActionFragment.isRunning()) str += " | Running action " + CustomActionFragment.selectedAction.getTitle() + "...";

                notif.setContentText(str);
            }else notif.setContentText(null);
            mNotificationManager.notify(0, notif.build());
        }else{
            mNotificationManager.cancel(0);
        }
    }
    static void isolate(String mac){
        is_ap = getAPByMac(mac);
        if(is_ap!=null){
            IsolatedFragment.exit_on = mFragmentManager.getBackStackEntryCount();
            FragmentTransaction ft = mFragmentManager.beginTransaction();
            ft.replace(R.id.fragment1, new IsolatedFragment());
            ft.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN);
            ft.addToBackStack(null);
            ft.commitAllowingStateLoss();
        }
        Tile.filter();
        if(debug){
            if(debug){
                if(is_ap==null) Log.d("HIJACKER/Main", "No AP isolated");
                else Log.d("HIJACKER/Main", "AP with MAC " + mac + " isolated");
            }
        }
    }
    static void refreshState(){
        if(toolbar == null || progress == null) return;
        //refresh overflow icon to show what is running
        int state = Airodump.isRunning() ? 1 : 0;
        if(aireplay_running!=0) state += 2;
        if(bf || ados) state += 4;
        toolbar.setOverflowIcon(overflow[state]);

        boolean wpaBusy = wpa_thread != null && wpa_thread.isAlive();
        if(!(ReaverFragment.isRunning() || CrackFragment.isRunning() || wpaBusy)){
            progress.setIndeterminate(false);
            progress.setProgress(deauthWait);
        }
    }
    static void refreshDrawer(){
        if(mDrawerList.getChildAt(0)!=null){        //Ensure that the Drawer is initialized
            for(int i = 0; i<6; i++){
                mDrawerList.getChildAt(i).setBackgroundResource(R.color.colorPrimary);
            }
            mDrawerList.getChildAt(currentFragment).setBackgroundResource(R.color.colorAccent);
        }
        actionBar.setTitle(mPlanetTitles[currentFragment]);
    }
    static String getManuf(String macWithColons){
        String oui = trimMac(macWithColons).toUpperCase(Locale.US);
        if(manufHashMap==null) return "Unknown Manufacturer";
        String manuf = manufHashMap.get(oui);
        if(manuf==null){
            MacVendorFallback.recordUnknownOui(oui, macWithColons);
            return "Unknown Manufacturer";
        }
        return manuf;
    }

    /** Append-only cache under app files dir (not the asset); merged at startup. */
    static void mergeUserOuiCaptureFile(){
        if(path == null || manufHashMap == null) return;
        File ext = new File(path, "oui.txt");
        if(!ext.isFile()) return;
        try(BufferedReader br = new BufferedReader(new FileReader(ext))){
            String line;
            while((line = br.readLine()) != null){
                int sc = line.indexOf(';');
                if(sc < 6) continue;
                String mac = line.substring(0, sc).trim().toUpperCase(Locale.US);
                if(mac.length() != 6 || !mac.matches("[0-9A-Fa-f]+")) continue;
                String name = line.substring(sc + 1).trim();
                if(!name.isEmpty()){
                    manufHashMap.put(mac, name);
                }
            }
        }catch(IOException e){
            Log.e("HIJACKER/manuf", "mergeUserOuiCaptureFile: " + e);
        }
    }

    static void applyMacVendorLookupResult(String ouiUpper, String vendor){
        if(manufHashMap == null || path == null) return;
        synchronized(manufHashMap){
            manufHashMap.put(ouiUpper, vendor);
        }
        try(FileWriter fw = new FileWriter(new File(path, "oui.txt"), true)){
            fw.write(ouiUpper + ";" + vendor + '\n');
        }catch(IOException e){
            Log.e("HIJACKER/manuf", "append oui.txt: " + e);
        }
        for(AP ap : AP.APs){
            if(ouiUpper.equals(Device.trimMac(ap.mac).toUpperCase(Locale.US))){
                ap.manuf = vendor;
                ap.upperRight = vendor;
            }
        }
        for(ST st : ST.STs){
            if(ouiUpper.equals(Device.trimMac(st.mac).toUpperCase(Locale.US))){
                st.manuf = vendor;
                st.upperRight = vendor;
            }
        }
        runInHandler(new Runnable(){
            @Override
            public void run(){
                if(adapter != null) adapter.notifyDataSetChanged();
                Tile.onCountsChanged();
            }
        });
    }
    static String getLastLine(BufferedReader out, String end){
        //Returns the last line printed in out BEFORE end. If no other line is present, end is returned.
        String lastline = null, buffer = null;
        try{
            while(buffer == null){
                buffer = out.readLine();
                if(buffer == null){
                    return lastline;
                }
            }
            lastline = buffer;
            while(!end.equals(buffer) && buffer != null){
                lastline = buffer;
                buffer = out.readLine();
            }
        }catch(IOException e){ Log.e("HIJACKER/Exception", "Exception in getLastLine: " + e); }

        return lastline;
    }

    /**
     * Whether root sees {@code absPath} with {@code [ -e ]} on a short-lived pooled shell.
     * Interactive {@code su} is started with {@code -mm} (mount-master) in {@link Shell} so the view of
     * {@code /data/data/…} matches {@code adb shell su} (see {@code README.md} in this repo).
     */
    static boolean rootShellPathExists(String absPath){
        if(absPath == null || absPath.isEmpty() || absPath.charAt(0) != '/'){
            return false;
        }
        String q = absPath.replace("'", "'\"'\"'");
        String end = "ENDOFEXISTS" + System.nanoTime();
        Shell sh = getFreeShell();
        try{
            sh.run("if [ -e '" + q + "' ]; then echo Y; else echo N; fi; echo " + end);
            BufferedReader r = sh.getShell_out();
            String line;
            while((line = r.readLine()) != null){
                if(end.equals(line)){
                    break;
                }
                if("Y".equals(line.trim())){
                    return true;
                }
            }
        }catch(IOException e){
            Log.e("HIJACKER/chroot", "rootShellPathExists: " + absPath, e);
        }finally{
            sh.done();
        }
        return false;
    }

    /** Bootkali / PATH probe: {@code [ -e ]} first, then {@link RootFile} (busybox {@code ls}) if parsing works. */
    static boolean chrootBootkaliPathExists(String path){
        if(rootShellPathExists(path)){
            return true;
        }
        try{
            return new RootFile(path).exists();
        }catch(RuntimeException e){
            if(debug) Log.w("HIJACKER/chroot", path + ": " + e.getMessage());
            return false;
        }
    }
    static String getLastSeen(long lastseen){
        String str = "";
        long diff = System.currentTimeMillis() - lastseen;
        if(diff < 1000) return "Just now";
        diff = diff/1000; //diff is now seconds
        if(diff/60>0){
            //minutes = diff/60
            str += diff/60 + " minute" + (diff/60 > 1 ? "s " : " ");
            diff = diff%60;
        }
        if(diff > 0){
            str += diff + " second" + (diff > 1 ? "s " : " ");
        }
        str += "ago";
        return str;
    }
    static String getDirectory(String str){
        //Returns a directory that ends with /
        if(str==null) return null;
        if(str.length()==0) return str;

        if(str.charAt(str.length()-1)=='/'){
            return str;
        }else return str + '/';
    }
    static String getFixed(String text, int size){
        /*Returns a string of fixed length (size) that contains spaces followed by a text
           <--  size  -->
          |     ...  text|
        */
        if(text==null) return null;
        if(text.length() > size){
            text = text.substring(0, size);
        }
        String str = "";
        for(int i=0;i < size-text.length();i++){
            str += " ";
        }
        return str + text;
    }
    /** NetHunter install root from the system (e.g. {@code /data/user/0/com.offsec.nethunter}); no root required. */
    private static String nethunterAppDataDir(){
        if(appContext == null) return null;
        try{
            ApplicationInfo ai = appContext.getPackageManager().getApplicationInfo("com.offsec.nethunter", 0);
            return ai.dataDir;
        }catch(PackageManager.NameNotFoundException e){
            return null;
        }
    }

    static int checkChroot(){
        bootkali_init_bin = "bootkali_init";
        boolean bin = false, dir;
        final String nhPmDir = nethunterAppDataDir();

        // Prefer PM-reported data dir (correct user profile) before fixed paths.
        if(nhPmDir != null){
            outerPm:
            for(String sub : new String[]{ "/scripts/", "/files/scripts/" }){
                for(String script : NETHUNTER_BOOTKALI_NAMES){
                    String candidate = nhPmDir + sub + script;
                    if(chrootBootkaliPathExists(candidate)){
                        bin = true;
                        bootkali_init_bin = candidate;
                        break outerPm;
                    }
                }
            }
        }

        // NetHunter bootkali_* — probe all known script root dirs before PATH.
        if(!bin){
            outer:
            for(String nhDir : NETHUNTER_SCRIPTS_DIRS){
                for(String script : NETHUNTER_BOOTKALI_NAMES){
                    String candidate = nhDir + script;
                    if(chrootBootkaliPathExists(candidate)){
                        bin = true;
                        bootkali_init_bin = candidate;
                        break outer;
                    }
                }
            }
        }

        if(!bin){
            Shell shell = getFreeShell();
            shell.run("echo $PATH; echo ENDOFPATH");
            String path = getLastLine(shell.getShell_out(), "ENDOFPATH");
            shell.done();
            String paths[] = path.split(":");
            for(String temp : paths){
                if(temp==null || temp.isEmpty()) continue;
                String base = temp.endsWith("/") ? temp.substring(0, temp.length() - 1) : temp;
                String initPath = base + "/bootkali_init";
                if(chrootBootkaliPathExists(initPath)){
                    bin = true;
                    bootkali_init_bin = initPath;
                    break;
                }
            }
        }

        dir = new RootFile(chroot_dir).exists() && new RootFile(chroot_dir + "/bin/bash").exists();

        int ret;
        if(bin && dir) ret = CHROOT_FOUND;
        else if(!bin && !dir) ret = CHROOT_BOTH_MISSING;
        else if(dir) ret = CHROOT_BIN_MISSING;
        else ret = CHROOT_DIR_MISSING;

        if(debug){
            Log.d("HIJACKER/chroot", "checkChroot ret=" + ret + " dir=" + dir + " bin=" + bin
                    + " chroot_dir=" + chroot_dir + " bootkali_init_bin=" + bootkali_init_bin);
        }

        return ret;
    }
    static void checkForUpdate(final Activity activity, final boolean showMessages){
        //Can be called from any thread, blocks until the job is finished
        if(showMessages){
            runInHandler(new Runnable(){
                @Override
                public void run(){
                    progress.setIndeterminate(true);
                }
            });
        }

        try{
            String url = "https://raw.githubusercontent.com/chrisk44/HijackerVersionCheck/master/version.txt";
            HttpURLConnection connection = (HttpURLConnection) (new URL(url).openConnection());
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);

            BufferedReader out = new BufferedReader(new InputStreamReader(connection.getInputStream(), "iso-8859-1"), 8);

            int latestCode = Integer.parseInt(out.readLine());
            String latestName = out.readLine();
            String latestLink = out.readLine();

            out.close();

            if(latestCode > versionCode){
                final UpdateConfirmDialog dialog = new UpdateConfirmDialog();
                dialog.newVersionCode = latestCode;
                dialog.newVersionName = latestName;
                dialog.link = latestLink;
                runInHandler(new Runnable(){
                    @Override
                    public void run(){
                        dialog.show(activity.getFragmentManager(), "UpdateConfirmDialog");
                    }
                });
            }else{
                if(showMessages) Snackbar.make(rootView, activity.getString(R.string.already_on_latest), Snackbar.LENGTH_SHORT).show();
            }
        }catch(IOException | NumberFormatException e){
            Log.e("HIJACKER/update", e.toString());
            if(showMessages) Snackbar.make(rootView, activity.getString(R.string.unknown_error), Snackbar.LENGTH_SHORT).show();
        }finally{
            if(showMessages) runInHandler(new Runnable(){
                @Override
                public void run(){
                    progress.setIndeterminate(false);
                }
            });
        }
    }
    static boolean internetAvailable(Context context){
        ConnectivityManager connectivityManager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        return connectivityManager.getNetworkInfo(1).getState()==NetworkInfo.State.CONNECTED || connectivityManager.getNetworkInfo(0).getState()==NetworkInfo.State.CONNECTED;
    }
    static boolean createReport(File out, String filesDir, String stackTrace, Process shell){
        if(!out.exists()){
            try{
                if(!out.createNewFile()) return false;
            }catch(IOException e){
                Log.e("HIJACKER/createReport", e.toString());
                return false;
            }
        }
        String busybox_tmp = filesDir + "/bin/busybox";
        PrintWriter shell_in = new PrintWriter(shell.getOutputStream());
        BufferedReader shell_out = new BufferedReader(new InputStreamReader(shell.getInputStream()));

        FileWriter writer = null;
        try{
            writer = new FileWriter(out, true);
            writer.write("\n--------------------------------------------------------------------------------\n");
            writer.write("Hijacker report - " + new Date().toString() + "\n\n");
            writer.write("Android version: " +  Build.VERSION.SDK_INT + '\n');
            writer.write("Device: " + deviceModel + '\n');
            writer.write("App version: " + versionName + " (" + versionCode + ")\n");
            writer.write("App data path: " + filesDir + '\n');
            if(stackTrace!=null) writer.write("\nStack trace:\n" + stackTrace + '\n');

            String cmd = "echo pref_file--------------------------------------; cat /data/data/com.hijacker/shared_prefs/com.hijacker_preferences.xml;";
            cmd += " echo aliases file-----------------------------------; " + busybox_tmp + " cat " + Environment.getExternalStorageDirectory() + "/Hijacker/aliases.txt;";
            cmd += " echo app directory----------------------------------; " + busybox_tmp + " ls -lR " + filesDir + ';';
            cmd += " echo fw_bcmdhd--------------------------------------; strings /vendor/firmware/fw_bcmdhd.bin | grep \"FWID:\";";
            cmd += " echo ps---------------------------------------------; ps | " + busybox_tmp + " grep -e air -e mdk -e reaver;";
            cmd += " echo busybox----------------------------------------; " + busybox_tmp + ";";
            cmd += " echo logcat-----------------------------------------; logcat -d -v time | " + busybox_tmp + " grep HIJACKER;";
            cmd += " exit\n";
            Log.d("HIJACKER/createReport", cmd);
            shell_in.print(cmd);
            shell_in.flush();

            String buffer = shell_out.readLine();
            while(buffer!=null){
                writer.write(buffer + '\n');
                buffer = shell_out.readLine();
            }

            writer.close();
        }catch(IOException e){
            if(writer != null){
                try{
                    writer.close();
                }catch(IOException ignored){}
            }
            return false;
        }
        return true;
    }

    static{
        System.loadLibrary("native-lib");
    }
}
