package com.darren.batterylens;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Local offline crash log recorder (no internet, capped at 32 KB). */
final class CrashLogger {
    private static final String LOG_FILE = "crash_log.txt";
    private static final int MAX_BYTES = 32 * 1024;
    private static volatile boolean installed;

    private CrashLogger() { }

    static synchronized void install(Context context) {
        if (installed || context == null) return;
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                writeCrash(app, thread, throwable);
            } catch (Throwable ignored) { }
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
        installed = true;
    }

    private static void writeCrash(Context app, Thread thread, Throwable throwable) throws Exception {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        pw.println("=== " + ts + " | Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ") | " + thread.getName() + " ===");
        throwable.printStackTrace(pw);
        pw.println();
        pw.flush();
        String existing = read(app);
        String combined = sw.toString() + existing;
        byte[] bytes = combined.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            byte[] trimmed = new byte[MAX_BYTES];
            System.arraycopy(bytes, 0, trimmed, 0, MAX_BYTES);
            bytes = trimmed;
        }
        File file = new File(app.getFilesDir(), LOG_FILE);
        try (FileOutputStream fos = new FileOutputStream(file, false)) {
            fos.write(bytes);
        }
    }

    static String read(Context context) {
        if (context == null) return "";
        File file = new File(context.getApplicationContext().getFilesDir(), LOG_FILE);
        if (!file.exists()) return "";
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = fis.read(buf)) != -1) {
                out.write(buf, 0, r);
                if (out.size() >= MAX_BYTES) break;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    static boolean hasLogs(Context context) {
        if (context == null) return false;
        File file = new File(context.getApplicationContext().getFilesDir(), LOG_FILE);
        return file.exists() && file.length() > 0L;
    }

    static void clear(Context context) {
        if (context == null) return;
        File file = new File(context.getApplicationContext().getFilesDir(), LOG_FILE);
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
