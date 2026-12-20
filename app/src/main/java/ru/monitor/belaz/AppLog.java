package ru.monitor.belaz;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Журнал работы: пишется с самого запуска в Загрузки/Monitor/Logs. Перед каждым запуском папка очищается.
 * app_*.txt - действия пользователя и поведение приложения; can_*.txt - все принятые и отправленные кадры;
 * CRASH_*.txt - причина падения (также дублируется в app_*.txt).
 */
final class AppLog {
    private AppLog() {}

    static final String REL = "Download/Monitor/Logs";
    private static final long PART = 20L * 1024 * 1024;    // размер одного файла кадров
    private static final int MAX_PARTS = 10;               // всего не больше 200 МБ кадров за запуск

    private static Context ctx;
    private static Sink app;
    private static Sink can;
    private static String stamp;
    private static volatile boolean crashed = false;
    private static final Set<String> seen = new HashSet<String>();

    // ------------------------------------------------------------------ приёмник

    private static final class Sink {
        final String base;
        final boolean parted;
        final SimpleDateFormat tf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
        final StringBuilder buf = new StringBuilder();
        FileOutputStream out;
        ParcelFileDescriptor pfd;
        long size = 0;
        int part = 1;
        String where = "";
        boolean capped = false;

        Sink(String base, boolean parted) {
            this.base = base;
            this.parted = parted;
        }

        synchronized void line(long t, String s) {
            if (capped) return;
            buf.append(tf.format(new Date(t))).append(' ').append(s).append('\n');
            if (buf.length() > 64 * 1024) flushLocked();
        }

        synchronized void flush() {
            flushLocked();
        }

        private void flushLocked() {
            if (buf.length() == 0) return;
            byte[] b;
            try {
                b = buf.toString().getBytes("UTF-8");
            } catch (Exception e) {
                b = new byte[0];
            }
            buf.setLength(0);
            try {
                if (out == null) open();
                if (out == null) return;
                out.write(b);
                size += b.length;
                if (parted && size >= PART) {
                    close();
                    if (part >= MAX_PARTS) {
                        capped = true;
                        return;
                    }
                    part++;
                }
            } catch (Throwable e) {
                try {
                    close();
                } catch (Throwable ignored) {
                }
            }
        }

        synchronized void sync() {
            flushLocked();
            try {
                if (out != null) out.getFD().sync();
            } catch (Throwable ignored) {
            }
        }

        private void open() {
            size = 0;
            String name = parted ? base + "_" + part + ".txt" : base + ".txt";
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentResolver cr = ctx.getContentResolver();
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, REL);
                    Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (u != null) {
                        pfd = cr.openFileDescriptor(u, "w");
                        if (pfd != null) {
                            out = new FileOutputStream(pfd.getFileDescriptor());
                            where = REL + "/" + name;
                            return;
                        }
                    }
                } else {
                    File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Monitor/Logs");
                    if (d.isDirectory() || d.mkdirs()) {
                        File f = new File(d, name);
                        out = new FileOutputStream(f);
                        where = f.getAbsolutePath();
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
            // запасной вариант: папка данных приложения
            try {
                File d = ctx.getExternalFilesDir("Logs");
                if (d == null) d = new File(ctx.getFilesDir(), "Logs");
                d.mkdirs();
                File f = new File(d, name);
                out = new FileOutputStream(f);
                where = f.getAbsolutePath() + " (запасное место: в Загрузки писать не удалось)";
            } catch (Throwable ignored) {
            }
        }

        void close() {
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
            try {
                if (pfd != null) pfd.close();
            } catch (Throwable ignored) {
            }
            out = null;
            pfd = null;
        }
    }

    // ------------------------------------------------------------------ запуск

