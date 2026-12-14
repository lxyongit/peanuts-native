package dev.nxnative.android;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.util.JsonReader;
import android.util.JsonToken;
import android.widget.Toast;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.folders.FolderList;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;

/** The only public game entry. Never forward caller flags, components or launcher control extras. */
public final class RetroActivity extends Activity {
    private static final int ACCESS = 71;
    private Intent pending;
    private boolean waiting;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null && state.getBoolean("waiting")) {
            waiting = true;
            pending = state.getParcelable("pending");
        } else accept(getIntent());
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("waiting", waiting);
        out.putParcelable("pending", pending);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        accept(intent);
    }

    private static String string(Intent i, String key) {
        String s = i.getStringExtra(key);
        if (s == null && i.hasExtra(key)) throw new IllegalArgumentException(key);
        return s;
    }

    private static String path(String s) {
        if (s == null || !s.startsWith("/") || s.indexOf('\0') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0)
            throw new IllegalArgumentException("path");
        return s;
    }

    private static ArrayList<String> paths(String json) throws IOException {
        if (json == null) throw new IOException("roms");
        ArrayList<String> list = new ArrayList<>();
        try (JsonReader in = new JsonReader(new StringReader(json))) {
            in.beginArray();
            while (in.hasNext()) {
                if (in.peek() != JsonToken.STRING) throw new IOException("roms");
                list.add(path(in.nextString()));
            }
            in.endArray();
            if (list.isEmpty() || in.peek() != JsonToken.END_DOCUMENT) throw new IOException("roms");
        }
        return list;
    }

    private void accept(Intent i) {
        Uri u = i.getData();
        if (!Intent.ACTION_VIEW.equals(i.getAction()) || u == null || !"retrosdk".equals(u.getScheme())
                || u.getPath() != null && !u.getPath().isEmpty() || u.getQuery() != null || u.getFragment() != null
                || u.getHost() == null || !u.getHost().equals(u.getEncodedAuthority())) { finish(); return; }
        String op = u.getHost();
        Intent next = new Intent(this, MainActivity.class).setAction(RetroLaunch.ACTION).putExtra("op", op);
        try {
            switch (op) {
                case "openRetroGame":
                case "deleteGame":
                    next.putStringArrayListExtra("files", paths(i.getStringExtra("roms")));
                    next.putExtra("core", string(i, "core"));
                    if ("openRetroGame".equals(op) && i.hasExtra("cheatsPath"))
                        next.putExtra("cheatsPath", path(string(i, "cheatsPath")));
                    break;
                case "setGPU":
                    next.putExtra("path", path(string(i, "path")));
                    break;
                case "openSettings":
                    String p = string(i, "path");
                    if (p != null && !p.trim().isEmpty()) next.putExtra("path", path(p));
                    break;
                default: finish(); return;
            }
            String root = string(i, "root");
            next.putExtra("root", root == null ? new File(Environment.getExternalStorageDirectory(), "rwEmulator").getPath() : path(root));
        } catch (IOException | RuntimeException e) {
            reject(R.string.retro_invalid);
            return;
        }
        pending = next;
        if (waiting) return;
        if (Environment.isExternalStorageManager()) { forward(); return; }
        waiting = true;
        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())), ACCESS);
        } catch (RuntimeException e) {
            try { startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), ACCESS); }
            catch (RuntimeException unavailable) { reject(R.string.retro_permission); }
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != ACCESS || !waiting || isFinishing()) return;
        waiting = false;
        if (Environment.isExternalStorageManager()) forward();
        else reject(R.string.retro_permission);
    }

    private void forward() {
        if (pending != null) {
            String op = pending.getStringExtra("op");
            if ("openRetroGame".equals(op) || "openSettings".equals(op))
                addDefaultFolder(new File(pending.getStringExtra("root"), "rom/switch"));
            startActivity(pending);
        }
        finish();
    }

    // Seed each RetroApp root once, before Home reads its folders. Respect later removals.
    private void addDefaultFolder(File folder) {
        android.content.SharedPreferences links = Prefs.open(this, "retro_links");
        String key = "default_folder\n" + folder.getPath();
        if (links.getBoolean(key, false)) return;
        try {
            if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) return;
            ArrayList<String> dirs = new ArrayList<>();
            if (FolderList.add(PeanutsPrefs.gameDirs(this), folder.getPath(), 0, dirs) == FolderList.Added.ADDED)
                PeanutsPrefs.gameDirs(this, dirs);
            links.edit().putBoolean(key, true).apply();
        } catch (SecurityException ignored) {
            // A read-only root must not block opening an explicitly supplied game.
        }
    }

    private void reject(int message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        finish();
    }
}
