package dev.nxnative.android;

import dev.peanuts.ui.UiText;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Environment;
import android.widget.Toast;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.build.BuildListener;
import dev.peanuts.build.BuildPipeline;
import dev.peanuts.build.BuildQueue;
import dev.peanuts.build.BuildRequest;
import dev.peanuts.build.GameEnv;
import dev.peanuts.build.Kits;
import dev.peanuts.build.NspDirect;
import dev.peanuts.ui.FontGate;
import dev.peanuts.ui.LibraryScanner;

import org.json.JSONArray;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One validated request in the launcher. The build service owns its job even if this window goes away. */
final class RetroLaunch {
    static final String ACTION = "dev.peanuts.RETRO_REQUEST";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final MainActivity a;
    final Intent request;
    private final File root, data, builds;
    private final String op;
    private final SharedPreferences links;
    private final Runnable observe = this::buildChanged;
    private volatile boolean closed;
    private boolean setup, configuring;
    private ProgressDialog progress;
    private AlertDialog confirmation;
    private Game target;
    private volatile int job;
    private Runnable deferred;

    RetroLaunch(MainActivity a, Intent intent) {
        this.a = a;
        request = intent;
        op = intent.getStringExtra("op");
        root = new File(intent.getStringExtra("root"));
        data = new File(root, "system/" + a.getPackageName());
        builds = new File(data, "builds");
        links = Prefs.open(a, "retro_links");
        job = intent.getIntExtra("job", 0);
    }

    void begin() {
        RetroNetwork.monitor(a, request);
        if (!Environment.isExternalStorageManager()) { fail(a.getString(R.string.retro_permission)); return; }
        if (!data.getPath().equals(Prefs.of(a).getString("retro_data", null))
                && !Prefs.of(a).edit().putString("retro_data", data.getPath()).commit()) { fail(data.getPath()); return; }
        String path = request.getStringExtra("path");
        if ("setGPU".equals(op)) {
            // A driver contains native code. The VIEW filter is also reachable by other apps.
            confirmation = new AlertDialog.Builder(a).setMessage(a.getString(R.string.retro_install, path))
                    .setPositiveButton(android.R.string.ok, (d, w) -> driver(null))
                    .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                    .setOnCancelListener(d -> finish()).show();
        } else if ("openSettings".equals(op) && path == null) {
            close();
            a.page(true);
        } else if ("openRetroGame".equals(op) && !PeanutsPrefs.setupDone(a) && Game.load(a).isEmpty()
                && (request.getBooleanExtra("setup", false) || !PeanutsPrefs.hasKeys(a)
                && files().stream().noneMatch(p -> p.toLowerCase(java.util.Locale.ROOT).endsWith(".nup")))) {
            setup = true;
            request.putExtra("setup", true);
            a.page(false);
        } else if (job != 0) {
            BuildPipeline.resume(a);
            watch();
        } else {
            show(R.string.retro_preparing, -1);
            work(this::resolve);
        }
    }

    void setupFinished() {
        if (!closed && setup) { setup = false; begin(); }
    }

    private List<String> files() {
        return "openSettings".equals(op) ? Collections.singletonList(request.getStringExtra("path"))
                : request.getStringArrayListExtra("files");
    }

    private String key(String path) { return data + "\n" + GameList.canon(path); }

    /** Only a card associated with this actual source may be removed, including after the original has disappeared. */
    private Game linked(List<Game> games) throws IOException {
        Set<String> paths = new HashSet<>(), cards = new HashSet<>();
        for (String path : files()) {
            String canonical = GameList.canon(path);
            paths.add(canonical);
            String card = links.getString(data + "\n" + canonical, null);
            if (card != null) cards.add(card);
        }
        Game match = null;
        for (Game g : games) {
            if (!cards.contains(g.titleId + "\n" + g.gameDir) && !paths.contains(GameList.canon(g.gameDir))
                    && Collections.disjoint(paths, NspDirect.referencedFiles(new File(g.gameDir)))) continue;
            if (match != null) throw new IOException(a.getString(R.string.retro_invalid));
            match = g;
        }
        return match;
    }