    /** Вызывается первым делом при старте процесса (из Application). */
    static void init(Context c) {
        if (ctx != null) return;
        ctx = c.getApplicationContext();
        String cleaned = "";
        try {
            cleaned = cleanOld();
        } catch (Throwable e) {
            cleaned = "ошибка очистки: " + e;
        }
        stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        app = new Sink("app_" + stamp, false);
        can = new Sink("can_" + stamp, true);

        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    crash(t, e);
                } catch (Throwable ignored) {
                }
                if (prev != null) prev.uncaughtException(t, e);
                else System.exit(10);
            }
        });

        Thread fl = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        return;
                    }
                    app.flush();
                    can.flush();
                }
            }
        }, "log-flush");
        fl.setDaemon(true);
        fl.start();

        i("APP", "Запуск процесса. Очистка старых журналов: " + cleaned);
        i("APP", "Устройство: " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + "), ABI " + Build.SUPPORTED_ABIS[0]);
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            i("APP", "Версия приложения " + pi.versionName + " (" + pi.versionCode + ")");
        } catch (Throwable ignored) {
        }
        app.flush();
        i("APP", "Журнал: " + app.where);
        app.flush();
    }

    /** Удаляет журналы прошлых запусков. Возвращает краткий итог. */
    private static String cleanOld() {
        int ok = 0;
        int bad = 0;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Cursor c = cr.query(base, new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", new String[]{REL + "/%"}, null);
            if (c != null) {
                try {
                    while (c.moveToNext()) {
                        try {
                            if (cr.delete(ContentUris.withAppendedId(base, c.getLong(0)), null, null) > 0) ok++;
                            else bad++;
                        } catch (Throwable e) {
                            bad++;
                        }
                    }
                } finally {
                    c.close();
                }
            }
        } else {
            File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Monitor/Logs");
            File[] fs = d.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (f.isFile()) {
                        if (f.delete()) ok++;
                        else bad++;
                    }
                }
            }
        }
        File d2 = ctx.getExternalFilesDir("Logs");
        File[] fs2 = d2 == null ? null : d2.listFiles();
        if (fs2 != null) {
            for (File f : fs2) {
                if (f.isFile()) {
                    if (f.delete()) ok++;
                    else bad++;
                }
            }
        }
        return "удалено файлов " + ok + (bad > 0 ? ", не удалось удалить " + bad + " (созданы другой установкой приложения)" : "");
    }

    // ------------------------------------------------------------------ запись

    private static void put(String level, String tag, String msg) {
        Sink s = app;
        if (s == null) return;
        s.line(System.currentTimeMillis(), "[" + Thread.currentThread().getName() + "] " + level + " " + tag + ": " + msg);
    }

    /** Событие работы приложения. */
    static void i(String tag, String msg) {
        put("I", tag, msg);
    }

    /** Действие пользователя. Сразу пишется в файл (write), чтобы строка не потерялась при падении процесса. */
    static void act(String msg) {
        put("I", "ACT", msg);
        flush();
    }

    /** Ошибка, при необходимости с трассировкой. Сразу пишется в файл. */
    static void e(String tag, String msg, Throwable t) {
        put("E", tag, t == null ? msg : msg + "\n" + stack(t));
        flush();
    }

    /** Записать сообщение один раз за запуск (для повторяющихся ошибок). */
    static void once(String tag, String msg, Throwable t) {
        String k = tag + msg + (t == null ? "" : t.toString());
        synchronized (seen) {
            if (!seen.add(k)) return;
        }
        e(tag, msg, t);
    }

    /** Кадр шины. dir: RX / TX. */
    static void can(String dir, CanFrame f, String extra) {
        Sink s = can;
        if (s == null) return;
        s.line(f.t, dir + " " + String.format(Locale.US, "%08X", f.id) + (f.ext ? " x" : " s") + " "
                + f.hex() + (extra == null || extra.length() == 0 ? "" : "  " + extra));
    }

    static void flush() {
        if (app != null) app.flush();
        if (can != null) can.flush();
    }

    private static String stack(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private static void crash(Thread t, Throwable e) {
        if (crashed) return;
        crashed = true;
        String text = "Необработанное исключение в потоке \"" + t.getName() + "\"\n" + stack(e);
        put("F", "CRASH", text);
        // отдельный файл с причиной падения
        Sink cs = new Sink("CRASH_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()), false);
        cs.line(System.currentTimeMillis(), text);
        cs.sync();
        cs.close();
        if (app != null) app.sync();
        if (can != null) can.sync();
    }
}
