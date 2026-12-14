package dev.nxnative.android;

import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Environment;
import android.util.Log;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class RetroNetwork {
    private static final String TAG = "RetroSDK";
    private static final String COMPLETE = "retro_gpu_configured";
    private static final ExecutorService LOGS = Executors.newSingleThreadExecutor();

    private RetroNetwork() {}

    static Locale locale() { return Resources.getSystem().getConfiguration().getLocales().get(0); }

    private static boolean simplified() { return "zh-Hans".equals(GameLanguage.code(locale().toLanguageTag())); }

    private static String cdn() { return simplified() ? "cdn.lxyong.com" : "cdn.rwemulator.com"; }

    static HttpURLConnection firmwareConnection() throws IOException {
        HttpURLConnection c = connection("https://" + cdn() + "/static/switch/switch-firmware.zip");
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        return c;
    }

    private static String api() {
        return simplified() ? "https://mpgame.lxyong.com/api" : "https://retroapp.rwemulator.com/retroapp";
    }

    private static HttpURLConnection connection(String url) throws IOException {
        URL target = new URL(url);
        if (!"https".equals(target.getProtocol())) throw new IOException("HTTPS required");
        HttpURLConnection c = (HttpURLConnection) target.openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }

    private static InputStream response(HttpURLConnection c) throws IOException {
        if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
        return c.getInputStream();
    }

    private static Uri config(String key) throws Exception {
        HttpURLConnection c = connection(api() + "/app/config?key=gpus_default");
        try (InputStream in = response(c)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1; ) {
                if (bytes.size() + n > 65536) throw new IOException("Driver configuration too large");
                bytes.write(buffer, 0, n);
            }
            JSONObject json = new JSONObject(bytes.toString("UTF-8"));
            if (!json.optBoolean("success")) throw new IOException("gpus_default");
            String url = json.getJSONObject("data").getString(key).trim();
            Uri u = Uri.parse(url);
            if (!"https".equals(u.getScheme()) || u.getHost() == null || u.getUserInfo() != null)
                throw new IOException("Invalid driver URL");
            if ("cdn.lxyong.com".equals(u.getHost()) || "cdn.rwemulator.com".equals(u.getHost()))
                u = u.buildUpon().authority(cdn()).build();
            return u;
        } finally { c.disconnect(); }
    }

    static void install(Context c, File zip) throws IOException {
        if (!Environment.isExternalStorageManager() || !zip.isFile()) throw new IOException(zip.getName());
        GpuDriver.Info installed = GpuDriver.install(c, zip);
        if (!GpuDriver.select(c, installed)) throw new IOException("Cannot save GPU selection");
        GpuDriver.Info chosen = GpuDriver.selected(c);
        if (chosen == null || !installed.dir.equals(chosen.dir)) throw new IOException("GPU selection failed");
        Prefs.of(c).edit().putBoolean(COMPLETE, true).commit();
    }

    private static boolean manual(Context c, String id) {
        return Prefs.of(c).getBoolean(COMPLETE, false) || Prefs.of(c).contains("gpu_driver") || GpuDriver.choice(c, id) != null;
    }

    static void automatic(Context c, File root, String id, IntConsumer progress, BooleanSupplier cancelled) throws Exception {
        if (manual(c, id) || !Readiness.customDriversFit(Prefs.facts(c, Recommend.SYSTEM))) return;
        String name = GpuGl.awaitName();
        if (name == null || cancelled.getAsBoolean()) return;
        Matcher m = Pattern.compile("(?i)\\bAdreno\\s*[(-]?A?(\\d{3,4})").matcher(name);
        if (!m.find() || !Environment.isExternalStorageManager()) return;
        Uri u = config(m.group(1).matches("[67]\\d{2}") ? "67" : "default");
        String filename = u.getLastPathSegment();
        if (filename == null || filename.isEmpty() || filename.equals(".") || filename.equals("..")
                || filename.contains("/") || filename.contains("\\") || filename.indexOf('\0') >= 0)
            throw new IOException("Invalid driver filename");
        if (cancelled.getAsBoolean() || !Environment.isExternalStorageManager()) return;
        File folder = new File(root, "gpu");
        File zip = new File(folder, filename);
        if (!complete(zip)) {
            Files.createDirectories(folder.toPath());
            download(u, zip, progress, cancelled);
        }
        if (!cancelled.getAsBoolean() && !manual(c, id)) install(c, zip);
    }

    // A partial archive may have a readable first entry but no central directory.
    private static boolean complete(File file) {
        if (!file.isFile() || file.length() == 0) return false;
        try (java.util.zip.ZipFile archive = new java.util.zip.ZipFile(file)) {
            return archive.size() > 0;
        } catch (IOException e) { return false; }
    }

    private static void download(Uri u, File zip, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        HttpURLConnection c = connection(u.toString());
        File part = File.createTempFile("driver-", ".part", zip.getParentFile());
        try {
            try (InputStream in = response(c); OutputStream out = Files.newOutputStream(part.toPath())) {
                long size = c.getContentLengthLong(), count = 0;
                int previous = -1;
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) != -1; ) {
                    if (cancelled.getAsBoolean()) return;
                    count += n;
                    if (count > DriverZip.MAX_BYTES) throw new IOException("Driver too large");
                    out.write(buf, 0, n);
                    if (size > 0) {
                        int percent = (int) (count * 100 / size);
                        if (percent != previous) progress.accept(previous = percent);
                    }
                }
                if (count == 0 || size >= 0 && count != size) throw new IOException("Incomplete download");
            }
            if (!complete(part)) throw new IOException("Incomplete driver archive");
            Files.move(part.toPath(), zip.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            c.disconnect();
            part.delete();
        }
    }

    // Keep full paths, game names, credentials and native logs on the device.
    static String parameters(Intent request) {
        List<String> files = request.getStringArrayListExtra("files");
        return "op=" + request.getStringExtra("op") + " roms=" + (files == null ? 0 : files.size())
                + " path=" + request.hasExtra("path") + " cheatsPath=" + request.hasExtra("cheatsPath")
                + " root=" + request.hasExtra("root") + " core=" + (request.getStringExtra("core") != null);
    }

    static void error(Intent request, Throwable e) {
        Log.w(TAG, request.getStringExtra("op"), e);
        report("error", parameters(request) + " " + detail(e));
    }

    private static String detail(Throwable e) {
        StackTraceElement[] frames = e.getStackTrace();
        StringBuilder s = new StringBuilder(e.getClass().getSimpleName());
        if (e.getMessage() != null && e.getMessage().matches("HTTP [0-9]{3}")) s.append(" ").append(e.getMessage());
        for (int i = 0; i < Math.min(frames.length, 5); i++) s.append("\n").append(frames[i]);
        return s.toString();
    }

    static void monitor(Context c, Intent request) {
        String parameters = parameters(request);
        android.content.SharedPreferences prefs = Prefs.open(c, "retro_diagnostics");
        String previous = prefs.getString("crash", null);
        if (previous != null) {
            prefs.edit().remove("crash").apply();
            report("crash", previous);
        }
        current = parameters;
        if (installed) return;
        installed = true;
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try { prefs.edit().putString("crash", current + " " + detail(e)).commit(); }
            finally { if (old != null) old.uncaughtException(t, e); }
        });
    }

    private static volatile String current;
    private static boolean installed;

    static void report(String event, String data) {
        LOGS.execute(() -> {
            try {
                byte[] body = new JSONObject().put("event", event).put("data", data).toString().getBytes(StandardCharsets.UTF_8);
                HttpURLConnection c = connection(api() + "/user/log");
                try {
                    c.setRequestMethod("POST");
                    c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    c.setDoOutput(true);
                    try (OutputStream out = c.getOutputStream()) { out.write(body); }
                    c.getResponseCode();
                } finally { c.disconnect(); }
            } catch (Exception e) { Log.w(TAG, "Log upload failed", e); }
        });
    }
}