    private void resolve() throws Exception {
        if (!"openRetroGame".equals(op)) {
            Game found = linked(Game.load(a));
            if ("deleteGame".equals(op)) {
                ui(() -> {
                    if (found != null) {
                        a.removeEntry(found);
                        String value = found.titleId + "\n" + found.gameDir;
                        SharedPreferences.Editor edit = links.edit().remove(stampKey(found.titleId));
                        for (Map.Entry<String, ?> e : links.getAll().entrySet())
                            if (value.equals(e.getValue()) && e.getKey().startsWith(data + "\n")) edit.remove(e.getKey());
                        edit.apply();
                    }
                    finish();
                });
                return;
            }
            if (found != null) { settings(found); return; }
        }

        BuildRequest r = LibraryScanner.fromFiles(a, files(), builds);
        if (r == null) throw new IOException(a.getString(R.string.retro_game));
        String missing = Profile.missing(r.titleId, r.name);
        if (missing != null) {
            if (missing.equals(Profile.notIncluded(r.titleId, r.name))) {
                missing = (r.name == null || r.name.isEmpty() ? r.titleId : r.name) + "\n"
                        + UiText.label(a, "This app version does not include this game. Install an app version that includes it.");
            }
            throw new IOException(missing);
        }
        if ("openSettings".equals(op)) {
            File pack = new File(builds, r.titleId + "/pack");
            settings(new Game(r.titleId, r.name, r.base.getPath(), pack.getPath()));
            return;
        }
        if (!ensureFirmware()) return;
        BuildQueue.Item pending = BuildPipeline.queue(a).of(r.titleId);
        if (pending != null && !pending.stopped()) { ui(() -> enqueue(r, false)); return; }
        Game g = card(r);
        if (g != null && Game.ready(g) && (!r.needsImport()
                || (g.titleId + "\n" + g.gameDir).equals(links.getString(key(r.base.getPath()), null))
                    && stamp(r).equals(links.getString(stampKey(r.titleId), null))
                || NspDirect.upToDate(new File(g.gameDir), r.inputs()))) {
            prepare(r, g);
            return;
        }
        if (!r.needsImport()) {
            File existing = Folders.packFor(a, r.base, r.titleId);
            if (existing != null) {
                Game ready = new Game(r.titleId, r.name, r.base.getPath(), existing.getPath());
                if (Game.ready(ready)) { prepare(r, Game.put(a, ready)); return; }
            }
        }
        Files.createDirectories(builds.toPath());
        ui(() -> enqueue(r, false));
    }

    private void settings(Game game) {
        ui(() -> { close(); GameSettings.open(a, game); });
    }

    private Game card(BuildRequest r) {
        File dir = new File(builds, r.titleId);
        for (Game g : Game.load(a)) {
            if (!r.titleId.equalsIgnoreCase(g.titleId)) continue;
            if (!r.needsImport() && GameList.samePath(g.gameDir, r.base.getPath())) return g;
            if (r.needsImport() && dir.equals(new File(g.gameDir).getParentFile())
                    && GameList.samePath(g.packDir, new File(dir, "pack").getPath())) return g;
        }
        return null;
    }

    private String stampKey(String id) { return "inputs\n" + data + "\n" + id; }

    private static String stamp(BuildRequest r) {
        JSONArray inputs = new JSONArray();
        for (File f : r.inputs()) inputs.put(f.getPath()).put(f.length()).put(f.lastModified());
        return inputs.toString();
    }

    private void enqueue(BuildRequest r, boolean buildAnyway) {
        BuildQueue.Item old = BuildPipeline.queue(a).of(r.titleId);
        if (old != null && !old.stopped()) {
            if (!old.request.inputs().equals(r.inputs()) || !r.buildDestination.equals(old.request.buildDestination)) {
                fail(a.getString(R.string.retro_busy));
                return;
            }
            job = old.id;
        } else {
            job = BuildPipeline.start(a, r, buildAnyway, new BuildListener() {
                public void progress(String step, int percent, String detail) {}
                public void done(boolean ok, String message, String code) {
                    if (!ok && job == 0) ui(() -> fail(message));
                }
            });
            if (job == 0) return;
            BuildPipeline.detach(job);   // Home owns the listener. Follow the queue independently.
        }
        request.putExtra("job", job);
        watch();
    }

    private void watch() {
        BuildPipeline.observe(observe);
        buildChanged();
    }

