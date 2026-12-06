package io.github.soulteary.farpad;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** One small text record per display name. The external copy can also be provisioned via ADB. */
final class DisplayModeFile {
    private static final String DIR = "display-modes";
    private static final String TAG = "FarPadModes";
    private static final int MAX_LINE = 128;
    private final File external;
    private final File internal;

    DisplayModeFile(Context app, String name) {
        String encoded = name == null || name.length() > 240 ? "" : Uri.encode(name);
        String file = encoded.isEmpty() || encoded.length() > 240 ? null : encoded + ".mode";
        File dir = null;
        try {
            dir = app.getExternalFilesDir(DIR);
        } catch (RuntimeException e) {
            Log.w(TAG, "External display profile directory unavailable", e);
        }
        external = file == null || dir == null ? null : new File(dir, file);
        internal = file == null ? null : new File(new File(app.getFilesDir(), DIR), file);
    }

    String read() {
        // A write to the fallback while external storage was unavailable supersedes an older copy.
        File first = external, second = internal;
        if (modified(internal) > modified(external)) {
            first = internal;
            second = external;
        }
        String value = read(first);
        return value != null ? value : read(second);
    }

    boolean write(String value) {
        if (write(external, value)) return true;
        return write(internal, value);
    }

    private static long modified(File file) {
        try {
            return file == null ? 0 : file.lastModified();
        } catch (SecurityException e) {
            return 0;
        }
    }

    private static AtomicFile checked(File file) throws IOException {
        File dir = file.getParentFile();
        File expected = new File(dir.getParentFile().getCanonicalFile(), DIR);
        if (!dir.getCanonicalFile().equals(expected)) throw new IOException("Unexpected profile directory");
        // AtomicFile may recover or rename these siblings in addition to opening its base file.
        for (String suffix : new String[]{"", ".bak", ".new"}) {
            File path = new File(expected, file.getName() + suffix);
            if (!path.equals(path.getCanonicalFile()) || (path.exists() && !path.isFile())) {
                throw new IOException("Unexpected profile path");
            }
        }
        return new AtomicFile(new File(expected, file.getName()));
    }

    private static String read(File file) {
        if (file == null) return null;
        try (FileInputStream input = checked(file).openRead()) {
            if (input.getChannel().size() > MAX_LINE + 2) return null;
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int next;
            while ((next = input.read()) != -1 && next != '\n') {
                if (line.size() == MAX_LINE) return null;
                line.write(next);
            }
            return line.toString("UTF-8").trim();
        } catch (FileNotFoundException missing) {
            return null;
        } catch (IOException | SecurityException e) {
            Log.w(TAG, "Could not read display profile", e);
            return null;
        }
    }

    private static boolean write(File file, String value) {
        if (file == null) return false;
        try {
            AtomicFile atomic = checked(file);
            FileOutputStream output = atomic.startWrite();
            try {
                output.write((value + "\n").getBytes(StandardCharsets.UTF_8));
                atomic.finishWrite(output);
            } catch (IOException | RuntimeException e) {
                atomic.failWrite(output);
                throw e;
            }
            // finishWrite logs rename failures without throwing. Confirm the committed record.
            return value.equals(read(file));
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not save display profile", e);
            return false;
        }
    }
}
