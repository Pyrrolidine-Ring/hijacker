package com.hijacker;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.preference.PreferenceManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unknown OUIs are stored in {@code files/oui_pending.txt} (deduplicated) for later lookup when
 * the device has connectivity (e.g. not in monitor mode). Resolution uses
 * <a href="https://macvendors.com/api">api.macvendors.com</a> (1/s, 1000/day UTC).
 * Successful hits are appended to {@code files/oui.txt} as with the legacy flow.
 */
final class MacVendorFallback{
    private MacVendorFallback(){}

    private static final String TAG = "HIJACKER/macvendor";
    private static final String PENDING_FILENAME = "oui_pending.txt";
    private static final String API = "https://api.macvendors.com/";
    private static final long MIN_INTERVAL_MS = 1000L;
    private static final int DAILY_CAP = 1000;
    private static final String PREF_DAY = "macvendor_day_utc";
    private static final String PREF_COUNT = "macvendor_count";

    private static final Object pendingLock = new Object();
    /** Insertion order matches file order for stable batch processing. */
    private static final LinkedHashSet<String> pendingOuis = new LinkedHashSet<>();
    private static final Map<String, String> ouiToMac = new HashMap<>();

    private static final Set<String> sessionApiMiss =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private static final Object intervalLock = new Object();
    private static volatile long lastRequestEndMs = 0L;

    private static volatile boolean batchCancelRequested = false;
    private static final AtomicBoolean batchRunning = new AtomicBoolean(false);

    interface BatchListener{
        void onProgress(int index1Based, int total, String oui, String detail);
        /** @param offlineNoNet true if work was queued but there was no connectivity */
        void onComplete(int resolved, int notFound, int skippedHadVendor, int stoppedDailyCap, boolean cancelled, boolean offlineNoNet);
    }

    static void loadPendingFromDisk(){
        if(MainActivity.path == null) return;
        File f = new File(MainActivity.path, PENDING_FILENAME);
        if(!f.isFile()) return;
        synchronized(pendingLock){
            pendingOuis.clear();
            ouiToMac.clear();
            try(BufferedReader br = new BufferedReader(new FileReader(f))){
                String line;
                while((line = br.readLine()) != null){
                    int sc = line.indexOf(';');
                    if(sc < 6) continue;
                    String oui = line.substring(0, sc).trim().toUpperCase(Locale.US);
                    if(oui.length() != 6 || !oui.matches("[0-9A-Fa-f]+")) continue;
                    String mac = sc + 1 < line.length() ? line.substring(sc + 1).trim() : "";
                    if(!pendingOuis.contains(oui)){
                        pendingOuis.add(oui);
                        ouiToMac.put(oui, mac);
                    }
                }
            }catch(IOException e){
                Log.e(TAG, "loadPendingFromDisk: " + e);
            }
        }
    }

    static int getPendingCount(){
        synchronized(pendingLock){
            return pendingOuis.size();
        }
    }

    /** Queue unknown OUI while scanning (no network I/O). */
    static void recordUnknownOui(String ouiUpper, String macWithColons){
        if(MainActivity.path == null || MainActivity.manufHashMap == null) return;
        if(ouiUpper == null || ouiUpper.length() != 6) return;
        if(sessionApiMiss.contains(ouiUpper)) return;
        if(MainActivity.manufHashMap.containsKey(ouiUpper)) return;
        synchronized(pendingLock){
            if(pendingOuis.contains(ouiUpper)) return;
            pendingOuis.add(ouiUpper);
            String mac = macWithColons == null ? "" : macWithColons;
            ouiToMac.put(ouiUpper, mac);
            try(FileWriter fw = new FileWriter(new File(MainActivity.path, PENDING_FILENAME), true)){
                fw.write(ouiUpper + ";" + mac + '\n');
            }catch(IOException e){
                Log.e(TAG, "recordUnknownOui: " + e);
                pendingOuis.remove(ouiUpper);
                ouiToMac.remove(ouiUpper);
            }
        }
        if(MainActivity.debug) Log.d(TAG, "cached unknown OUI=" + ouiUpper + " for later resolve");
    }