    private void buildChanged() {
        if (closed) return;
        BuildQueue q = BuildPipeline.queue(a);
        BuildQueue.Item it = q.get(job);
        if (it == null || !builds.getPath().equals(it.request.buildDestination) || it.waiting() && q.held()) { fail(a.getString(R.string.retro_busy)); return; }
        if (it.stopped()) {
            BuildPipeline.unobserve(observe);
            if (!it.buildAnyway && BuildListener.WRONG_VERSION.equals(it.code)) {
                ui(() -> confirmVersion(it));
            } else fail(it.message);
            return;
        }
        if (it.ready()) {
            BuildPipeline.unobserve(observe);
            work(() -> {
                Game g = card(it.request);
                if (g == null) throw new IOException(a.getString(R.string.retro_game));
                if (ensureFirmware()) prepare(it.request, g);
            });
            return;
        }
        Map<String, Object> state = BuildPipeline.snapshot();
        boolean active = BuildPipeline.running() == job && state != null;
        show(R.string.retro_preparing, active ? (Integer) state.get("percent") : -1);
        if (progress == null) return;
        if (active) progress.setMessage(UiText.progress(a, String.valueOf(state.get("detail"))));
        else if (BuildPipeline.waitReason() != null) progress.setMessage(UiText.label(a, BuildQueue.waitText(BuildPipeline.waitReason())));
    }

    private void confirmVersion(BuildQueue.Item it) {
        dismiss();
        String[] parts = it.message.split("\n\n", 2);
        confirmation = Ui.explain(a, it.name(), parts[0], parts.length > 1 ? parts[1] : null)
                .setPositiveButton("Build anyway", (d, w) -> {
                    if (closed || job != it.id) return;
                    // Consent applies only to the stopped request shown here, never to a replacement.
                    if (BuildPipeline.queue(a).of(it.titleId()) != it || !it.stopped()) {
                        fail(a.getString(R.string.retro_busy));
                        return;
                    }
                    job = 0;
                    request.removeExtra("job");
                    show(R.string.retro_preparing, -1);
                    enqueue(it.request, true);
                })
                .setNegativeButton("Cancel", (d, w) -> finish())
                .setOnCancelListener(d -> finish()).show();
    }

    /** Settings, removal and GPU-only requests never trigger a firmware download. */
    private boolean ensureFirmware() {
        if (closed || PeanutsPrefs.hasFonts(a)) return !closed;
        try {
            new RetroFirmware(a, this::firmwareProgress, () -> closed).ensure(root);
            ui(() -> show(R.string.retro_preparing, -1));
            return !closed;
        } catch (IOException | RuntimeException e) {
            if (closed) return false;
            RetroNetwork.error(request, e);
            ui(() -> {
                dismiss();
                confirmation = new AlertDialog.Builder(a)
                        .setMessage(R.string.firmware_failed)
                        .setPositiveButton(R.string.firmware_retry, (d, w) -> begin())
                        .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                        .setOnCancelListener(d -> finish()).show();
            });
            return false;
        }
    }

    private void firmwareProgress(int stage, long done, long total) {
        ui(() -> {
            show(stage, total > 0 ? (int) (done * 100 / total) : -1);
            if (progress == null || done == 0) return;
            String bytes = android.text.format.Formatter.formatShortFileSize(a, done);
            if (total > 0) bytes += " / " + android.text.format.Formatter.formatShortFileSize(a, total);
            progress.setMessage(a.getString(stage) + "\n" + bytes);
        });
    }

    private void prepare(BuildRequest r, Game g) throws Exception {
        if (closed) return;
        if (Kits.MARK_OFF.equals(Kits.mark(a, g.titleId, new File(g.packDir)))) throw new IOException(Kits.MARK_OFF);
        SharedPreferences.Editor edit = links.edit().putString(stampKey(r.titleId), stamp(r));
        for (File f : r.inputs()) edit.putString(key(f.getPath()), g.titleId + "\n" + g.gameDir);
        edit.apply();
        GameEnv.ensureBuildId(a, g.titleId, new File(g.gameDir));
        String cheats = request.getStringExtra("cheatsPath");
        if (cheats != null) {
            try { importCheats(g, new File(cheats)); }
            catch (IOException | RuntimeException e) { warn(R.string.retro_cheats, e); }
        }
        if (closed) return;
        Prefs.gameLang(a, g.titleId, GameLanguage.code(RetroNetwork.locale().toLanguageTag()));
        ui(() -> {
            dismiss();
            a.refresh();
            target = g;
            FontGate.check(a, g.titleId, g.name, () -> { if (!closed) a.launch(g); });
        });
    }

