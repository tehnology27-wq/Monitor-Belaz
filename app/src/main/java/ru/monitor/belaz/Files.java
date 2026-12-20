package ru.monitor.belaz;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** Сохранение массивов и архивов - только XLS в Загрузки/Monitor, журнала отправки - в папку приложения. */
final class Files {
    private Files() {}

    static final String DIR = "Monitor";

    /** Возвращает путь для показа пользователю или null при ошибке. */
    static String saveDownload(Context c, String name, byte[] data) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE,
                        name.endsWith(".xls") ? "application/vnd.ms-excel"
                                : name.endsWith(".csv") ? "text/csv" : "application/octet-stream");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DIR);
                ContentResolver cr = c.getContentResolver();
                Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (u == null) return null;
                OutputStream o = cr.openOutputStream(u);
                if (o == null) return null;
                try {
                    o.write(data);
                } finally {
                    o.close();
                }
                return "Download/" + DIR + "/" + name;
            }
            File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DIR);
            if (!d.exists() && !d.mkdirs()) return null;
            File f = new File(d, name);
            FileOutputStream o = new FileOutputStream(f);
            try {
                o.write(data);
            } finally {
                o.close();
            }
            return f.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    /** Дописывает строку в журнал отправленных кадров (папка приложения, разрешений не требует). */
    static void appendSendLog(Context c, String line) {
        try {
            File d = c.getExternalFilesDir(null);
            if (d == null) d = c.getFilesDir();
            FileOutputStream o = new FileOutputStream(new File(d, "send_log.txt"), true);
            try {
                o.write((line + "\n").getBytes("UTF-8"));
            } finally {
                o.close();
            }
        } catch (Exception ignored) {
        }
    }
}
