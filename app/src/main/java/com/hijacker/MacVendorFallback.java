package com.hijacker;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.preference.PreferenceManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * When the local OUI database has no entry, optionally resolves the vendor via
 * <a href="https://macvendors.com/api">api.macvendors.com</a> (1 request/s, 1000/day).
 * Results are appended to {@code files/oui.txt} for reuse across sessions.
 */
final class MacVendorFallback{
    private MacVendorFallback(){}

    private static final String TAG = "HIJACKER/macvendor";
    private static final String API = "https://api.macvendors.com/";
    private static final long MIN_INTERVAL_MS = 1000L;
    private static final int DAILY_CAP = 1000;
    private static final String PREF_DAY = "macvendor_day_utc";
    private static final String PREF_COUNT = "macvendor_count";

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HIJACKER/macvendor");
        t.setDaemon(true);
        return t;
    });

    private static final Object intervalLock = new Object();
    private static volatile long lastRequestEndMs = 0L;

    private static final Set<String> inFlightOuiss =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Set<String> sessionApiMiss =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    static void scheduleLookup(String oui6Upper, String macWithColons){
        if(MainActivity.manufHashMap == null || MainActivity.path == null) return;
        if(MainActivity.appContext == null) return;
        if(oui6Upper == null || oui6Upper.length() != 6) return;
        if(sessionApiMiss.contains(oui6Upper)) return;
        if(MainActivity.manufHashMap.containsKey(oui6Upper)) return;
        if(!inFlightOuiss.add(oui6Upper)) return;
        EXEC.execute(() -> runLookup(oui6Upper, macWithColons));
    }

    private static String utcDayKey(){
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static boolean isOnline(){
        Context c = MainActivity.appContext;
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

    private static void runLookup(String oui, String macColon){
        try{
            if(MainActivity.manufHashMap != null && MainActivity.manufHashMap.containsKey(oui)){
                return;
            }
            if(!isOnline()){
                return;
            }

            SharedPreferences pref = PreferenceManager.getDefaultSharedPreferences(MainActivity.appContext);
            String day = utcDayKey();
            String storedDay = pref.getString(PREF_DAY, "");
            int count = pref.getInt(PREF_COUNT, 0);
            if(!day.equals(storedDay)){
                storedDay = day;
                count = 0;
            }
            if(count >= DAILY_CAP){
                if(MainActivity.debug) Log.d(TAG, "daily API cap reached");
                return;
            }

            sleepInterval();

            String macParam = macColon;
            if(macParam == null || macParam.length() < 17){
                macParam = oui.substring(0, 2) + ':' + oui.substring(2, 4) + ':' + oui.substring(4, 6) + ":00:00:01";
            }

            String urlStr = API + URLEncoder.encode(macParam, StandardCharsets.UTF_8.name());
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Hijacker-Linkle (Android)");

            int code = -1;
            String body = "";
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
                return;
            }

            pref.edit().putString(PREF_DAY, storedDay).putInt(PREF_COUNT, count + 1).apply();

            if(code == HttpURLConnection.HTTP_OK && body != null && !body.isEmpty()){
                String vendor = body.trim().replace('\r', ' ').replace('\n', ' ').trim();
                if(vendor.isEmpty()){
                    return;
                }
                if(isNegativeVendorResponse(vendor)){
                    sessionApiMiss.add(oui);
                    return;
                }
                MainActivity.applyMacVendorLookupResult(oui, vendor);
            }else if(code == HttpURLConnection.HTTP_NOT_FOUND){
                sessionApiMiss.add(oui);
            }else if(code == 429){
                if(MainActivity.debug) Log.d(TAG, "HTTP 429 from macvendors");
            }
        }catch(Exception e){
            if(MainActivity.debug) Log.w(TAG, e.toString());
        }finally{
            inFlightOuiss.remove(oui);
        }
    }

    private static boolean isNegativeVendorResponse(String vendor){
        String v = vendor.toLowerCase(Locale.US);
        return v.equals("not found")
                || v.equals("unknown")
                || v.contains("no vendor")
                || v.contains("invalid");
    }

    private static String readStream(InputStream in) throws java.io.IOException{
        if(in == null) return "";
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
