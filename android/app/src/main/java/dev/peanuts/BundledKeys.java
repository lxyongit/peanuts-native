package dev.peanuts;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import dev.peanuts.ui.ImporterPort;

/** Initialize the private key directory before setup or a RetroSDK scan can read it. */
public final class BundledKeys {
    private BundledKeys() {}

    public static void install(Context context) {
        File prod = PeanutsPrefs.keysFile(context);
        File dir = prod.getParentFile();
        File title = new File(dir, "title.keys");
        if (prod.length() > 0 && title.length() > 0) return;

        try {
            // The native reader looks for title.keys next to the supplied file, even during validation.
            // Publish prod.keys last so an interrupted first start can finish on the next launch.
            if (title.length() == 0) copy(context, title, false);
            if (prod.length() == 0) copy(context, prod, true);
        } catch (FileNotFoundException absent) {
            // A build without local assets keeps the existing setup flow.
        } catch (IOException | SecurityException e) {
            Log.w("peanuts", "Could not initialize local keys: " + e.getClass().getSimpleName());
        }
    }

    private static void copy(Context context, File destination, boolean validate) throws IOException {
        try (InputStream in = context.getAssets().open("keys/" + destination.getName())) {
            File dir = destination.getParentFile();
            Files.createDirectories(dir.toPath());
            File temp = File.createTempFile("import-", ".tmp", dir);
            try {
                if (Files.copy(in, temp.toPath(), StandardCopyOption.REPLACE_EXISTING) == 0)
                    throw new IOException("Empty asset");
                if (validate && ImporterPort.get().keys(temp.getPath()) != 0)
                    throw new IOException("Importer rejected local asset");
                Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                temp.delete();
            }
        }
    }
}
