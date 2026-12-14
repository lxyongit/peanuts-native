package dev.nxnative.android;

import android.app.Activity;
import android.os.Environment;
import android.os.SystemClock;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.ui.ImporterPort;
import dev.peanuts.ui.LibrarySettings;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Runs on RetroLaunch's serial IO worker. Only the nested firmware archive is imported. */
final class RetroFirmware {
    private static final String BUNDLE = "switch-firmware.zip", PAYLOAD = "firmware.zip";
    private static final long LIMIT = 8L << 30; // same limit as the manual ZIP picker

    interface Progress { void update(int message, long done, long total); }

    private final Activity activity;
    private final Progress progress;
    private final BooleanSupplier cancelled;

    RetroFirmware(Activity activity, Progress progress, BooleanSupplier cancelled) {
        this.activity = activity;
        this.progress = progress;
        this.cancelled = cancelled;
    }

    void ensure(File root) throws IOException {
        if (PeanutsPrefs.hasFonts(activity)) return;
        progress.update(R.string.firmware_checking, 0, -1);
        if (!ImporterPort.ensureKeys(activity)) throw new IOException("Firmware importer unavailable");

        File shared = new File(root, "system/switch");
        File eden = new File(Environment.getExternalStorageDirectory(), "rwEmulator/system/switch");
        Set<File> local = new LinkedHashSet<>();
        String picked = PeanutsPrefs.firmwareDir(activity);
        if (picked != null && new File(picked).isAbsolute()) local.add(new File(picked));
        for (File dir : new File[] {shared, eden}) {
            local.add(new File(dir, PAYLOAD));
            local.add(new File(dir, "firmware"));
            local.add(new File(dir, BUNDLE));
        }
        for (File source : local) {
            check();
            if (PeanutsPrefs.hasFonts(activity)) return;
            if (!source.canRead()) continue;
            try {
                if (BUNDLE.equals(source.getName())) {
                    if (unpack(source, null)) return;
                } else {
                    progress.update(R.string.firmware_installing, 0, -1);
                    if (LibrarySettings.importForLaunch(activity, source, source)) return;
                }
            } catch (IOException e) {
                check(); // an unreadable local ZIP must not prevent trying another source
            }
        }

        check();
        if (PeanutsPrefs.hasFonts(activity)) return;
        // The outer archive is transient and private. Do not put a copy of the bundle on shared storage.
        File partial = new File(activity.getCacheDir(), "retro-firmware.download");
        try {
            download(partial);
            check();
            if (!unpack(partial, new File(shared, PAYLOAD))) throw new IOException("Firmware import failed");
        } finally {
            partial.delete();
        }
    }

    private void download(File target) throws IOException {
        HttpURLConnection connection = RetroNetwork.firmwareConnection();
        try {
            progress.update(R.string.firmware_downloading, 0, -1);
            if (connection.getResponseCode() != 200) throw new IOException("HTTP " + connection.getResponseCode());
            try (InputStream in = connection.getInputStream()) {
                copy(in, target, connection.getContentLengthLong(), R.string.firmware_downloading);
            }
        } finally {
            connection.disconnect();
        }
    }

    private boolean unpack(File bundle, File cache) throws IOException {
        try (ZipFile zip = new ZipFile(bundle)) {
            ZipEntry entry = zip.getEntry(PAYLOAD);
            if (entry == null || entry.isDirectory()) return false;
            // Never use an archive path as an output filename. Leave existing user files untouched.
            File folder = cache == null ? null : cache.getParentFile();
            boolean save = folder != null && !cache.exists() && (folder.isDirectory() || folder.mkdirs()) && folder.canWrite();
            File tmp;
            try {
                tmp = File.createTempFile("peanuts-fw-", ".part", save ? folder : activity.getCacheDir());
            } catch (IOException e) {
                if (!save) throw e;
                save = false;
                tmp = File.createTempFile("peanuts-fw-", ".part", activity.getCacheDir());
            }
            try {
                try (InputStream in = zip.getInputStream(entry)) {
                    copy(in, tmp, entry.getSize(), R.string.firmware_extracting);
                }
                check();
                progress.update(R.string.firmware_installing, 0, -1);
                if (!LibrarySettings.importForLaunch(activity, tmp, null)) return false;
                if (save && !cache.exists()) {
                    try {
                        Files.move(tmp.toPath(), cache.toPath());
                        PeanutsPrefs.firmwareDir(activity, cache.getPath());
                    } catch (IOException ignored) {
                        // The private installation is already complete. Caching is optional.
                    }
                }
                return true;
            } finally {
                tmp.delete();
            }
        }
    }

    private void copy(InputStream in, File target, long total, int stage) throws IOException {
        if (total == 0 || total > LIMIT) throw new IOException("Invalid firmware size");
        long done = 0, next = 0;
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream out = Files.newOutputStream(target.toPath())) {
            for (int n; (n = in.read(buffer)) != -1; ) {
                check();
                done += n;
                if (done > LIMIT || total > 0 && done > total) throw new IOException("Invalid firmware size");
                out.write(buffer, 0, n);
                long now = SystemClock.elapsedRealtime();
                if (now >= next) {
                    progress.update(stage, done, total);
                    next = now + 150;
                }
            }
        }
        if (done == 0 || total > 0 && done != total) throw new IOException("Incomplete firmware archive");
        progress.update(stage, done, done);
    }

    private void check() throws InterruptedIOException {
        if (cancelled.getAsBoolean() || !Environment.isExternalStorageManager()) throw new InterruptedIOException();
    }
}