    private void importCheats(Game g, File file) throws IOException {
        Set<String> builds = CheatsUi.builds(g);
        File folder = CheatsUi.folder(a, g.titleId);
        Cheats.ZipContent content;
        try (InputStream in = Files.newInputStream(file.toPath())) {
            if (file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                content = Cheats.readZip(in, g.titleId, builds);
            } else {
                byte[] bytes = Cheats.readMax(in, Cheats.MAX_FILE);
                String why = Cheats.checkImport(bytes, file.getName(), builds);
                if (why != null) throw new IOException(why);
                String text = new String(bytes, StandardCharsets.UTF_8);
                String normalized = Cheats.normalize(text, Cheats.buildOf(text, file.getName()));
                content = new Cheats.ZipContent();
                content.files.put(file.getName(), normalized.getBytes(StandardCharsets.UTF_8));
            }
        }
        Cheats.takeZip(folder, content, builds);
        if (content.master != null) Prefs.cheats(a, g.titleId, content.master);
        if (content.on != null) Prefs.cheatsOn(a, g.titleId, content.on);
    }

    boolean matches(Game g) {
        return !closed && target != null && target.titleId.equals(g.titleId) && target.gameDir.equals(g.gameDir);
    }

    /** Called after MainActivity.launch has checked the pack, save, shaders and mods. */
    void driver(Game g) {
        if (configuring || closed) return;
        configuring = true;
        show(R.string.retro_driver, -1);
        work(() -> {
            if (g == null) {
                RetroNetwork.install(a, new File(request.getStringExtra("path")));
                ui(this::finish);
                return;
            }
            try {
                RetroNetwork.automatic(a, root, g.titleId, pct -> ui(() -> show(R.string.retro_driver, pct)), () -> closed);
            } catch (Exception e) { warn(R.string.retro_gpu_failed, e); }
            ui(() -> {
                dismiss();
                if (!Environment.isExternalStorageManager()) { fail(a.getString(R.string.retro_permission)); return; }
                configuring = false;
                a.startChecked(g);
            });
        });
    }

    private interface Work { void run() throws Exception; }

    private void work(Work task) {
        IO.execute(() -> {
            if (closed) return;
            try {
                if (!Environment.isExternalStorageManager()) throw new IOException(a.getString(R.string.retro_permission));
                task.run();
            } catch (Exception e) {
                ui(() -> fail(e.getMessage()));
            }
        });
    }

    private void warn(int id, Exception e) {
        RetroNetwork.error(request, e);
        a.runOnUiThread(() -> { if (!closed) Toast.makeText(a, id, Toast.LENGTH_LONG).show(); });
    }

    private void ui(Runnable task) {
        a.runOnUiThread(() -> {
            if (closed || a.isFinishing() || a.isDestroyed()) return;
            if (a.retroResumed()) task.run();
            else deferred = task;
        });
    }

    void resume() {
        Runnable task = deferred;
        deferred = null;
        if (!closed && task != null) task.run();
    }

    private void show(int message, int percent) {
        if (a.isDestroyed() || a.isFinishing()) return;
        if (progress == null) {
            progress = new ProgressDialog(a);
            progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
            progress.setCanceledOnTouchOutside(false);
            progress.setOnCancelListener(d -> close());
            progress.show();
        }
        progress.setMessage(a.getString(message));
        progress.setIndeterminate(percent < 0);
        if (percent >= 0) progress.setProgress(percent);
    }

    private void dismiss() {
        if (progress != null) { progress.dismiss(); progress = null; }
    }

    private void fail(String message) {
        if (closed) return;
        RetroNetwork.error(request, new IOException(message));
        close();
        a.error(a.getString(R.string.retro_failure) + (message == null ? "" : "\n" + UiText.label(a, message)));
    }

    void finish() { close(); a.finish(); }

    void close() {
        closed = true;
        BuildPipeline.unobserve(observe);
        dismiss();
        if (confirmation != null) confirmation.dismiss();
        if (a.retro == this) a.retro = null;
    }
}