    static void cancelResolveBatch(){
        batchCancelRequested = true;
    }

    static boolean isResolveBatchRunning(){
        return batchRunning.get();
    }

    /** @return false if a batch is already running */
    static boolean resolvePendingBatch(BatchListener listener){
        if(!batchRunning.compareAndSet(false, true)){
            return false;
        }
        batchCancelRequested = false;
        new Thread(() -> runBatch(listener), "HIJACKER/macvendor-batch").start();
        return true;
    }

    private static void runBatch(BatchListener listener){
        int resolved = 0, notFound = 0, skipped = 0, dailyStopped = 0;
        boolean cancelled = false;
        boolean offlineNoNet = false;
        try{
            if(MainActivity.path == null || MainActivity.appContext == null || MainActivity.manufHashMap == null){
                return;
            }
            List<String> work;
            synchronized(pendingLock){
                work = new ArrayList<>(pendingOuis);
            }
            int total = work.size();
            if(total == 0){
                return;
            }
            if(!isOnline()){
                offlineNoNet = true;
                if(listener != null) listener.onProgress(1, total, "", "offline");
                return;
            }

            SharedPreferences pref = PreferenceManager.getDefaultSharedPreferences(MainActivity.appContext);
            String[] vendorHolder = new String[1];

            for(int i = 0; i < work.size(); i++){
                if(batchCancelRequested){
                    cancelled = true;
                    break;
                }
                String oui = work.get(i);
                int idx1 = i + 1;
                if(listener != null) listener.onProgress(idx1, total, oui, "…");

                if(MainActivity.manufHashMap.containsKey(oui)){
                    removePendingEntry(oui);
                    skipped++;
                    continue;
                }

                int capBefore = getDailyCount(pref);
                if(capBefore >= DAILY_CAP){
                    dailyStopped = work.size() - i;
                    if(MainActivity.debug) Log.d(TAG, "batch stopped: daily cap");
                    break;
                }

                try{
                    sleepInterval();
                }catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                    cancelled = true;
                    break;
                }

                String mac = ouiToMac.get(oui);
                int outcome = executeHttpLookup(oui, mac, vendorHolder, pref);
                if(outcome == LookupResult.SUCCESS){
                    if(MainActivity.debug) Log.d(TAG, "batch resolved OUI=" + oui + " vendor=\"" + vendorHolder[0] + '"');
                    MainActivity.applyMacVendorLookupResult(oui, vendorHolder[0]);
                    removePendingEntry(oui);
                    resolved++;
                }else if(outcome == LookupResult.NOT_FOUND){
                    sessionApiMiss.add(oui);
                    removePendingEntry(oui);
                    notFound++;
                }else if(outcome == LookupResult.DAILY_CAP){
                    dailyStopped = work.size() - i;
                    break;
                }else if(outcome == LookupResult.RATE_LIMITED){
                    if(listener != null) listener.onProgress(idx1, total, oui, "429");
                    cancelled = true;
                    break;
                }
                // ERROR: leave in pending for a later retry
            }
        }finally{
            batchRunning.set(false);
            if(listener != null) listener.onComplete(resolved, notFound, skipped, dailyStopped, cancelled, offlineNoNet);
        }
    }

    private static int getDailyCount(SharedPreferences pref){
        String day = utcDayKey();
        String storedDay = pref.getString(PREF_DAY, "");
        int count = pref.getInt(PREF_COUNT, 0);
        if(!day.equals(storedDay)){
            return 0;
        }
        return count;
    }

    private static void removePendingEntry(String oui){
        synchronized(pendingLock){
            pendingOuis.remove(oui);
            ouiToMac.remove(oui);
            persistPendingFileUnlocked();
        }
    }

    private static void persistPendingFileUnlocked(){
        if(MainActivity.path == null) return;
        File f = new File(MainActivity.path, PENDING_FILENAME);
        try(FileWriter fw = new FileWriter(f, false)){
            for(String o : pendingOuis){
                String mac = ouiToMac.get(o);
                fw.write(o + ";" + (mac == null ? "" : mac) + '\n');
            }
        }catch(IOException e){
            Log.e(TAG, "persistPendingFile: " + e);
        }
    }

    private static boolean isOnline(){
        Context c = MainActivity.appContext;
        if(c == null) return false;
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if(cm == null) return false;
        NetworkInfo n = cm.getActiveNetworkInfo();
        return n != null && n.isConnected();
    }

    private static void sleepInterval() throws InterruptedException{
        synchronized(intervalLock){
            long wait = MIN_INTERVAL_MS - (System.currentTimeMillis() - lastRequestEndMs);
            if(wait > 0){
                Thread.sleep(wait);
            }
        }
    }

    private static void markRequestDone(){
        synchronized(intervalLock){
            lastRequestEndMs = System.currentTimeMillis();
        }
    }

    private static String utcDayKey(){
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static final class LookupResult{
        static final int SUCCESS = 0;
        static final int NOT_FOUND = 1;
        static final int ERROR = 2;
        static final int DAILY_CAP = 3;
        static final int RATE_LIMITED = 4;
    }

    /**
     * One HTTP lookup; respects {@link #sleepInterval()} caller-side and daily cap inside.
     * @return {@link LookupResult} code; on SUCCESS {@code vendorOut[0]} is set.
     */
    private static int executeHttpLookup(String oui, String macColon, String[] vendorOut, SharedPreferences pref){
        String day = utcDayKey();
        String storedDay = pref.getString(PREF_DAY, "");
        int count = pref.getInt(PREF_COUNT, 0);
        if(!day.equals(storedDay)){
            storedDay = day;
            count = 0;
        }
        if(count >= DAILY_CAP){
            return LookupResult.DAILY_CAP;
        }

        String macParam = macColon;
        if(macParam == null || macParam.length() < 17){
            macParam = oui.substring(0, 2) + ':' + oui.substring(2, 4) + ':' + oui.substring(4, 6) + ":00:00:01";
        }

        int code = -1;
        String body = "";
        try{
            String urlStr = API + URLEncoder.encode(macParam, StandardCharsets.UTF_8.name());
            if(MainActivity.debug){
                Log.d(TAG, "GET OUI=" + oui + " macParam=" + macParam + " dayUse=" + (count + 1) + "/" + DAILY_CAP);
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Hijacker-Linkle (Android)");
            try{
                code = conn.getResponseCode();
                try(InputStream in = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream()){
                    if(in != null){
                        try{
                            body = readStream(in);
                        }catch(IOException ignored){
                            body = "";
                        }
                    }
                }
            }finally{
                markRequestDone();
            }

            if(code < 0){
                return LookupResult.ERROR;
            }

            pref.edit().putString(PREF_DAY, storedDay).putInt(PREF_COUNT, count + 1).apply();

            if(code == HttpURLConnection.HTTP_OK && body != null && !body.isEmpty()){
                String vendor = body.trim().replace('\r', ' ').replace('\n', ' ').trim();
                if(vendor.isEmpty()){
                    return LookupResult.ERROR;
                }
                if(isNegativeVendorResponse(vendor)){
                    return LookupResult.NOT_FOUND;
                }
                vendorOut[0] = vendor;
                return LookupResult.SUCCESS;
            }
            if(code == HttpURLConnection.HTTP_NOT_FOUND){
                return LookupResult.NOT_FOUND;
            }
            if(code == 429){
                return LookupResult.RATE_LIMITED;
            }
            return LookupResult.ERROR;
        }catch(Exception e){
            markRequestDone();
            if(MainActivity.debug) Log.w(TAG, e.toString());
            return LookupResult.ERROR;
        }
    }

    private static boolean isNegativeVendorResponse(String vendor){
        String v = vendor.toLowerCase(Locale.US);
        return v.equals("not found")
                || v.equals("unknown")
                || v.contains("no vendor")
                || v.contains("invalid");
    }

    private static String readStream(InputStream in) throws IOException{
        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while((line = br.readLine()) != null){
            if(sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }
}
