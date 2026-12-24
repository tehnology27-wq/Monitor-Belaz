package ru.monitor.belaz;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements CanLink.Events {
    private static final String ACTION_USB = "ru.monitor.belaz.USB_PERMISSION";
    private static final int REQ_OPEN = 71;
    private static final int REQ_ARCH = 74;
    private static final int REQ_ARRAY = 75;
    private static final int REQ_ARCH_CSV = 76;
    private static final int REQ_STORAGE = 72;
    private static final int REQ_BT = 73;
    private static final int DW = 934;
    private static final int DH = 709;
    // Страница КАБИНА выше остальных: исходная панель + полная таблица архива (50 строк) под ней.
    // Внутри окна она масштабируется до обычной высоты страницы (609 px), поэтому окно и верхний
    // ряд кнопок на всех страницах имеют одинаковый масштаб и размеры.
    private static final int KAB_EXTRA_H = 488;
    private static final int KAB_PAGE_H = 609 + KAB_EXTRA_H;
    private static final int P_KAB = 0;
    private static final int P_DRIVE = 1;
    private static final int P_COMM = 2;
    private static final int P_ARR = 3;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Telemetry tel = new Telemetry();
    private final ArrayCapture arr = new ArrayCapture();
    private final List<String[]> txRows = new ArrayList<String[]>();
    private final SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private FormBuilder fb;
    private Dash dash;
    private ZoomFrame zf;
    private Ui.Abs win;
    private Ui.Abs[] pages = new Ui.Abs[4];
    private Ui.PanelV arrProg1, arrProg2, arrProgOsc, arrProgArch;
    private Ui.ProgV arrBarArch, arrBarOsc;
    private Ui.GraphStackV graphStack;
    private volatile boolean arrFileMode = false;   // графики показывают файл массива, а не живой поток CAN
    private String[] arrLiveNotes = new String[0];
    private String[] arrFileNotes = new String[0];
    private Ui.BtnV arrStartBtn;
    private Ui.CheckV arrLockChk;
    // Запись текущих показаний (кнопка Старт/Стоп на МАССИВ): каждые 500 отсчётов - отдельный XLS
    private static final int CUR_CHUNK = 500;
    private final Object recLock = new Object();
    private volatile boolean recOn = false;
    private final List<Object[]> recRows = new ArrayList<Object[]>();
    private long recChunkStart = 0;
    private final Set<String> curFileNames = new HashSet<String>();

    // Каналы Шапки.xls (обозначение и наименование - из этого файла, лист «Лист1»)
    private static final String[] ARR_CH_NAMES = {"G_Period", "Udnew", "Ugen", "Um_", "Iqots", "nU", "Var", "AbsEz",
            "Iq1z", "Iq1", "Idz", "Id", "Iza", "Ia1", "Ib1", "UUd_", "UUq_", "Ed", "UUA_", "tUUA"};
    private static final String[] ARR_CH_DESCS = ArrayCapture.DESCS;
    // Источник живого значения канала: ключ Telemetry.SRC и суффикс кадра левого инвертора (null - живой источник не найден)
    private static final String[] ARR_CH_SRC = {"G_PERIOD", "Udz", "Ugen", null, null, "nU", null, "AbsEz",
            "Iq1z", "Iq1", "Idz", "Id", "Iza", "Ia1", "Ib1", "UUd_", "UUq_", null, null, null};
    private static final int[] ARR_CH_SUFFIX = {0x1000, 0x1000, 0x1000, 0, 0, 0x2000, 0, 0x3000,
            0x2000, 0x4000, 0x3000, 0x4000, 0x6000, 0x5000, 0x5000, 0x4000, 0x3000, 0, 0, 0};

    /** Функция из выпадающего списка инвертора (ComboBoxLV1..6 / ComboBoxRV1..6).
     *  src - ключ Telemetry.SRC (null - живого канала CAN нет), suffix - суффикс кадра, side - инвертор. */
    private static final class ArrExtraCh {
        final int listNo;
        final String name;
        final String desc;
        final String src;
        final int suffix;
        final int side;
        final String unit;

        ArrExtraCh(int listNo, String name, String desc, String src, int suffix, int side, String unit) {
            this.listNo = listNo;
            this.name = name;
            this.desc = desc;
            this.src = src;
            this.suffix = suffix;
            this.side = side;
            this.unit = unit;
        }
    }

    private static final String ARR_LEFT_TAG = "1-й инвертор";
    private static final String ARR_RIGHT_TAG = "2-й инвертор";

    private static String arrSideTag(int side) {
        return side == Telemetry.LEFT ? ARR_LEFT_TAG : ARR_RIGHT_TAG;
    }

    private static String arrLabelDesc(String desc, int side) {
        return desc + " (" + arrSideTag(side) + ")";
    }

    /** Пояснение с единицами измерения (если их ещё нет в тексте). */
    private static String arrDescWithUnit(String desc, String unit) {
        if (unit == null || unit.length() == 0 || desc.indexOf(unit) >= 0) return desc;
        return desc + " (" + unit + ")";
    }

    private static String arrExtraFullDesc(ArrExtraCh ch) {
        return arrDescWithUnit(ch.desc, ch.unit);
    }

    // Списки переменных из форм левого/правого инвертора (ComboBoxLV1..6 / ComboBoxRV1..6).
    // Описания - из документации БелАЗ (5.0 «Параметры СУЭП - Переменные», CHM «Переменные электропривода»,
    // 5.10 «Расшифровка массива данных»). Для Ic1, Ia1.2/Ib1.2/Ic1.2 и Ucr3 в документации точных
    // формулировок нет - они явно помечены как предположительные / не описанные.
    private static final ArrExtraCh[] ARR_EXTRA_LEFT = {
            new ArrExtraCh(1, "G_PERIOD", "Полупериод напряжения 3-й гармоники",
                    "G_PERIOD", 0x1000, Telemetry.LEFT, "об/мин"),
            new ArrExtraCh(2, "Ud2", "Напряжение на шинах звена постоянного тока (В)",
                    "Ud2", 0x4000, Telemetry.LEFT, "В"),
            new ArrExtraCh(3, "Udz", "Задание напряжения на шинах звена постоянного тока (маш. ед.)",
                    "Udz", 0x1000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(4, "Igen", "Ток генератора (А)", "Igen", 0x1000, Telemetry.LEFT, "А"),
            new ArrExtraCh(5, "nU", "Скорость", "nU", 0x2000, Telemetry.LEFT, "км/ч"),
            new ArrExtraCh(6, "AbsEz", "Задание модуля ЭДС", "AbsEz", 0x3000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(7, "Iq1z", "Задание моментообразующего тока", "Iq1z", 0x2000, Telemetry.LEFT, "А"),
            new ArrExtraCh(8, "Iq1", "Моментообразующий ток", "Iq1", 0x4000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(9, "Idz", "Задание намагничивающего тока", "Idz", 0x3000, Telemetry.LEFT, "А"),
            new ArrExtraCh(10, "Id", "Намагничивающий ток", "Id", 0x4000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(11, "Iza", "Задание тока фазы А", "Iza", 0x6000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(12, "Ia1", "Ток фазы А", "Ia1", 0x5000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(13, "Ib1", "Ток фазы B", "Ib1", 0x5000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(14, "Ic1", "Ток фазы C тягового двигателя (предположительно, по аналогии с Ia1 и Ib1)",
                    null, 0, Telemetry.LEFT, "А"),
            new ArrExtraCh(15, "UUd_", "d-составляющяя напряжения статора",
                    "UUd_", 0x4000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(16, "UUq_", "q-составляющяя напряжения статора",
                    "UUq_", 0x3000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(17, "Ia1.2", "Ток фазы A (предположительно; обозначение Ia1.2, в диагностике — Ia2)",
                    null, 0, Telemetry.LEFT, "А"),
            new ArrExtraCh(18, "Ib1.2", "Ток фазы B (предположительно; обозначение Ib1.2, в диагностике — Ib2)",
                    null, 0, Telemetry.LEFT, "А"),
            new ArrExtraCh(19, "Ic1.2", "Ток фазы C (предположительно; обозначение Ic1.2, в диагностике — Ic2)",
                    null, 0, Telemetry.LEFT, "А"),
            new ArrExtraCh(20, "Ui", "Интегральная сумма (маш. ед., для работы регулятора положения)",
                    "Ui", 0x2000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(21, "Ucr3", "Напряжение Ucr3 (маш. ед.; описание в документации не найдено)",
                    "Ucr3", 0x7000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(22, "Uz", "Напряжение задания (маш. ед., для работы регулятора положения)",
                    "Uz", 0x2000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(23, "Psi2", "Потокосцепление ротора (маш. ед.)",
                    "Psi2", 0x3000, Telemetry.LEFT, "маш. ед."),
            new ArrExtraCh(24, "T3", "Развёртка координатного преобразователя (контроль канала измерения скорости, маш. ед.)",
                    "T3", 0x5000, Telemetry.LEFT, "маш. ед."),
    };
    private static final ArrExtraCh[] ARR_EXTRA_RIGHT = {
            new ArrExtraCh(1, "G_PERIOD", "Полупериод напряжения 3-й гармоники",
                    "G_PERIOD", 0x1000, Telemetry.RIGHT, "об/мин"),
            new ArrExtraCh(2, "Ud2", "Напряжение на шинах звена постоянного тока (В)",
                    "Ud2", 0x4000, Telemetry.RIGHT, "В"),
            new ArrExtraCh(3, "Ugen", "Напряжение генератора (выпрямленное)",
                    "Ugen", 0x1000, Telemetry.RIGHT, "В"),
            new ArrExtraCh(4, "Igen", "Ток генератора (А)",
                    null, 0, Telemetry.RIGHT, "А"),
            new ArrExtraCh(5, "nU", "Скорость", "nU", 0x2000, Telemetry.RIGHT, "км/ч"),
            new ArrExtraCh(6, "AbsEz", "Задание модуля ЭДС", "AbsEz", 0x3000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(7, "Iq1z", "Задание моментообразующего тока", "Iq1z", 0x2000, Telemetry.RIGHT, "А"),
            new ArrExtraCh(8, "Iq1", "Моментообразующий ток", "Iq1", 0x4000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(9, "Idz", "Задание намагничивающего тока", "Idz", 0x3000, Telemetry.RIGHT, "А"),
            new ArrExtraCh(10, "Id", "Намагничивающий ток", "Id", 0x4000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(11, "Iza", "Задание тока фазы А", "Iza", 0x6000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(12, "Ia1", "Ток фазы А", "Ia1", 0x5000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(13, "Ib1", "Ток фазы B", "Ib1", 0x5000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(14, "Ic1", "Ток фазы C тягового двигателя (предположительно, по аналогии с Ia1 и Ib1)",
                    null, 0, Telemetry.RIGHT, "А"),
            new ArrExtraCh(15, "UUd_", "d-составляющяя напряжения статора",
                    "UUd_", 0x4000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(16, "UUq_", "q-составляющяя напряжения статора",
                    "UUq_", 0x3000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(17, "Ia1.2", "Ток фазы A (предположительно; обозначение Ia1.2, в диагностике — Ia2)",
                    null, 0, Telemetry.RIGHT, "А"),
            new ArrExtraCh(18, "Ib1.2", "Ток фазы B (предположительно; обозначение Ib1.2, в диагностике — Ib2)",
                    null, 0, Telemetry.RIGHT, "А"),
            new ArrExtraCh(19, "Ic1.2", "Ток фазы C (предположительно; обозначение Ic1.2, в диагностике — Ic2)",
                    null, 0, Telemetry.RIGHT, "А"),
            new ArrExtraCh(20, "Ivg", "Ток возбуждения генератора (маш. ед.)",
                    "Ivg", 0x1000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(21, "Ucr3", "Напряжение Ucr3 (маш. ед.; описание в документации не найдено)",
                    "Ucr3", 0x7000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(22, "URvg", "Выход регулятора возбуждения генератора (маш. ед.; G_Period/2 — открытие, G_Period−100 — закрытие)",
                    "URvg", 0x6000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(23, "Psi2", "Потокосцепление ротора (маш. ед.)",
                    "Psi2", 0x3000, Telemetry.RIGHT, "маш. ед."),
            new ArrExtraCh(24, "T3", "Развёртка координатного преобразователя (контроль канала измерения скорости, маш. ед.)",
                    "T3", 0x5000, Telemetry.RIGHT, "маш. ед."),
    };
    private static final int ARR_LEFT_HDR_ROW = ARR_CH_NAMES.length;
    private static final int ARR_LEFT_FIRST_ROW = ARR_LEFT_HDR_ROW + 1;
    private static final int ARR_RIGHT_HDR_ROW = ARR_LEFT_FIRST_ROW + ARR_EXTRA_LEFT.length;
    private static final int ARR_RIGHT_FIRST_ROW = ARR_RIGHT_HDR_ROW + 1;
    private static final int ARR_TOTAL_ROWS = ARR_RIGHT_FIRST_ROW + ARR_EXTRA_RIGHT.length;
    private Ui.ComboV kabOscCombo;
    private Ui.ProgV kabBarArch, kabBarOsc;
    private Ui.GridV archGrid;
    private Ui.GridV arrArchGrid;
    private Ui.PanelV panel1;
    private int archShownVersion = -1;
    private String[] archOverrideHeads;
    private List<String[]> archOverrideRows;

    private static final class ArchFile {
        final String name;
        final Uri uri;
        final java.io.File file;
        final long size;

        ArchFile(String n, Uri u, java.io.File f, long s) {
            name = n;
            uri = u;
            file = f;
            size = s;
        }
    }
    // Заголовки таблицы «Архив аварий» - как в файле оригинала Лист1.xlsx (лист Customers)
    private static final String[] ARCH_HEADS_DEFAULT = {"Номер", "Источник", "N массива аварии",
            "ДД.ММ.ГГ", "ЧЧ.ММ.СС", "Перечень аварий"};
    private static final int ARCH_SHOW_ROWS = 50;
    // Полная таблица архива на странице КАБИНА: 51 строка (шапка + 50) * 11 px = 561 px, без прокрутки.
    private static final int KAB_TABLE_W = 897;
    private static final int KAB_TABLE_H = 561;
    private volatile String lastSavedOscPath;
    private Ui.ListV arrList;
    private Ui.ComboV arrEditN;
    private Ui.PanelV head;
    private Ui.PanelV dateP;
    private Ui.PanelV clockP;
    private Ui.PanelV status1;
    private Ui.PanelV status2;
    private UsbManager usb;
    private BluetoothAdapter btAdapter;
    private SharedPreferences prefs;

    /** Один кандидат на подключение: либо USB-устройство, либо Bluetooth-устройство. */
    private static final class Candidate {
        final UsbDevice usb;
        final BluetoothDevice bt;
        final String kind;   // pcan / systec / gs / slcan / bt-slcan / bt-elm / bt-auto
        final String label;

        Candidate(UsbDevice u, String k, String l) {
            usb = u; bt = null; kind = k; label = l;
        }

        Candidate(BluetoothDevice b, String k, String l) {
            usb = null; bt = b; kind = k; label = l;
        }
    }

    private final List<Candidate> adapterEntries = new ArrayList<Candidate>();
    private final List<BluetoothDevice> btFound = new ArrayList<BluetoothDevice>();
    private UsbDevice forcedUsb;
    private BluetoothDevice forcedBt;
    private String forcedBtKind = "bt-auto";
    private volatile List<Candidate> candQueue;
    private volatile int candIdx = -1;
    private volatile boolean candAuto = false;
    private volatile Candidate pendingCand;
    private boolean pendingScan = false;
    private boolean pendingShowAdapters = false;
    private boolean autoSuppressed = false;

    private volatile CanLink link;
    private volatile boolean linkIsBus = false;
    private volatile long lastRx = 0;
    private long connectAt = 0;
    // Передача команд разрешена всегда по умолчанию; запретить можно вручную в МЕНЮ.
    private boolean sendAllowed = true;
    private boolean controlsUnlocked = false;
    private int page = P_DRIVE;
    private int prevPage = P_DRIVE;
    private String pendingMode = "Авто";
    private long lastGrid = 0;
    private long rateT = 0;
    private long rateN = 0;
    private int rate = 0;

    // ------------------------------------------------------------------ жизненный цикл

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        AppLog.i("LIFE", "MainActivity.onCreate, intent=" + getIntent());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("monitor", MODE_PRIVATE);
        usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        try {
            btAdapter = BluetoothAdapter.getDefaultAdapter();
        } catch (Exception e) {
            AppLog.e("BT", "BluetoothAdapter недоступен", e);
            btAdapter = null;
        }
        AppLog.i("BT", btAdapter == null ? "Bluetooth отсутствует" : "Bluetooth есть, включён=" + btEnabledSafe());
        try {
            buildUi();
        } catch (Exception e) {
            AppLog.e("UI", "Ошибка построения экрана", e);
            AppLog.flush();
            Toast.makeText(this, "Ошибка построения экрана: " + e, Toast.LENGTH_LONG).show();
            return;
        }
        IntentFilter fl = new IntentFilter(ACTION_USB);
        fl.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        fl.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbRx, fl, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbRx, fl);
        IntentFilter bfl = new IntentFilter(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        bfl.addAction(BluetoothDevice.ACTION_FOUND);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(btRx, bfl, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(btRx, bfl);
        refreshUsbList();
        showPage(P_DRIVE);
        h.postDelayed(tick, 200);
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                tryAutoConnect();
            }
        }, 900);
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AppLog.i("LIFE", "onResume");
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean port = newConfig.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        AppLog.i("LIFE", "ориентация изменена: " + (port ? "вертикальная" : "горизонтальная"));
        if (zf != null) zf.refit();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AppLog.i("LIFE", "onPause");
        AppLog.flush();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        AppLog.i("LIFE", "onNewIntent " + i);
        refreshUsbList();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        AppLog.i("LIFE", "onDestroy, isFinishing=" + isFinishing());
        AppLog.flush();
        h.removeCallbacks(tick);
        try {
            unregisterReceiver(usbRx);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(btRx);
        } catch (Exception ignored) {
        }
        try {
            if (btAdapter != null) btAdapter.cancelDiscovery();
        } catch (Exception ignored) {
        }
        final CanLink l = link;
        link = null;
        if (l != null) io.execute(new Runnable() {
            @Override
            public void run() {
                l.stop();
            }
        });
        // при выходе не теряем незаписанные отсчёты
        if (recOn) {
            List<Object[]> rest;
            long chunkT;
            synchronized (recLock) {
                recOn = false;
                rest = new ArrayList<Object[]>(recRows);
                recRows.clear();
                chunkT = recChunkStart;
            }
            saveCurrentReadingsAsync(rest, chunkT);
        }
        io.shutdown();
    }

    @Override
    public void onBackPressed() {
        AppLog.act("кнопка Назад");
        if (page != prevPage && prevPage != page) {
            showPage(prevPage);
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ построение экрана

    private String readAsset(String n) throws Exception {
        InputStream in = getAssets().open(n);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int k;
        while ((k = in.read(buf)) > 0) o.write(buf, 0, k);
        in.close();
        return o.toString("UTF-8");
    }

    private void buildUi() throws Exception {
        JSONObject forms = new JSONObject(readAsset("forms.json"));
        JSONObject fm = forms.getJSONObject("form");
        JSONObject chrome = forms.getJSONObject("chrome");
        JSONObject pg = forms.getJSONObject("pages");
        fb = new FormBuilder(this);
        dash = new Dash(fb, tel);
        dash.arr = arr;

        win = new Ui.Abs(this);
        win.setBackgroundColor(fm.optInt("bg", 0xFFFFFFE1));

        // панель страниц
        panel1 = new Ui.PanelV(this);
        panel1.bg = fm.optInt("bg", 0xFFFFFFE1);
        panel1.bo = 1;
        panel1.bi = 0;
        panel1.bw = 1;
        win.addView(panel1, new Ui.Abs.LP(8, 24, 915, 633));

        head = (Ui.PanelV) fb.make(chrome.getJSONObject("PanelHead"));
        panel1.addView(head, new Ui.Abs.LP(1, 2, 910, 25));

        String[] keys = {"kab", "drive", "comm"};
        for (int i = 0; i < 3; i++) {
            JSONObject root = pg.getJSONObject(keys[i]);
            pages[i] = fb.buildPage(root);
            int px = root.optInt("x", 9);
            int py = root.optInt("y", 24);
            panel1.addView(pages[i], new Ui.Abs.LP(px, py, 915 - px, 633 - py));
        }
        pages[P_KAB].getLayoutParams().height = KAB_PAGE_H;
        float kScale = 609f / KAB_PAGE_H;
        pages[P_KAB].setPivotX(0f);
        pages[P_KAB].setPivotY(0f);
        pages[P_KAB].setScaleX(kScale);
        pages[P_KAB].setScaleY(kScale);
        pages[P_KAB].requestLayout();
        fixRuntimePanels();
        buildArrPage(panel1);
        buildKabOscPanel();

        // навигация: КАБИНА | ПРИВОД | CAN-СВЯЗЬ (вплотную справа от ПРИВОД) | МАССИВ (справа от СВЯЗИ)
        addNav(chrome.getJSONObject("BitBtnWithColor2"), P_KAB);
        addNav(chrome.getJSONObject("BitBtnWithColor1"), P_DRIVE);
        addNav(chrome.getJSONObject("BitBtnWithColor3"), P_COMM);
        Ui.BtnV arrNav = new Ui.BtnV(this);
        arrNav.bg = Ui.BLACK;
        arrNav.fg = 0xFFFFFFE1;
        arrNav.setFont(11, "MS Sans Serif", true, false);
        arrNav.setText("МАССИВ");
        arrNav.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AppLog.act("кнопка навигации -> МАССИВ");
                showPage(P_ARR);
            }
        });
        win.addView(arrNav, new Ui.Abs.LP(304, 1, 100, 25));
        Ui.BtnV menu = new Ui.BtnV(this);
        menu.bg = Ui.BLACK;
        menu.fg = 0xFFFFFFE1;
        menu.setText("МЕНЮ");
        menu.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AppLog.act("нажатие: МЕНЮ");
                showMenu();
            }
        });
        win.addView(menu, new Ui.Abs.LP(604, 1, 100, 25));

        JSONObject dn = chrome.getJSONObject("DatePanel");
        dateP = (Ui.PanelV) fb.make(dn);
        win.addView(dateP, new Ui.Abs.LP(724, 1, 98, 25));
        clockP = new Ui.PanelV(this);
        clockP.bg = dateP.bg;
        clockP.fg = dateP.fg;
        clockP.bi = dateP.bi;
        clockP.bo = dateP.bo;
        clockP.bw = dateP.bw;
        clockP.setFont(dn.optInt("fs", 13), dn.optString("ff"), true, false);
        win.addView(clockP, new Ui.Abs.LP(822, 1, 98, 25));

        status1 = statusPanel(350);
        status2 = statusPanel(180);
        win.addView(status1, new Ui.Abs.LP(0, 659, 350, 23));
        win.addView(status2, new Ui.Abs.LP(350, 659, 180, 23));

        zf = new ZoomFrame(this, win, DW, DH);
        setContentView(zf);
        wire();
    }

    private Ui.PanelV statusPanel(int w) {
        Ui.PanelV p = new Ui.PanelV(this);
        p.bg = 0xFFF0F0F0;
        p.fg = 0xFFFF0000;
        p.bo = 2;
        p.bi = 0;
        p.bw = 1;
        p.al = 0;
        p.setFont(12, "Courier New", true, false);
        return p;
    }

    private void addNav(JSONObject n, final int target) throws Exception {
        Ui.BtnV b = (Ui.BtnV) fb.make(n);
        b.setEnabled(true);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AppLog.act("кнопка навигации -> " + target);
                showPage(target);
            }
        });
        win.addView(b, new Ui.Abs.LP(n.optInt("x"), n.optInt("y"), n.optInt("w"), n.optInt("h")));
    }

    /** Панели, которые в исходной программе создаются кодом, а в форме отсутствуют. */
    private void fixRuntimePanels() {
        fb.clonePanel("PanelKM1St_L", "PanelKM1St_R", 144, 447);
        fb.clonePanel("PanelQF3St_L", "PanelQF3St_R", 144, 472);
        fb.clonePanel("PanelQF4St_L", "PanelQF4St_R", 144, 497);
        fb.clonePanel("PanelGr_R", "PanelGr_L", 384, 522);
        fb.clonePanel("PanelDoor_R", "PanelDoor_L", 384, 547);
    }

    // ------------------------------------------------------------------ страница МАССИВ (программная, вне forms.json)

    private Ui.BtnV arrButton(Ui.Abs parent, String text, int x, int y, int w, int h, View.OnClickListener l) {
        Ui.BtnV b = new Ui.BtnV(this);
        b.bg = Ui.BLACK;
        b.fg = 0xFFFFFF00;
        b.setFont(text.length() > 16 ? 10 : 12, "MS Sans Serif", true, false);
        b.setText(text);
        b.setOnClickListener(l);
        parent.addView(b, new Ui.Abs.LP(x, y, w, h));
        return b;
    }

    private Ui.PanelV arrPanel(Ui.Abs parent, String text, int x, int y, int w, int h, int fs, boolean left) {
        Ui.PanelV p = new Ui.PanelV(this);
        p.bg = 0xFFFFFFE1;
        p.fg = Ui.BLACK;
        p.al = left ? 0 : 2;
        p.bo = 0;
        p.bi = 0;
        p.setFont(fs, "MS Sans Serif", true, false);
        p.setText(text);
        parent.addView(p, new Ui.Abs.LP(x, y, w, h));
        return p;
    }

    private void buildArrPage(Ui.PanelV panel1) {
        Ui.PanelV root = new Ui.PanelV(this);
        root.bg = 0xFFFFFFE1;
        root.bo = 1;
        root.bw = 1;
        // Поля графиков выдвинуты влево почти к краю экрана (отступ 3 мм), поэтому
        // контейнер графиков шире самой страницы и может выходить за её левую границу.
        root.setClipChildren(false);
        pages[P_ARR] = root;
        panel1.addView(root, new Ui.Abs.LP(9, 24, 906, 609));

        // На странице МАССИВ оставлено только: запрос осциллограммы и живые графики
        arrEditN = new Ui.ComboV(this);
        java.util.List<String> arrNums = new ArrayList<String>();
        for (int i = 1; i <= 6; i++) arrNums.add(String.format(Locale.US, "%02d", i));
        arrEditN.setItems(arrNums);
        arrEditN.setText("01");
        arrEditN.tp = Ui.textPaint(12, "MS Sans Serif", true, false);
        arrEditN.cb = new Ui.ComboCb() {
            @Override public void changed(Ui.ComboV cv) {
                AppLog.act("МАССИВ: N осциллограммы = " + cv.getText());
            }
        };
        // Компактные элементы управления - все в левом верхнем углу страницы
        root.addView(arrEditN, new Ui.Abs.LP(8, 6, 46, 26));
        arrButton(root, "Скачать массив", 58, 6, 118, 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                int n = parseInt(arrEditN.getText().toString(), 0);
                requestOscillogram(n, "МАССИВ");
            }
        });
        arrButton(root, "Сохранить осциллограмму", 180, 6, 166, 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveOscillogramExplicit();
            }
        });
        arrButton(root, "Открыть массив", 350, 6, 116, 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                showArrayFilePicker();
            }
        });
        arrStartBtn = arrButton(root, "Старт", 470, 6, 86, 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (recOn) stopCurrentReadings(); else startCurrentReadings();
            }
        });
        arrStartBtn.setBg(Ui.BLACK);
        arrStartBtn.fg = 0xFFFFFF00;
        arrButton(root, "Открыть архив CSV", 560, 6, 134, 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                showArchiveCsvPicker();
            }
        });
        // Флажок «Фиксация вертикальной линии» - рядом со строкой состояния (сразу справа от неё)
        arrLockChk = new Ui.CheckV(this);
        arrLockChk.text = "Фиксация вертикальной линии";
        arrLockChk.tp = Ui.textPaint(11, "MS Sans Serif", false, false);
        arrLockChk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                arrLockChk.setChecked(!arrLockChk.checked);
                if (graphStack != null) graphStack.setLockCursor(arrLockChk.checked);
                AppLog.act("МАССИВ: фиксация вертикальной линии = " + (arrLockChk.checked ? "вкл" : "выкл"));
            }
        });
        root.addView(arrLockChk, new Ui.Abs.LP(232, 34, 260, 18));
        arrBarOsc = new Ui.ProgV(this);
        arrBarOsc.tp = Ui.textPaint(10, "MS Sans Serif", false, false);
        // строка состояния (прогресс-бар) - вдвое короче
        root.addView(arrBarOsc, new Ui.Abs.LP(8, 36, 215, 14));

        // Живые графики каналов Шапки - друг под другом, ниже компактной строки состояния;
        // под ними - сгруппированные по инверторам остальные функции из выпадающих списков.
        graphStack = new Ui.GraphStackV(this);
        String[] glabels = new String[ARR_TOTAL_ROWS];
        boolean[] gheaders = new boolean[ARR_TOTAL_ROWS];
        arrLiveNotes = new String[ARR_TOTAL_ROWS];
        arrFileNotes = new String[ARR_TOTAL_ROWS];
        for (int i = 0; i < ARR_CH_NAMES.length; i++) {
            // У первых 20 графиков не дублируем принадлежность инвертору в описании.
            glabels[i] = String.format(Locale.US, "%02d %s\n%s", i + 1, ARR_CH_NAMES[i],
                    ARR_CH_DESCS[i]);
            if (ARR_CH_SRC[i] == null) arrLiveNotes[i] = "нет канала в CAN (есть только в файле массива)";
        }
        gheaders[ARR_LEFT_HDR_ROW] = true;
        glabels[ARR_LEFT_HDR_ROW] = "Левый инвертор (1-й инвертор) — все 24 переменные списка";
        for (int k = 0; k < ARR_EXTRA_LEFT.length; k++) {
            int row = ARR_LEFT_FIRST_ROW + k;
            ArrExtraCh ch = ARR_EXTRA_LEFT[k];
            glabels[row] = String.format(Locale.US, "%02d %s\n%s", ch.listNo, ch.name,
                    arrLabelDesc(arrExtraFullDesc(ch), ch.side));
            if (ch.src == null) {
                arrLiveNotes[row] = "нет канала в CAN (функция есть только в списке инвертора)";
                arrFileNotes[row] = "нет канала в CAN и нет данных в файле массива";
            } else {
                arrFileNotes[row] = "нет данных в файле массива для этой переменной";
            }
        }
        gheaders[ARR_RIGHT_HDR_ROW] = true;
        glabels[ARR_RIGHT_HDR_ROW] = "Правый инвертор (2-й инвертор) — все 24 переменные списка";
        for (int k = 0; k < ARR_EXTRA_RIGHT.length; k++) {
            int row = ARR_RIGHT_FIRST_ROW + k;
            ArrExtraCh ch = ARR_EXTRA_RIGHT[k];
            glabels[row] = String.format(Locale.US, "%02d %s\n%s", ch.listNo, ch.name,
                    arrLabelDesc(arrExtraFullDesc(ch), ch.side));
            if (ch.src == null) {
                arrLiveNotes[row] = "нет канала в CAN (функция есть только в списке инвертора)";
                arrFileNotes[row] = "нет канала в CAN и нет данных в файле массива";
            } else {
                arrFileNotes[row] = "нет данных в файле массива для этой переменной";
            }
        }
        graphStack.setLabels(glabels, gheaders);
        graphStack.setEmptyNotes(arrLiveNotes);
        // Сдвигаем контейнер графиков влево к краю экрана; точный отступ поля 3 мм
        // от края экрана вычисляется в GraphStackV с учётом масштаба формы.
        root.addView(graphStack, new Ui.Abs.LP(-8, 55, 904, 549));

        // При сохранении массива дописываем вправо столбцы со всеми переменными обоих инверторов.
        arr.setExtraProvider(new ArrayCapture.ExtraProvider() {
            @Override public List<ArrayCapture.ExtraColumn> arrayExtraColumns() {
                return buildArrExtraColumns();
            }
        });

        // Вертикальный свайп по свободным областям страницы (вне полей графиков и кнопок)
        // тоже прокручивает список графиков.
        root.setOnTouchListener(new View.OnTouchListener() {
            float lastY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    lastY = e.getY();
                    return true;
                } else if (a == MotionEvent.ACTION_MOVE) {
                    if (graphStack != null) graphStack.scrollByPx(e.getY() - lastY);
                    lastY = e.getY();
                    return true;
                }
                return true;
            }
        });
    }

    /** Дополнительные столбцы единого листа массива: все 24 переменные левого инвертора,
     *  затем все 24 переменные правого. В файле идут вправо после 20 основных переменных. */
    private List<ArrayCapture.ExtraColumn> buildArrExtraColumns() {
        Ui.GraphStackV g = graphStack;
        List<List<Double>> snap = g == null ? null : g.snapshotData();
        List<ArrayCapture.ExtraColumn> out = new ArrayList<ArrayCapture.ExtraColumn>();
        appendArrExtraColumns(out, ARR_EXTRA_LEFT, ARR_LEFT_FIRST_ROW, snap);
        appendArrExtraColumns(out, ARR_EXTRA_RIGHT, ARR_RIGHT_FIRST_ROW, snap);
        return out;
    }

    private static void appendArrExtraColumns(List<ArrayCapture.ExtraColumn> out, ArrExtraCh[] list,
                                              int firstRow, List<List<Double>> snap) {
        for (int k = 0; k < list.length; k++) {
            ArrExtraCh ch = list[k];
            List<Double> s = (snap != null && firstRow + k < snap.size()) ? snap.get(firstRow + k) : null;
            out.add(new ArrayCapture.ExtraColumn(ch.name,
                    arrLabelDesc(arrExtraFullDesc(ch), ch.side), s));
        }
    }

    /** Показать в графиках МАССИВ данные из открытого файла: верхние 20 каналов и, если есть,
     *  сохранённые листы обоих инверторов (сопоставление по обозначению переменной). */
    private void showArrFileData(double[][] matrix, ArrayFile.Extra extra) {
        if (graphStack == null) return;
        graphStack.setEmptyNotes(arrFileNotes);
        graphStack.setMatrix(matrix);
        if (extra != null) {
            showArrFileSide(extra.left, ARR_EXTRA_LEFT, ARR_LEFT_FIRST_ROW);
            showArrFileSide(extra.right, ARR_EXTRA_RIGHT, ARR_RIGHT_FIRST_ROW);
        }
    }

    private void showArrFileSide(Map<String, List<Double>> map, ArrExtraCh[] list, int firstRow) {
        if (map == null || map.isEmpty()) return;
        for (int k = 0; k < list.length; k++) {
            List<Double> vals = ArrayFile.findSeries(map, list[k].name);
            if (vals != null) graphStack.setRowSeries(firstRow + k, vals);
        }
    }

    // ------------------------------------------------------------------ Старт/Стоп: графики и запись текущих показаний

    private void setStartButton(boolean active) {
        if (arrStartBtn == null) return;
        arrStartBtn.setText(active ? "Стоп" : "Старт");
        arrStartBtn.fg = active ? Ui.WHITE : 0xFFFFFF00;
        arrStartBtn.setBg(active ? Dash.GREEN : Ui.BLACK);
        arrStartBtn.invalidate();
    }

    private void startCurrentReadings() {
        long now = System.currentTimeMillis();
        synchronized (recLock) {
            recOn = true;
            recRows.clear();
            recChunkStart = now;
        }
        arrFileMode = false;
        if (graphStack != null) {
            graphStack.setEmptyNotes(arrLiveNotes);
            graphStack.clear();
        }
        setStartButton(true);
        AppLog.act("МАССИВ: Старт - запись текущих показаний начата; графики строятся по текущим данным CAN");
        arrLog("Старт: запись текущих показаний (файл каждые " + CUR_CHUNK + " отсчётов), графики - по текущим данным CAN");
    }

    private void stopCurrentReadings() {
        List<Object[]> rest;
        long chunkT;
        synchronized (recLock) {
            if (!recOn) return;
            recOn = false;
            rest = new ArrayList<Object[]>(recRows);
            recRows.clear();
            chunkT = recChunkStart;
        }
        setStartButton(false);
        AppLog.act("МАССИВ: Стоп - запись текущих показаний остановлена, несохранённых отсчётов: " + rest.size());
        if (!rest.isEmpty()) {
            arrLog("Стоп: сохраняю оставшиеся " + rest.size() + " отсчётов");
            saveCurrentReadingsAsync(rest, chunkT);
        } else {
            arrLog("Стоп: незаписанных отсчётов нет");
        }
    }

    /** Один отсчёт = снимок всех 20 текущих показаний (по циклу кадров левого инвертора, 000x1000). */
    private void recordCurrent(long t) {
        List<Object[]> chunk = null;
        long chunkT = 0;
        synchronized (recLock) {
            if (!recOn) return;
            Object[] row = new Object[CurrentReadings.CHANNELS + 1];
            row[0] = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date(t));
            for (int i = 0; i < ARR_CH_SRC.length; i++) {
                Double v = arrChannelValue(i);
                if (v == null) row[i + 1] = "";
                else row[i + 1] = Math.rint(v.doubleValue() * 1000.0) / 1000.0;
            }
            recRows.add(row);
            if (recRows.size() >= CUR_CHUNK) {
                chunk = new ArrayList<Object[]>(recRows);
                recRows.clear();
                chunkT = recChunkStart;
                recChunkStart = t;
            }
        }
        if (chunk != null) saveCurrentReadingsAsync(chunk, chunkT);
    }

    private String currentFileName(long chunkStart) {
        String base = "Текущие показания - "
                + new SimpleDateFormat("dd.MM.yyyy - HH-mm-ss", Locale.US).format(new Date(chunkStart));
        String nm = base + ".xls";
        int k = 2;
        while (!curFileNames.add(nm)) nm = base + " (" + (k++) + ").xls";
        return nm;
    }

    private void saveCurrentReadingsAsync(final List<Object[]> rows, final long chunkStart) {
        if (rows == null || rows.isEmpty()) return;
        final String name;
        synchronized (recLock) {
            name = currentFileName(chunkStart);
        }
        final int n = rows.size();
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] data = CurrentReadings.xls(rows);
                    String p = Files.saveDownload(MainActivity.this, name, data);
                    AppLog.i("FILE", "сохранение текущих показаний " + name + " (" + n + " отсчётов, "
                            + data.length + " байт): " + (p == null ? "ОШИБКА" : p));
                    logMsg(p == null ? "Не удалось сохранить " + name : "Сохранено: " + p);
                    arrLog(p == null ? "Не удалось сохранить " + name : "Сохранено: " + p);
                    if (p != null) toast("Сохранено: " + p);
                } catch (Exception e) {
                    AppLog.e("FILE", "Ошибка сохранения текущих показаний " + name, e);
                    logMsg("Ошибка сохранения " + name + ": " + e.getMessage());
                }
            }
        });
    }

    // ------------------------------------------------------------------ запрос осциллограммы / архива (общие для КАБИНА и МАССИВ)

    private void requestArchive(String from) {
        AppLog.act(from + ": Скачать архив аварий");
        send(Cmd.fixed("ArrAx"));
        arrLog("Запрос архива аварий отправлен. Скачивание идёт ~20 с, экран не трогать. "
                + "Архив будет сохранён в XLS в Загрузки/Monitor.");
    }

    private void requestOscillogram(int n, String from) {
        AppLog.act(from + ": запрос осциллограммы (Ввод запроса) N=" + n);
        if (n < 1 || n > 6) {
            toast("Номер осциллограммы должен быть от 1 до 6");
            return;
        }
        arr.setOscillogramNumber(n);
        send(Cmd.oscillogram(n));
        arrLog("Запрос осциллограммы N" + n + " отправлен. Приём осциллограммы идёт ~30 с, экран не трогать. "
                + "Результат будет сохранён в XLS в Загрузки/Monitor.");
    }

    private void saveOscillogramExplicit() {
        AppLog.act("Сохранить осциллограмму");
        if (arr.isComplete(0x0110)) {
            arrLog("Сохраняю принятую осциллограмму в XLS в Загрузки/Monitor...");
            saveOuts(arr.flushComplete());
        } else if (arr.active(0x0110)) {
            int pct = arr.percent(0x0110);
            String s = "Осциллограмма принята не полностью (" + pct + "%): неполная пачка не сохраняется";
            toast(s);
            arrLog(s);
        } else if (lastSavedOscPath != null) {
            String s = "Осциллограмма уже сохранена: " + lastSavedOscPath;
            toast(s);
            arrLog(s);
        } else {
            toast("Нет принятой осциллограммы: сначала кнопка «Ввод запроса»");
            arrLog("Нет принятой осциллограммы для сохранения");
        }
    }

    private void showArchiveDialog() {
        byte[] buf = arr.lastArchiveBuf();
        if (buf == null) {
            toast("Архив аварий ещё не принят: сначала «Скачать архив аварий»");
            arrLog("Просмотр архива: принятого архива нет");
            return;
        }
        java.util.List<Object[]> rows = ArrayCapture.archiveRows(buf);
        StringBuilder sb = new StringBuilder();
        for (Object[] row : rows) {
            for (int i = 0; i < row.length; i++) {
                if (i > 0) sb.append(" | ");
                sb.append(row[i] == null ? "" : row[i].toString());
            }
            sb.append("\n");
        }
        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextSize(11);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextColor(Color.BLACK);
        tv.setBackgroundColor(Color.WHITE);
        tv.setPadding(12, 12, 12, 12);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle("Архив аварий на Мониторе" + (arr.lastArchiveBase() == null ? "" : " (" + arr.lastArchiveBase() + ")"))
                .setView(sv)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Сохранить в Excel (XLS)", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        saveArchiveToExcelFile();
                    }
                })
                .show();
    }

    private void saveArchiveToExcel() {
        if (arr.lastArchiveBuf() == null) {
            toast("Архив аварий ещё не принят: сначала «Скачать архив аварий»");
            arrLog("Сохранение архива в Excel: принятого архива нет");
            return;
        }
        showArchiveDialog();
        saveArchiveToExcelFile();
    }

    private void saveArchiveToExcelFile() {
        final byte[] buf = arr.lastArchiveBuf();
        if (buf == null) {
            toast("Архив аварий ещё не принят: сначала «Скачать архив аварий»");
            return;
        }
        AppLog.act("Просмотр и сохранение архива аварий в Excel");
        final byte[] xls = ArrayCapture.archiveXls(buf);
        final String name = ArrayCapture.alarmArchiveName(System.currentTimeMillis());
        io.execute(new Runnable() {
            @Override public void run() {
                String p = Files.saveDownload(MainActivity.this, name, xls);
                AppLog.i("FILE", "сохранение архива в Excel " + name + " (" + xls.length + " байт): " + (p == null ? "ОШИБКА" : p));
                logMsg(p == null ? "Не удалось сохранить архив в Excel" : "Архив аварий в Excel: " + p);
                arrLog(p == null ? "Не удалось сохранить архив в Excel" : "Архив аварий в Excel: " + p);
                if (p != null) toast("Архив аварий сохранён в Excel: " + p);
            }
        });
    }

    // ------------------------------------------------------------------ панель КАБИНА по снимку экрана исходной программы

    private Ui.PanelV kabText(Ui.Abs parent, String text, int x, int y, int w, int h, int fs, int fg, int bg, int al) {
        Ui.PanelV p = new Ui.PanelV(this);
        p.bg = bg;
        p.fg = fg;
        p.al = al;
        p.bo = 0;
        p.bi = 0;
        p.setFont(fs, "MS Sans Serif", true, false);
        p.setText(text);
        parent.addView(p, new Ui.Abs.LP(x, y, w, h));
        return p;
    }

    private Ui.BtnV kabButton(Ui.Abs parent, String text, int x, int y, int w, int h, View.OnClickListener l) {
        Ui.BtnV b = new Ui.BtnV(this);
        b.bg = Ui.BLACK;
        b.fg = 0xFFFFFF00;
        b.setFont(11, "MS Sans Serif", true, false);
        b.setText(text);
        b.setOnClickListener(l);
        parent.addView(b, new Ui.Abs.LP(x, y, w, h));
        return b;
    }

    private void buildKabOscPanel() {
        View p46 = v("Panel46");
        if (p46 != null) p46.setVisibility(View.GONE);
        View p3 = v("Panel3");
        if (p3 != null) p3.setVisibility(View.GONE);
        Ui.Abs page = pages[P_KAB];
        if (page == null) return;
        Ui.PanelV root = new Ui.PanelV(this);
        root.bg = Ui.FACE;
        root.bo = 1;
        root.bw = 1;
        root.bi = 0;
        page.addView(root, new Ui.Abs.LP(2, 337, 897, 193));

        Ui.PanelV title = kabText(root, "Запрос на выдачу осциллограммы аварии N и архива аварий",
                5, 4, 887, 22, 12, 0xFFFFFFE1, 0xFF444444, 2);
        title.bo = 1;
        title.bw = 2;
        title.bi = 2;
        kabText(root, "Прежде чем скачивать архив аварий,\n"
                        + "убедитесь, что экран (контроллер кабины) находится в главном окне!!!",
                10, 32, 400, 40, 11, 0xFFFF0000, Ui.FACE, 0);
        kabText(root, "Введите N осциллограммы (от 1 до 6)\n"
                        + "N осциллограммы выбирается в окне просмотра архива аварий",
                430, 32, 455, 40, 11, Ui.BLACK, Ui.FACE, 2);

        kabButton(root, "Скачать архив аварий", 8, 78, 150, 34, new View.OnClickListener() {
            @Override public void onClick(View x) {
                requestArchive("КАБИНА");
            }
        });
        kabButton(root, "Открыть архив аварий", 168, 78, 250, 34, new View.OnClickListener() {
            @Override public void onClick(View x) {
                openArchiveTable("КАБИНА");
            }
        });
        kabOscCombo = new Ui.ComboV(this);
        java.util.List<String> nums = new ArrayList<String>();
        for (int i = 1; i <= 6; i++) nums.add(String.format(Locale.US, "%02d", i));
        kabOscCombo.setItems(nums);
        kabOscCombo.setText("01");
        kabOscCombo.tp = Ui.textPaint(13, "MS Sans Serif", true, false);
        root.addView(kabOscCombo, new Ui.Abs.LP(428, 78, 55, 34));
        kabButton(root, "Ввод запроса", 493, 78, 140, 34, new View.OnClickListener() {
            @Override public void onClick(View x) {
                requestOscillogram(parseInt(kabOscCombo.getText(), 0), "КАБИНА");
            }
        });
        kabButton(root, "Сохранить осциллограмму", 643, 78, 242, 34, new View.OnClickListener() {
            @Override public void onClick(View x) {
                saveOscillogramExplicit();
            }
        });

        kabBarArch = new Ui.ProgV(this);
        root.addView(kabBarArch, new Ui.Abs.LP(8, 120, 410, 24));
        kabBarOsc = new Ui.ProgV(this);
        root.addView(kabBarOsc, new Ui.Abs.LP(428, 122, 457, 24));

        kabText(root, "После скачивания осциллограммы перейдите в окно \"ГРАФИКИ\"\n"
                        + "для просмотра осциллограммы на графике либо сохранить в Excel",
                430, 154, 455, 34, 11, Ui.BLACK, Ui.FACE, 2);
        kabText(root, "Во время скачивания массивов экран НЕ ТРОГАТЬ!!!",
                10, 172, 875, 18, 11, 0xFFFF0000, Ui.FACE, 2);

        // Полная таблица «Архив аварий» под панелью КАБИНА: 50 строк и все столбцы видны
        // сразу, без прокрутки. Высота окна КАБИНА увеличена, поэтому видны и панель, и таблица.
        archGrid = new Ui.GridV(this);
        archGrid.heads = ARCH_HEADS_DEFAULT;
        page.addView(archGrid, new Ui.Abs.LP(2, 532, KAB_TABLE_W, KAB_TABLE_H));
        refreshArchTable();
    }


    /** Уместить таблицу архива целиком в отведённую область: 51 строка по высоте, столбцы по ширине. */
    private static void configureArchiveGrid(Ui.GridV g, List<String[]> show) {
        g.stick = false;
        g.heads = ARCH_HEADS_DEFAULT;
        g.rh = KAB_TABLE_H / (ARCH_SHOW_ROWS + 1);
        float fs = 8.0f;
        while (true) {
            g.tp = Ui.textPaint(fs, "MS Sans Serif", false, false);
            g.setRowsAuto(show);
            if (g.totalColsWidth() <= KAB_TABLE_W || fs <= 5.0f) break;
            fs -= 0.25f;
        }
        int extra = KAB_TABLE_W - g.totalColsWidth();
        if (extra > 0 && g.cols.length > 0) g.cols[g.cols.length - 1] += extra;
        g.off = 0;
        g.hOff = 0;
        g.invalidate();
    }

    /** Показать в таблицах архива (КАБИНА и МАССИВ) 50 строк: данные последнего/открытого архива, остальные - пустые. */
    private void refreshArchTable() {
        String[] srcHeads = archOverrideHeads != null ? archOverrideHeads : arr.lastArchiveHeads();
        List<String[]> srcRows = archOverrideHeads != null ? archOverrideRows : arr.lastArchiveRows();
        List<String[]> show = buildArchiveShowRows(srcHeads, srcRows);
        if (archGrid != null) configureArchiveGrid(archGrid, show);
        if (arrArchGrid != null) {
            arrArchGrid.stick = false;
            arrArchGrid.heads = ARCH_HEADS_DEFAULT;
            arrArchGrid.setRowsAuto(show);
            arrArchGrid.off = 0;
            arrArchGrid.invalidate();
        }
    }

    private static String cellAt(String[] row, int idx) {
        if (row == null || idx < 0 || idx >= row.length || row[idx] == null) return "";
        return flatCell(row[idx]);
    }

    private static int findHead(String[] heads, String... variants) {
        if (heads == null) return -1;
        for (int i = 0; i < heads.length; i++) {
            if (heads[i] == null) continue;
            String h = heads[i].trim().toLowerCase(Locale.US);
            for (String v : variants) {
                if (h.equals(v) || h.contains(v)) return i;
            }
        }
        return -1;
    }

    /**
     * Строки для таблицы «Архив аварий» в формате Лист1.xlsx: Номер, Источник, N массива аварии,
     * ДД.ММ.ГГ, ЧЧ.ММ.СС, Перечень аварий. Всегда ровно 50 строк (недостающие - пустые).
     * «Перечень аварий» берётся из CSV/XLS как есть либо расшифровывается из FaultCode1..5.
     */
    private static List<String[]> buildArchiveShowRows(String[] heads, List<String[]> rows) {
        int iNum = findHead(heads, "номер");
        int iSrc = findHead(heads, "источник");
        int iArr = findHead(heads, "n массива", "массива аварии");
        int iDate = findHead(heads, "дд.мм.гг", "дд.мм");
        int iTime = findHead(heads, "чч.мм.сс", "чч.мм");
        int iList = findHead(heads, "перечень аварий");
        if (iNum < 0) iNum = 0;
        if (iSrc < 0) iSrc = 1;
        if (iArr < 0) iArr = 2;
        if (iDate < 0) iDate = 3;
        if (iTime < 0) iTime = 4;
        int[] codeIdx = new int[5];
        int nCodes = 0;
        if (iList < 0 && heads != null) {
            for (int k = 1; k <= 5; k++) {
                int ci = findHead(heads, "faultcode" + k);
                if (ci >= 0) codeIdx[nCodes++] = ci;
            }
        }
        List<String[]> out = new ArrayList<String[]>(ARCH_SHOW_ROWS);
        if (rows != null) {
            for (int r = 0; r < rows.size() && out.size() < ARCH_SHOW_ROWS; r++) {
                String[] row = rows.get(r);
                if (row == null) continue;
                String[] o = new String[ARCH_HEADS_DEFAULT.length];
                o[0] = cellAt(row, iNum);
                o[1] = cellAt(row, iSrc);
                o[2] = cellAt(row, iArr);
                o[3] = cellAt(row, iDate);
                o[4] = cellAt(row, iTime);
                if (iList >= 0) {
                    o[5] = cellAt(row, iList);
                } else if (nCodes > 0) {
                    String[] codes = new String[nCodes];
                    for (int k = 0; k < nCodes; k++) codes[k] = cellAt(row, codeIdx[k]);
                    o[5] = decodeAlarmList(o[1], codes);
                } else {
                    o[5] = "";
                }
                out.add(o);
            }
        }
        while (out.size() < ARCH_SHOW_ROWS) {
            out.add(new String[]{"", "", "", "", "", ""});
        }
        return out;
    }

    private static int hexWord(String s) {
        if (s == null) return 0;
        s = s.trim();
        if (s.length() == 0) return 0;
        try {
            return Integer.parseInt(s, 16) & 0xFFFF;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void addAlarmLine(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append(" / ");
        sb.append(s);
    }

    private static String[] decodeFault2(int w) {
        switch (w) {
            case 0x2133:
                return new String[]{"2:Отказ A26 И", "2:Отказ A25 И", "2:Отказ A24 И", "2:Отказ A23 И", "2:Отказ A22 И", "2:Отказ A29 Ч"};
            case 0x2131:
                return new String[]{"2:Отказ A26 И", "2:Отказ A24 И", "2:Отказ A23 И", "2:Отказ A22 И", "2:Отказ A29 Ч"};
            case 0x0020:
                return new String[]{"2:Отказ A23 И"};
            case 0x3333:
                return new String[]{"2:Отказ A6 И", "2:Отказ A5 И", "2:Отказ A4 И", "2:Отказ A3 И", "2:Отказ A2 И",
                        "2:Отказ A1 И", "2:Отказ A7, А8 Ч", "2:Отказ A9, А10 Ч"};
            default:
                return null;
        }
    }

    /**
     * «Перечень аварий» из кодов архива (как в Лист1.xlsx, снято с 0120 и Лист1.xlsx 24.12):
     * СКТ - 8 строк датчиков; КК - пусто; инверторы - биты FaultCode1 и известные слова FaultCode2;
     * нераспознанные коды показываются как FaultCodeN=XXXX.
     */
    private static String decodeAlarmList(String source, String[] codes) {
        String src = source == null ? "" : source.trim();
        if (src.equals("СКТ")) {
            return "Обр.датч.статора M2 / Обр.датч.стат.генер / Обр.датч.статора M1 / Обр.датч.подш.генер / "
                    + "Обр.датч.2подш.M2 / Обр.датч.1подш.M2 / Обр.датч.2подш.M1 / Обр.датч.1подш.M1";
        }
        if (src.equals("КК") || codes == null || codes.length == 0) return "";
        int fc1 = hexWord(codes[0]);
        int fc2 = codes.length > 1 ? hexWord(codes[1]) : 0;
        if (fc1 == 0 && fc2 == 0) return "";
        StringBuilder sb = new StringBuilder();
        int[][] bits = {
                {0x0004, 0}, {0x0008, 1}, {0x0020, 2}, {0x0040, 3}, {0x0080, 4}, {0x8000, 5}
        };
        String[] labels = {
                "1:Нет возбужд генер", "1:Превышен ток ген.", "1:Превышен тока B",
                "1:Превышен тока C", "1:Превышен напряжен", "1:ОТКЛИК ДРАЙВЕРОВ"
        };
        int known = 0;
        for (int[] b : bits) {
            known |= b[0];
            if ((fc1 & b[0]) != 0) addAlarmLine(sb, labels[b[1]]);
        }
        if ((fc1 & ~known) != 0) addAlarmLine(sb, String.format(Locale.US, "FaultCode1=%04X", fc1));
        if (fc2 != 0) {
            String[] lines = decodeFault2(fc2);
            if (lines != null) {
                for (String l : lines) addAlarmLine(sb, l);
            } else {
                addAlarmLine(sb, String.format(Locale.US, "FaultCode2=%04X", fc2));
            }
        }
        return sb.toString();
    }

    /** Кнопка «Открыть архив аварий»: выбор файла архива из папки Download/Monitor. */
    private void openArchiveTable(String from) {
        AppLog.act(from + ": Открыть архив аварий - выбор файла из папки Monitor");
        final List<ArchFile> files = listArchiveFiles();
        if (files.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("Файлы архива не найдены")
                    .setMessage("В папке Download/Monitor нет файлов архива аварий («Архив аварий - ...xls»).\n"
                            + "Скачайте архив кнопкой «Скачать архив аварий» - он сохранится автоматически "
                            + "и появится здесь, или выберите файл через проводник.")
                    .setNeutralButton("Выбрать через проводник…", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            launchArchiveSaf();
                        }
                    })
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        String[] labels = new String[files.size()];
        for (int i = 0; i < labels.length; i++) {
            ArchFile f = files.get(i);
            labels[i] = f.size > 0 ? f.name + " (" + (f.size / 1024) + " КБ)" : f.name;
        }
        new AlertDialog.Builder(this)
                .setTitle("Архив аварий (Download/Monitor)")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        loadArchiveFile(files.get(w));
                    }
                })
                .setNeutralButton("Выбрать через проводник…", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        launchArchiveSaf();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void launchArchiveSaf() {
        AppLog.act("выбор файла архива через проводник (SAF)");
        Intent in = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        in.addCategory(Intent.CATEGORY_OPENABLE);
        in.setType("*/*");
        try {
            startActivityForResult(in, REQ_ARCH);
        } catch (Exception e) {
            AppLog.e("FILE", "Не удалось открыть проводник файлов", e);
            toast("Не удалось открыть выбор файла: " + e.getMessage());
        }
    }

    /** Файлы архивов аварий из папки Download/Monitor (свои файлы через MediaStore, иначе - по папке). */
    private List<ArchFile> listMonitorFiles() {
        List<ArchFile> all = new ArrayList<ArchFile>();
        if (Build.VERSION.SDK_INT >= 29) {
            Cursor c = null;
            try {
                c = getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                                MediaStore.MediaColumns.SIZE},
                        MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                        new String[]{"Download/Monitor/%"},
                        MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
                if (c != null) {
                    while (c.moveToNext()) {
                        String nm = c.getString(1);
                        if (nm == null || !(nm.toLowerCase(Locale.US).endsWith(".xls") || nm.toLowerCase(Locale.US).endsWith(".csv"))) continue;
                        long id = c.getLong(0);
                        all.add(new ArchFile(nm, ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id), null, c.getLong(2)));
                    }
                }
            } catch (Exception e) {
                AppLog.i("FILE", "список файлов Monitor через MediaStore недоступен: " + e);
            } finally {
                if (c != null) c.close();
            }
        }
        if (all.isEmpty()) {
            try {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Monitor");
                File[] fs = dir.listFiles();
                if (fs != null) {
                    java.util.Arrays.sort(fs, new Comparator<File>() {
                        @Override public int compare(File a, File b) {
                            return Long.compare(b.lastModified(), a.lastModified());
                        }
                    });
                    for (File f : fs) {
                        String nm = f.getName().toLowerCase(Locale.US);
                        if (f.isFile() && (nm.endsWith(".xls") || nm.endsWith(".csv"))) {
                            all.add(new ArchFile(f.getName(), null, f, f.length()));
                        }
                    }
                }
            } catch (Exception e) {
                AppLog.i("FILE", "список папки Monitor недоступен: " + e);
            }
        }
        return all;
    }

    private static boolean isArrayCsvName(String name) {
        String low = name.toLowerCase(Locale.US);
        return low.contains("_0110_") || low.contains("_0081_") || low.contains("_0082_")
                || low.contains("accoscax") || low.endsWith("_named.csv");
    }

    /** CSV, который может быть архивом аварий (не массив и не именованный массив). */
    private static boolean isCsvArchiveName(String name) {
        return name.toLowerCase(Locale.US).endsWith(".csv") && !isArrayCsvName(name);
    }

    private List<ArchFile> listArchiveFiles() {
        List<ArchFile> all = listMonitorFiles();
        List<ArchFile> arch = new ArrayList<ArchFile>();
        for (ArchFile f : all) {
            String low = f.name.toLowerCase(Locale.US);
            if (f.name.contains("_0120_") || low.contains("_archive")
                    || (low.contains("архив") && !low.contains("архив массива"))
                    || isCsvArchiveName(f.name)) arch.add(f);
        }
        return arch.isEmpty() ? all : arch;
    }

    /** CSV-файлы из Download/Monitor, пригодные для открытия как архив аварий. */
    private List<ArchFile> listCsvArchiveFiles() {
        List<ArchFile> csv = new ArrayList<ArchFile>();
        for (ArchFile f : listMonitorFiles()) {
            if (isCsvArchiveName(f.name)) csv.add(f);
        }
        return csv;
    }

    /** Кнопка «Открыть архив CSV» на странице МАССИВ: выбор CSV-архива аварий. */
    private void showArchiveCsvPicker() {
        AppLog.act("МАССИВ: Открыть архив CSV - выбор файла");
        final List<ArchFile> files = listCsvArchiveFiles();
        if (files.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("CSV-архивы не найдены")
                    .setMessage("В папке Download/Monitor нет CSV-файлов архива аварий (кроме файлов массивов).\n"
                            + "Выберите CSV-архив через проводник.")
                    .setNeutralButton("Выбрать через проводник…", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            launchArchiveCsvSaf();
                        }
                    })
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        String[] labels = new String[files.size()];
        for (int i = 0; i < labels.length; i++) {
            ArchFile f = files.get(i);
            labels[i] = f.size > 0 ? f.name + " (" + (f.size / 1024) + " КБ)" : f.name;
        }
        new AlertDialog.Builder(this)
                .setTitle("Архив аварий CSV (Download/Monitor)")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        loadArchiveCsvFile(files.get(w));
                    }
                })
                .setNeutralButton("Выбрать через проводник…", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        launchArchiveCsvSaf();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void launchArchiveCsvSaf() {
        AppLog.act("МАССИВ: выбор CSV-архива аварий через проводник (SAF)");
        Intent in = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        in.addCategory(Intent.CATEGORY_OPENABLE);
        in.setType("*/*");
        try {
            startActivityForResult(in, REQ_ARCH_CSV);
        } catch (Exception e) {
            AppLog.e("FILE", "Не удалось открыть проводник файлов", e);
            toast("Не удалось открыть выбор файла: " + e.getMessage());
        }
    }

    private List<ArchFile> listArrayFiles() {
        List<ArchFile> all = listMonitorFiles();
        List<ArchFile> arr = new ArrayList<ArchFile>();
        for (ArchFile f : all) {
            String low = f.name.toLowerCase(Locale.US);
            if (f.name.contains("_0110_") || f.name.contains("_0081_") || f.name.contains("_0082_")
                    || low.contains("архив массива")) arr.add(f);
        }
        return arr.isEmpty() ? all : arr;
    }

    /** Кнопка «Открыть массив» на странице МАССИВ: выбор файла массива на телефоне. */
    private void showArrayFilePicker() {
        AppLog.act("МАССИВ: Открыть массив - выбор файла на телефоне");
        final List<ArchFile> files = listArrayFiles();
        if (files.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("Файлы массивов не найдены")
                    .setMessage("В папке Download/Monitor нет файлов массивов («Архив массива - Массив ...xls»).\n"
                            + "Скачайте массив кнопкой «Скачать массив» - он сохранится автоматически "
                            + "и появится здесь, или выберите файл через проводник.")
                    .setNeutralButton("Выбрать через проводник…", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            launchArraySaf();
                        }
                    })
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        String[] labels = new String[files.size()];
        for (int i = 0; i < labels.length; i++) {
            ArchFile f = files.get(i);
            labels[i] = f.size > 0 ? f.name + " (" + (f.size / 1024) + " КБ)" : f.name;
        }
        new AlertDialog.Builder(this)
                .setTitle("Файл массива (Download/Monitor)")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        loadArrayFile(files.get(w));
                    }
                })
                .setNeutralButton("Выбрать через проводник…", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        launchArraySaf();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void launchArraySaf() {
        AppLog.act("выбор файла массива через проводник (SAF)");
        Intent in = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        in.addCategory(Intent.CATEGORY_OPENABLE);
        in.setType("*/*");
        try {
            startActivityForResult(in, REQ_ARRAY);
        } catch (Exception e) {
            AppLog.e("FILE", "Не удалось открыть проводник файлов", e);
            toast("Не удалось открыть выбор файла: " + e.getMessage());
        }
    }

    /** Показать в графиках МАССИВ данные открытого файла массива (вызывается из рабочего потока). */
    private void showArrayFileLoaded(ArchFile f, double[][] matrix, ArrayFile.Extra extra) {
        final double[][] showM = matrix;
        final ArrayFile.Extra showExtra = extra;
        arrFileMode = true;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (recOn) stopCurrentReadings();
                showArrFileData(showM, showExtra);
            }
        });
        boolean hasExtra = showExtra != null;
        String s = "Массив открыт: " + f.name + " (120x20) - графики построены по данным файла"
                + (hasExtra ? ", включая графики инверторов" : "");
        toast(s);
        arrLog(s);
        AppLog.i("FILE", "открыт массив из файла " + f.name
                + " - показаны данные файла" + (hasExtra ? " (с листами инверторов)" : ""));
    }

    private void loadArrayFile(final ArchFile f) {
        AppLog.act("выбран файл массива: " + f.name);
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream in;
                    if (f.uri != null) in = getContentResolver().openInputStream(f.uri);
                    else in = new FileInputStream(f.file);
                    if (in == null) throw new Exception("не открыть файл");
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    in.close();
                    byte[] data = o.toByteArray();
                    final boolean xls = data.length >= 4 && (data[0] & 0xFF) == 0xD0 && (data[1] & 0xFF) == 0xCF;
                    List<String[]> rows = null;
                    double[][] matrix = null;
                    ArrayFile.Extra extra = null;
                    if (xls) {
                        Map<String, List<String[]>> sheets = XlsReader.readSheets(data);
                        if (sheets.isEmpty()) throw new Exception("в XLS не найдены листы");
                        List<String[]> main = null;
                        for (Map.Entry<String, List<String[]>> e : sheets.entrySet()) {
                            if ("Архив аварий".equalsIgnoreCase(e.getKey())) {
                                main = e.getValue();
                                break;
                            }
                        }
                        if (main == null) main = sheets.values().iterator().next();
                        if (isArchiveRows(main)) {
                            rows = main;
                        } else {
                            matrix = ArrayFile.parseXlsSheets(sheets);
                            if (matrix != null) extra = ArrayFile.parseExtraSheets(sheets);
                            else rows = main;
                        }
                    } else {
                        rows = parseTextArchive(data);
                        if (rows.isEmpty()) throw new Exception("файл пустой");
                        if (!isArchiveRows(rows)) {
                            matrix = ArrayFile.parseRows(rows);
                            if (matrix != null) extra = ArrayFile.parseExtraRows(rows);
                        }
                    }
                    if (matrix != null) {
                        showArrayFileLoaded(f, matrix, extra);
                        return;
                    }
                    if (rows == null || rows.isEmpty()) throw new Exception("файл пустой");
                    final boolean archive = isArchiveRows(rows);
                    final List<String[]> showRows = rows;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (archive) showArchiveCsvDialog(f.name, showRows);
                            else showArrayDialog(f, showRows);
                        }
                    });
                    String s = (archive ? "Архив аварий открыт: " : "Файл открыт: ") + f.name
                            + " (строк: " + (archive ? Math.max(0, rows.size() - 1) : rows.size()) + ")";
                    toast(s);
                    arrLog(s);
                    if (!archive) arrLog("В файле " + f.name + " не найден массив 120x20 - показан как текст");
                    AppLog.i("FILE", (archive ? "открыт архив аварий из файла " : "открыт файл без массива 120x20 ")
                            + f.name + ", строк=" + rows.size());
                } catch (Exception e) {
                    AppLog.e("FILE", "Не удалось прочитать файл массива " + f.name, e);
                    toast("Не удалось прочитать файл: " + e.getMessage());
                    arrLog("Не удалось прочитать файл " + f.name + ": " + e.getMessage());
                }
            }
        });
    }

    private static String flatCell(String s) {
        if (s == null) return "";
        String t = s.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (t.indexOf('\n') >= 0) t = t.replaceAll("[ \\t]*\\n[ \\t]*", " / ");
        return t;
    }

    private static String[] cleanRow(String[] row) {
        String[] out = new String[row == null ? 0 : row.length];
        if (row != null) for (int i = 0; i < row.length; i++) out[i] = flatCell(row[i]);
        return out;
    }

    private static List<String[]> cleanRows(List<String[]> rows) {
        List<String[]> out = new ArrayList<String[]>(rows.size());
        for (String[] r : rows) out.add(cleanRow(r));
        return out;
    }

    /** Похожа ли таблица на архив аварий: в шапке есть Номер/Источник/FaultCode/Перечень аварий. */
    private static boolean isArchiveRows(List<String[]> rows) {
        if (rows == null || rows.isEmpty()) return false;
        String[] h = rows.get(0);
        if (h == null || h.length < 2) return false;
        StringBuilder sb = new StringBuilder();
        for (String c : h) {
            if (c != null) sb.append(c.toLowerCase(Locale.US)).append('|');
        }
        String s = sb.toString();
        return s.contains("номер") || s.contains("источник") || s.contains("faultcode")
                || s.contains("перечень аварий") || s.contains("n массива");
    }

    /** Таблица архива аварий из CSV (6 столбцов оригинала или 10 столбцов XLS-архива) в отдельном окне. */
    private void showArchiveCsvDialog(final String fileName, List<String[]> parsed) {
        final List<String[]> rows = cleanRows(parsed);
        final String[] heads = rows.get(0);
        final List<String[]> data = new ArrayList<String[]>(rows.subList(1, rows.size()));
        Ui.GridV g = new Ui.GridV(this);
        g.stick = false;
        g.rh = 15;
        g.tp = Ui.textPaint(12, "MS Sans Serif", false, false);
        g.heads = heads;
        g.setRowsAuto(data);
        g.off = 0;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = Math.max(220, dm.widthPixels - (int) (110 * dm.density));
        int h = Math.max(160, (int) (dm.heightPixels * 0.55f));
        FrameLayout box = new FrameLayout(this);
        box.setPadding(8, 8, 8, 8);
        box.addView(g, new FrameLayout.LayoutParams(w, h));
        new AlertDialog.Builder(this)
                .setTitle("Архив аварий: " + fileName + " (" + data.size() + " зап.)")
                .setView(box)
                .setPositiveButton("Закрыть", null)
                .show();
    }

    /** Кнопка «Открыть архив CSV» на странице МАССИВ: чтение CSV-архива аварий и показ таблицы. */
    private void loadArchiveCsvFile(final ArchFile f) {
        AppLog.act("МАССИВ: выбран CSV-архив аварий: " + f.name);
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream in;
                    if (f.uri != null) in = getContentResolver().openInputStream(f.uri);
                    else in = new FileInputStream(f.file);
                    if (in == null) throw new Exception("не открыть файл");
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    in.close();
                    byte[] data = o.toByteArray();
                    List<String[]> rows;
                    if (data.length >= 4 && (data[0] & 0xFF) == 0xD0 && (data[1] & 0xFF) == 0xCF) {
                        rows = XlsReader.readSheet(data);
                    } else {
                        rows = Csv.parse(data);
                    }
                    if (rows.isEmpty()) throw new Exception("файл пустой");
                    if (!isArchiveRows(rows)) {
                        // Если выбран CSV/XLS массива (120x20, в т.ч. с дополнительными столбцами),
                        // показываем его в графиках страницы МАССИВ, а не считаем ошибкой архива.
                        double[][] matrix = ArrayFile.parseRows(rows);
                        if (matrix != null) {
                            showArrayFileLoaded(f, matrix, ArrayFile.parseExtraRows(rows));
                            return;
                        }
                        throw new Exception("в файле нет шапки архива аварий (Номер, Источник, N массива аварии, ДД.ММ.ГГ, ЧЧ.ММ.СС, Перечень аварий) "
                                + "и не найден массив 120x20");
                    }
                    final String nm = f.name;
                    final List<String[]> showRows = rows;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            showArchiveCsvDialog(nm, showRows);
                        }
                    });
                    String s = "Архив аварий открыт: " + f.name + " (записей: " + (rows.size() - 1) + ")";
                    toast(s);
                    arrLog(s);
                    AppLog.i("FILE", "МАССИВ: открыт CSV-архив аварий " + f.name + ", строк=" + rows.size());
                } catch (Exception e) {
                    AppLog.e("FILE", "МАССИВ: не удалось прочитать CSV-архив " + f.name, e);
                    toast("Не удалось прочитать архив CSV: " + e.getMessage());
                    arrLog("Не удалось прочитать архив CSV " + f.name + ": " + e.getMessage());
                }
            }
        });
    }

    private void showArrayDialog(final ArchFile f, List<String[]> rows) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(30, rows.size());
        for (int i = 0; i < n; i++) {
            String[] row = rows.get(i);
            for (int k = 0; k < row.length; k++) {
                if (k > 0) sb.append(" | ");
                sb.append(row[k] == null ? "" : row[k]);
            }
            sb.append("\n");
        }
        if (rows.size() > n) sb.append("...\n(показаны первые ").append(n).append(" строк из ").append(rows.size()).append(")");
        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextSize(11);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextColor(Color.BLACK);
        tv.setBackgroundColor(Color.WHITE);
        tv.setPadding(12, 12, 12, 12);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(f.name)
                .setView(sv)
                .setPositiveButton("Закрыть", null);
        if (f.uri != null) {
            b.setNeutralButton("Открыть в Excel", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    try {
                        String mime = f.name.toLowerCase(Locale.US).endsWith(".csv") ? "text/csv" : "application/vnd.ms-excel";
                        Intent in = new Intent(Intent.ACTION_VIEW);
                        in.setDataAndType(f.uri, mime);
                        in.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(in);
                        AppLog.act("открыт файл массива во внешнем приложении: " + f.name);
                    } catch (Exception e) {
                        AppLog.e("FILE", "Не удалось открыть файл массива во внешнем приложении", e);
                        toast("Нет приложения для открытия файла: " + e.getMessage());
                    }
                }
            });
        }
        b.show();
    }

    private void loadArchiveFile(final ArchFile f) {
        AppLog.act("выбран файл архива: " + f.name);
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] data;
                    InputStream in;
                    if (f.uri != null) in = getContentResolver().openInputStream(f.uri);
                    else in = new FileInputStream(f.file);
                    if (in == null) throw new Exception("не открыть файл");
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    in.close();
                    data = o.toByteArray();
                    List<String[]> rows;
                    if (data.length >= 4 && (data[0] & 0xFF) == 0xD0 && (data[1] & 0xFF) == 0xCF) {
                        rows = XlsReader.readSheet(data);
                    } else {
                        rows = parseTextArchive(data);
                    }
                    if (rows.isEmpty()) throw new Exception("файл пустой");
                    if (f.name.toLowerCase(Locale.US).endsWith(".csv") && !isArchiveRows(rows)) {
                        throw new Exception("в CSV нет шапки архива аварий");
                    }
                    rows = cleanRows(rows);
                    archOverrideHeads = rows.get(0);
                    archOverrideRows = new ArrayList<String[]>(rows.subList(1, rows.size()));
                    archShownVersion = arr.archiveVersion();
                    AppLog.i("FILE", "открыт архив аварий из файла " + f.name + ", строк=" + rows.size());
                    runOnUiThread(new Runnable() {
                        @Override public void run() { refreshArchTable(); }
                    });
                    String s = "Архив аварий открыт: " + f.name + " - в таблице 50 новейших записей";
                    toast(s);
                    arrLog(s);
                } catch (Exception e) {
                    AppLog.e("FILE", "Не удалось прочитать файл архива " + f.name, e);
                    toast("Не удалось прочитать файл архива: " + e.getMessage());
                    arrLog("Не удалось прочитать файл архива " + f.name + ": " + e.getMessage());
                }
            }
        });
    }

    private static List<String[]> parseTextArchive(byte[] data) throws Exception {
        return Csv.parse(data);
    }

    private void arrLog(final String s) {
        AppLog.i("ARR", s);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (arrList != null) {
                    arrList.add(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + s);
                }
            }
        });
    }

    private void showPage(int p) {
        if (p != page) prevPage = page;
        page = p;
        AppLog.act("страница " + (p == P_KAB ? "КАБИНА" : p == P_DRIVE ? "ПРИВОД" : p == P_ARR ? "МАССИВ" : "CAN-СВЯЗЬ"));
        for (int i = 0; i < 4; i++) pages[i].setVisibility(i == p ? View.VISIBLE : View.GONE);
        head.setText(p == P_KAB ? "КАБИНА" : p == P_DRIVE ? "РАБОТА" : p == P_ARR ? "МАССИВ" : "CAN-СВЯЗЬ");
        if (p == P_COMM) refreshUsbList();
        if (p == P_KAB) prefillDate();
    }

    // ------------------------------------------------------------------ вспомогательные

    private View v(String n) {
        return fb.find(n);
    }

    private void onClick(final String n, final View.OnClickListener l) {
        View x = fb.find(n);
        if (x != null) {
            x.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    AppLog.act("нажатие: " + n);
                    try {
                        l.onClick(v);
                    } catch (RuntimeException e) {
                        AppLog.e("UI", "Исключение в обработчике " + n, e);
                        throw e;
                    }
                }
            });
        }
    }

    private void toast(final String s) {
        AppLog.i("TOAST", s);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, s, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void logMsg(final String s) {
        AppLog.i("MSG", s);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                View x = fb.find("ListBoxMess");
                if (x instanceof Ui.ListV) ((Ui.ListV) x).add(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + s);
            }
        });
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private String text(String n) {
        View x = fb.find(n);
        if (x instanceof Ui.EditV) return ((Ui.EditV) x).getText().toString();
        if (x instanceof Ui.ComboV) return ((Ui.ComboV) x).getText();
        return "";
    }

    // ------------------------------------------------------------------ подключение элементов

    private static final String[] CONTROL_BTNS = {"BitBtnStart", "BitBtnStop", "BitBtnFor", "BitBtnBack", "BitBtn00", "BitBtnSp",
            "BitBtnHol", "BitBtnLon", "BitBtnLoff", "BitBtnRon", "BitBtnRoff", "BitBtnWithColorQA1", "BitBtnWithColorRA1",
            "BitBtnWithColorKa", "BitBtnWithColorKb", "BitBtnWithColorKc", "BitBtnWithColorKd", "BitBtnWithColorKe",
            "BitBtnWithColorKf", "BitBtnWithColorK1", "BitBtnWithColorK2", "BitBtnWithColorK3", "BitBtnWithColorK4",
            "BitBtnCh", "BitBtnWithColorND"};
    private static final String[] DISABLED_NOT_IMPL = {"BitBtnWithColorMM", "BitBtnWithColorMMK", "BitBtnWithColorNewValue",
            "BitBtnWithColorChArr", "BitBtnWithColorVentK1", "BitBtnWithColorVentK2", "BitBtnTime",
            "BitBtnPrgLeft", "BitBtnPrgRight", "BitBtnWithColorEE", "BitBtnDrArrAxQuery", "BitBtnVentArrAxQuery", "RzBitBtn2"};

    private void fixed(String btn, final String key) {
        final Cmd c = Cmd.fixed(key);
        onClick(btn, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send(c);
            }
        });
    }

    private void wire() {
        // кнопки с фиксированными командами
        fixed("BitBtnStart", "Start");
        fixed("BitBtnStop", "Stop");
        fixed("BitBtnFor", "For");
        fixed("BitBtnBack", "Back");
        fixed("BitBtn00", "N00");
        fixed("BitBtnSp", "Sp");
        fixed("BitBtnHol", "Hol");
        fixed("BitBtnLon", "Lon");
        fixed("BitBtnLoff", "Loff");
        fixed("BitBtnRon", "Ron");
        fixed("BitBtnRoff", "Roff");
        fixed("BitBtnWithColorQA1", "QA1");
        fixed("BitBtnWithColorRA1", "RA1");
        fixed("BitBtnWithColorD2", "D2");
        fixed("BitBtnWithColorD3", "D3");
        fixed("BitBtnWithColorB1", "B1");
        fixed("BitBtnWithColorB2", "B2");
        for (String n : DISABLED_NOT_IMPL) {
            View x = v(n);
            if (x != null) x.setEnabled(false);
        }

        // подключение
        onClick("BitBtnViewMon", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                connect();
            }
        });
        onClick("BitBtnEndMon", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                disconnect(true);
            }
        });
        onClick("BitBtnBegMon", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                toggleControls();
            }
        });

        // Ka..Kf: ползунок, счётчик, поле ввода
        String[] ks = {"A", "B", "C", "D", "E", "F"};
        for (final String k : ks) {
            final String kn = "K" + k.toLowerCase();
            final Ui.SliderV sl = (Ui.SliderV) v("AgTrackBar" + k);
            final Ui.EditV ed = (Ui.EditV) v("Edit" + kn);
            final Ui.SpinV sp = (Ui.SpinV) v("SpinButton" + k);
            int[] lim = Cmd.kLimits(kn);
            if (ed != null) ed.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
            if (sl != null) {
                sl.cb = new Ui.SliderCb() {
                    @Override
                    public void changed(Ui.SliderV s, int value) {
                        AppLog.act("ползунок " + kn + " = " + value);
                        if (ed != null) ed.put(String.valueOf(value));
                    }
                };
            }
            if (sp != null) {
                sp.cb = new Ui.SpinCb() {
                    @Override
                    public void step(Ui.SpinV s, int dir) {
                        AppLog.act("счётчик " + kn + " шаг " + dir);
                        int cur = parseInt(ed == null ? "0" : ed.getText().toString(), 0);
                        int st = sl == null ? 100 : sl.inc;
                        int[] l = Cmd.kLimits(kn);
                        int nv = Math.max(l[0], Math.min(l[1], cur + dir * st));
                        if (ed != null) ed.put(String.valueOf(nv));
                        if (sl != null) sl.setValue(nv);
                    }
                };
            }
            if (ed != null) {
                ed.addTextChangedListener(new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                    }

                    @Override
                    public void onTextChanged(CharSequence s, int a, int b, int c) {
                        if (sl != null) sl.setValue(parseInt(s.toString(), 0));
                    }

                    @Override
                    public void afterTextChanged(android.text.Editable e) {
                    }
                });
            }
            onClick("BitBtnWithColor" + kn, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    send(Cmd.kValue(kn, parseInt(text("Edit" + kn), 0)));
                }
            });
        }

        // K1..K4: параметр из списка и значение
        for (int i = 1; i <= 4; i++) {
            final int n = i;
            Ui.EditV vk = (Ui.EditV) v("EditVK" + n);
            if (vk != null) vk.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
            Ui.EditV kk = (Ui.EditV) v("EditK" + n);
            if (kk != null) kk.makeReadOnly();
            onClick("BitBtnWithColorK" + n, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    Ui.ComboV c = (Ui.ComboV) v("ComboBoxNK" + n);
                    if (c == null) return;
                    int p = c.number();
                    if (p < 0 || p > 35) {
                        toast("Не выбран параметр");
                        return;
                    }
                    Cmd cm = Cmd.param(n, p, c.name(), parseInt(text("EditVK" + n), 0));
                    if (cm == null) {
                        toast("Для параметра «" + c.name() + "» пределы неизвестны или он служебный - не отправляется");
                        return;
                    }
                    if (send(cm)) {
                        Ui.EditV e = (Ui.EditV) v("EditK" + n);
                        if (e != null) e.put(String.valueOf(((cm.frame.data[2] & 0xFF) << 8 | (cm.frame.data[3] & 0xFF))));
                    }
                }
            });
        }

        onClick("BitBtnCh", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                Ui.ComboV a = (Ui.ComboV) v("ComboBoxCh1");
                Ui.ComboV b = (Ui.ComboV) v("ComboBoxCh2");
                if (a == null || b == null) return;
                int na = a.number();
                int nb = b.number();
                if (na < 0 || na > 19 || nb < 0 || nb > 19) {
                    toast("Номер канала должен быть 0..19");
                    return;
                }
                send(Cmd.channels(na, nb));
            }
        });
        onClick("BitBtnWithColorND", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                Ui.ComboV c = (Ui.ComboV) v("ComboBoxND");
                int n = c == null ? -1 : parseInt(c.getText(), -1);
                if (n < 0 || n > 9) {
                    toast("Режим 0..9");
                    return;
                }
                send(Cmd.mode(n));
            }
        });

        // числовые поля, только-для-показа поля
        for (Map.Entry<String, View> e : fb.reg.entrySet()) {
            String n = e.getKey();
            View x = e.getValue();
            if (x instanceof Ui.EditV) {
                Ui.EditV ev = (Ui.EditV) x;
                if (n.equals("EditN") || n.equals("EditDeb")) ev.setInputType(InputType.TYPE_CLASS_NUMBER);
                if (n.startsWith("EditUz") || n.startsWith("EditUcr3") || n.equals("EditCh1") || n.equals("EditCh2")
                        || n.equals("Edit10") || n.equals("Edit11") || n.equals("Edit3") || n.equals("Edit5")) {
                    ev.makeReadOnly();
                }
                if (n.equals("EditID") || n.startsWith("EditD") && n.length() == 6 && Character.isDigit(n.charAt(5))) {
                    ev.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                }
            }
        }

        // выбор каналов панелей: запоминается
        for (int i = 1; i <= 6; i++) {
            for (String sd : new String[]{"LV", "RV"}) {
                final String n = "ComboBox" + sd + i;
                Ui.ComboV c = (Ui.ComboV) v(n);
                if (c == null) continue;
                String saved = prefs.getString(n, null);
                if (saved != null) c.setText(saved);
                c.cb = new Ui.ComboCb() {
                    @Override
                    public void changed(Ui.ComboV cv) {
                        AppLog.act("список " + n + " = " + cv.getText());
                        prefs.edit().putString(n, cv.getText()).apply();
                    }
                };
            }
        }

        // логические слова и биты контроллера кабины
        onClick("PanelLV1", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                showLogic("Логические сигналы, 1 инвертор", tel.logic(Telemetry.LEFT));
            }
        });
        onClick("PanelLV2", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                showLogic("Логические сигналы, 2 инвертор", tel.logic(Telemetry.RIGHT));
            }
        });
        onClick("PanelButt_CC", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                CanFrame f = tel.get(Telemetry.CAB_IO);
                showNamed("Состояние кнопок контроллера кабины", f == null ? -1 : Telemetry.u16(f.data, 3, 4), CAB_BUTTONS);
            }
        });
        onClick("PanelDEn_CC", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                CanFrame f = tel.get(Telemetry.CAB_IO);
                showNamed("Дискретные входы контроллера кабины", f == null ? -1 : Telemetry.u16(f.data, 1, 2), CAB_INPUTS);
            }
        });
        onClick("PanelDEx_CC", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                CanFrame f = tel.get(Telemetry.CAB_IO);
                showNamed("Дискретные выходы контроллера кабины", f == null ? -1 : Telemetry.u16(f.data, 5, 6) | (Telemetry.u8(f.data, 7) << 16), CAB_OUTPUTS);
            }
        });
        // Коды неисправностей: щелчок по панели открывает расшифровку (окно TFaultCodeInf в оригинале)
        for (final String pn : new String[]{"PanelFC1", "PanelFC1_2"}) {
            onClick(pn, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    showFaults(Telemetry.LEFT, "Код неисправности, 1 инвертор");
                }
            });
        }
        for (final String pn : new String[]{"PanelFC2", "PanelFC2_2"}) {
            onClick(pn, new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    showFaults(Telemetry.RIGHT, "Код неисправности, 2 инвертор");
                }
            });
        }
        // Перевод подписей логических строк маш.ед./англ. (в оригинале - русские подписи строк 29.11, английские - 21.11)
        onClick("BitBtnWithColorRusEng", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                dash.rusEng = !dash.rusEng;
                dash.applyLogicLabels();
                AppLog.act("подписи логических строк: " + (dash.rusEng ? "русские" : "английские"));
                toast(dash.rusEng ? "Подписи логических строк: русские" : "Подписи логических строк: английские");
            }
        });

        // кабина (блок ввода пароля по просьбе пользователя удалён с формы)
        onClick("BitBtnWithColorDate", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                try {
                    send(Cmd.date(parseDate(text("Edit8"), text("Edit9"))));
                } catch (Exception e) {
                    toast("Дата ДД.ММ.ГГ, время ЧЧ:ММ:СС");
                }
            }
        });
        onClick("BitBtnChKK", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                // старая панель Panel3 скрыта (buildKabOscPanel), обработчик оставлен для совместимости
                View r = v("RzRadioButtonAxArch");
                boolean arch = r instanceof Ui.RadioV && ((Ui.RadioV) r).checked;
                if (arch) {
                    requestArchive("КАБИНА");
                } else {
                    requestOscillogram(parseInt(text("EditN"), 0), "КАБИНА");
                }
            }
        });

        wireComm();
        for (Map.Entry<String, View> e : fb.reg.entrySet()) {
            if (e.getValue() instanceof Ui.ComboV && ((Ui.ComboV) e.getValue()).cb == null) {
                final String cn = e.getKey();
                ((Ui.ComboV) e.getValue()).cb = new Ui.ComboCb() {
                    @Override
                    public void changed(Ui.ComboV cv) {
                        AppLog.act("список " + cn + " = " + cv.getText());
                    }
                };
            }
        }
        // ПРИВОД и CAN-СВЯЗЬ доступны всегда (для просмотра записи и демо)
        for (String n : new String[]{"BitBtnWithColor1", "BitBtnWithColor3"}) {
            View x = v(n);
            if (x != null) x.setEnabled(true);
        }
    }

    private void wireComm() {
        Ui.ComboV ad = (Ui.ComboV) v("ComboBoxAD");
        if (ad != null) {
            List<String> it = new ArrayList<String>();
            it.add("Авто");
            it.add("PCAN-USB");
            it.add("Systec USB-CAN");
            it.add("gs_usb");
            it.add("SLCAN");
            it.add("Bluetooth SLCAN");
            it.add("Bluetooth ELM327");
            it.add("Демо");
            ad.setItems(it);
            String savedMode = prefs.getString("adapterMode", "Авто");
            ad.setText(savedMode == null || !it.contains(savedMode) ? "Авто" : savedMode);
            ad.cb = new Ui.ComboCb() {
                @Override
                public void changed(Ui.ComboV cv) {
                    AppLog.act("список ComboBoxAD = " + cv.getText());
                    prefs.edit().putString("adapterMode", cv.getText()).apply();
                    forcedUsb = null;
                    forcedBt = null;
                }
            };
        }
        View listBox = v("UsbcanModulesListBox");
        if (listBox instanceof Ui.ListV) {
            ((Ui.ListV) listBox).selCb = new Ui.ListSelCb() {
                @Override
                public void selected(int index) {
                    if (index >= 0 && index < adapterEntries.size()) {
                        connectForced(adapterEntries.get(index));
                    }
                }
            };
        }
        View grid = v("StringGridRc");
        if (grid instanceof Ui.GridV) ((Ui.GridV) grid).heads = new String[]{"Время, с", "ID", "Данные", "Период, мс", "Счёт"};
        View gt = v("StringGridTr");
        if (gt instanceof Ui.GridV) ((Ui.GridV) gt).heads = new String[]{"Время", "ID", "Данные", "Статус", "Результат"};
        onClick("BitBtnBoudRate", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                if (link != null && link.isRunning()) toast("Скорость применится при следующем подключении (ОТОБР)");
                else toast("Скорость: " + text("ComboBoxBR"));
            }
        });
        onClick("RzButton1", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                showPage(prevPage == P_COMM ? P_DRIVE : prevPage);
            }
        });
        final Ui.SpinV sp = (Ui.SpinV) v("SpinButtonL");
        if (sp != null) {
            sp.cb = new Ui.SpinCb() {
                @Override
                public void step(Ui.SpinV s, int dir) {
                    AppLog.act("счётчик ID шаг " + dir);
                    int id = parseHex(text("EditID"), 0) + dir;
                    Ui.EditV e = (Ui.EditV) v("EditID");
                    if (e != null) e.put(String.format(Locale.US, "%X", Math.max(0, id) & 0x1FFFFFFF));
                }
            };
        }
        onClick("BitBtnWithColorSend", new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                int id = parseHex(text("EditID"), -1);
                if (id < 0 || id > 0x1FFFFFFF) {
                    toast("ID - шестнадцатеричное, до 1FFFFFFF");
                    return;
                }
                int[] d = new int[8];
                for (int i = 0; i < 8; i++) d[i] = parseHex(text("EditD" + i), 0) & 0xFF;
                Cmd c = Cmd.manual(id, 8, d);
                if (Cmd.isFirmware(c.frame)) {
                    toast("Прошивка из приложения не поддерживается");
                    return;
                }
                send(c);
            }
        });
    }

    private static int parseHex(String s, int def) {
        try {
            return (int) Long.parseLong(s.trim(), 16);
        } catch (Exception e) {
            return def;
        }
    }

    private void prefillDate() {
        Calendar c = Calendar.getInstance();
        Ui.EditV d = (Ui.EditV) v("Edit8");
        Ui.EditV t = (Ui.EditV) v("Edit9");
        if (d != null && !d.hasFocus()) d.put(new SimpleDateFormat("dd.MM.yy", Locale.US).format(c.getTime()));
        if (t != null && !t.hasFocus()) t.put(new SimpleDateFormat("HH:mm:ss", Locale.US).format(c.getTime()));
    }

    private static Calendar parseDate(String d, String t) {
        String[] a = d.trim().split("[./-]");
        String[] b = t.trim().split("[:.]");
        int dd = Integer.parseInt(a[0].trim());
        int mm = Integer.parseInt(a[1].trim());
        int yy = Integer.parseInt(a[2].trim()) % 100;
        int hh = Integer.parseInt(b[0].trim());
        int mi = Integer.parseInt(b[1].trim());
        int ss = b.length > 2 ? Integer.parseInt(b[2].trim()) : 0;
        if (dd < 1 || dd > 31 || mm < 1 || mm > 12 || hh > 23 || mi > 59 || ss > 59 || hh < 0 || mi < 0 || ss < 0) {
            throw new IllegalArgumentException("range");
        }
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(2000 + yy, mm - 1, dd, hh, mi, ss);
        return c;
    }

    // ------------------------------------------------------------------ блокировка управления

    private void toggleControls() {
        controlsUnlocked = !controlsUnlocked;
        AppLog.act("управление " + (controlsUnlocked ? "разблокировано" : "заблокировано"));
        for (String n : CONTROL_BTNS) {
            View x = v(n);
            if (x != null) x.setEnabled(controlsUnlocked);
        }
        for (Map.Entry<String, View> e : fb.reg.entrySet()) {
            if (e.getValue() instanceof Ui.SpinV && e.getKey().startsWith("SpinButton") && !e.getKey().equals("SpinButtonL")) {
                e.getValue().setEnabled(controlsUnlocked);
            }
        }
        toast(controlsUnlocked ? "Кнопки управления разблокированы. Передача команд разрешена по умолчанию (запрет - в МЕНЮ)."
                : "Кнопки управления заблокированы");
    }

    // ------------------------------------------------------------------ отправка

    /** Единственная точка отправки команд пользователя. Возвращает true, если отправка начата. */
    private boolean send(final Cmd c) {
        final CanLink l = link;
        if (c == null) return false;
        AppLog.act("запрос отправки: " + c.title + " " + String.format(Locale.US, "%08X#", c.frame.id)
                + c.frame.hex().replace(" ", "") + " статус=" + c.status + " передача " + (sendAllowed ? "разрешена" : "запрещена"));
        if (Cmd.isFirmware(c.frame)) {
            toast("Прошивка из приложения не поддерживается");
            return false;
        }
        if (l == null || !l.isRunning() || !linkIsBus) {
            toast(l == null ? "Нет подключения к адаптеру" : "В этом режиме передача в шину невозможна");
            return false;
        }
        if (!sendAllowed) {
            toast("Передача выключена: МЕНЮ → Разрешить передачу");
            return false;
        }
        if (c.status == Cmd.VERIFIED) {
            doSend(c);
        } else {
            String why = c.status == Cmd.CODE ? "Команда выведена из кода программы и не проверена на стенде."
                    : "Назначение кадра не проверено.";
            new AlertDialog.Builder(this)
                    .setTitle("Отправить?")
                    .setMessage(c.title + "\n" + String.format(Locale.US, "%08X#", c.frame.id) + c.frame.hex().replace(" ", "") + "\n\n" + why)
                    .setNegativeButton("Отмена", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            AppLog.act("отменено: " + c.title);
                            record(c, "отменено");
                        }
                    })
                    .setPositiveButton("Отправить", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            AppLog.act("подтверждено: " + c.title);
                            doSend(c);
                        }
                    })
                    .show();
        }
        return true;
    }

    private void doSend(final Cmd c) {
        final CanLink l = link;
        if (l == null) return;
        io.execute(new Runnable() {
            @Override
            public void run() {
                String res = "ОК";
                try {
                    l.send(c.frame);
                    arr.onCommandSent(c);
                } catch (Exception e) {
                    res = "ошибка: " + e.getMessage();
                }
                record(c, res);
            }
        });
        Ui.LedV led = (Ui.LedV) v("ALedSend");
        if (led != null) {
            led.setOn(true);
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    Ui.LedV x = (Ui.LedV) v("ALedSend");
                    if (x != null) x.setOn(false);
                }
            }, 300);
        }
    }

    private void record(final Cmd c, final String res) {
        final String t = tf.format(new Date());
        final String st = c.status == Cmd.VERIFIED ? "проверена" : c.status == Cmd.CODE ? "из кода" : "не проверена";
        final String id = String.format(Locale.US, "%08X", c.frame.id);
        AppLog.can("TX", c.frame, "[" + c.title + "; " + st + "] " + res);
        Files.appendSendLog(this, t + " " + id + "#" + c.frame.hex().replace(" ", "") + " [" + c.title + "; " + st + "] " + res);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                txRows.add(new String[]{t, id, c.frame.hex(), st, res});
                while (txRows.size() > 200) txRows.remove(0);
                View g = v("StringGridTr");
                if (g instanceof Ui.GridV) ((Ui.GridV) g).setRows(new ArrayList<String[]>(txRows));
                logMsg("TX " + id + "#" + c.frame.hex().replace(" ", "") + " " + c.title + " - " + res);
            }
        });
    }

    // ------------------------------------------------------------------ адаптеры

    private static String kind(UsbDevice d) {
        int vid = d.getVendorId();
        int pid = d.getProductId();
        if (vid == 0x0c72) return pid == 0x000c ? "pcan" : "peak";
        if (vid == 0x0878) return "systec";
        if ((vid == 0x1d50 && pid == 0x606f) || (vid == 0x1209 && pid == 0x2323) || (vid == 0x1cd2 && pid == 0x606f)) return "gs";
        boolean vendor = false;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface it = d.getInterface(i);
            int cl = it.getInterfaceClass();
            if (cl == UsbConstants.USB_CLASS_COMM || cl == UsbConstants.USB_CLASS_CDC_DATA) return "slcan";
            if (cl == UsbConstants.USB_CLASS_VENDOR_SPEC) vendor = true;
        }
        return vendor ? "gs" : null;
    }

    private static String kindLabel(String k) {
        if (k == null) return "USB?";
        if (k.equals("pcan")) return "PCAN-USB";
        if (k.equals("systec")) return "Systec USB-CAN";
        if (k.equals("gs")) return "gs_usb";
        if (k.equals("slcan")) return "SLCAN USB";
        if (k.equals("peak")) return "PEAK (другая модель, не поддерживается)";
        return k;
    }

    private static int kindPriority(String k) {
        if ("pcan".equals(k)) return 0;
        if ("systec".equals(k)) return 1;
        if ("gs".equals(k)) return 2;
        if ("slcan".equals(k)) return 3;
        return 9;
    }

    private String btName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return n == null ? "" : n;
        } catch (Exception e) {
            return "";
        }
    }

    private static String btGuessKind(String name) {
        String low = name == null ? "" : name.toLowerCase(Locale.US);
        if (low.contains("elm") || low.contains("obd") || low.contains("vgate") || low.contains("v-link")) return "bt-elm";
        return "bt-auto";
    }

    /** Пересобирает список адаптеров (USB + Bluetooth: сопряжённые и найденные при сканировании). */
    private void collectEntries() {
        adapterEntries.clear();
        List<UsbDevice> usbs = new ArrayList<UsbDevice>(usb.getDeviceList().values());
        Collections.sort(usbs, new Comparator<UsbDevice>() {
            @Override
            public int compare(UsbDevice a, UsbDevice b) {
                int pa = kindPriority(kind(a)), pb = kindPriority(kind(b));
                if (pa != pb) return pa - pb;
                if (a.getVendorId() != b.getVendorId()) return a.getVendorId() - b.getVendorId();
                return a.getProductId() - b.getProductId();
            }
        });
        for (UsbDevice d : usbs) {
            String k = kind(d);
            String prod = "";
            try {
                prod = d.getProductName() == null ? "" : d.getProductName();
            } catch (Exception ignored) {
            }
            adapterEntries.add(new Candidate(d, k == null ? "unknown" : k,
                    String.format(Locale.US, "%s %04X:%04X %s", kindLabel(k), d.getVendorId(), d.getProductId(), prod).trim()));
        }
        Set<String> seenBt = new HashSet<String>();
        if (btAdapter != null) {
            try {
                Set<BluetoothDevice> bonded = btAdapter.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice d : bonded) {
                        String nm = btName(d);
                        String gk = btGuessKind(nm);
                        adapterEntries.add(new Candidate(d, gk,
                                "BT " + (nm.length() > 0 ? nm : d.getAddress()) + " " + d.getAddress()
                                        + " (сопряжён, " + ("bt-elm".equals(gk) ? "ELM327?" : "SLCAN?") + ")"));
                        seenBt.add(d.getAddress());
                    }
                }
            } catch (Exception e) {
                AppLog.i("BT", "список сопряжённых устройств недоступен: " + e);
            }
            for (BluetoothDevice d : btFound) {
                if (seenBt.contains(d.getAddress())) continue;
                String nm = btName(d);
                String gk = btGuessKind(nm);
                adapterEntries.add(new Candidate(d, gk,
                        "BT " + (nm.length() > 0 ? nm : d.getAddress()) + " " + d.getAddress()
                                + " (найден, " + ("bt-elm".equals(gk) ? "ELM327?" : "SLCAN?") + ")"));
                seenBt.add(d.getAddress());
            }
        }
    }

    private void refreshUsbList() {
        collectEntries();
        for (Candidate c : adapterEntries) {
            AppLog.i("ADAPTER", c.label + " [kind=" + c.kind + "]");
        }
        View x = v("UsbcanModulesListBox");
        if (!(x instanceof Ui.ListV)) return;
        Ui.ListV lb = (Ui.ListV) x;
        lb.clear();
        if (adapterEntries.isEmpty()) {
            lb.add("Адаптеров нет: подключите USB или сопрягите Bluetooth");
        } else {
            for (Candidate c : adapterEntries) lb.add(c.label);
        }
    }

    private List<Candidate> buildCandidates(String mode) {
        collectEntries();
        List<Candidate> out = new ArrayList<Candidate>();
        for (Candidate c : adapterEntries) {
            if (c.usb != null) {
                String k = c.kind;
                if (k.equals("peak") || k.equals("unknown")) continue;
                if (mode.equals("Авто")) out.add(c);
                else if (mode.equals("PCAN-USB") && k.equals("pcan")) out.add(c);
                else if (mode.equals("Systec USB-CAN") && k.equals("systec")) out.add(c);
                else if (mode.equals("gs_usb") && k.equals("gs")) out.add(c);
                else if (mode.equals("SLCAN") && k.equals("slcan")) out.add(c);
            } else if (c.bt != null) {
                if (mode.equals("Авто")) {
                    // В автоподключении не трогаем посторонние сопряжённые устройства (наушники и т.п.):
                    // берём только те, чьё имя похоже на CAN-адаптер, и пропускаем ELM на скоростях >500к.
                    String nm = btName(c.bt).toLowerCase(Locale.US);
                    boolean looksCan = "bt-elm".equals(c.kind) || nm.contains("can") || nm.contains("elm")
                            || nm.contains("obd") || nm.contains("hc-") || nm.contains("hc0")
                            || nm.contains("esp") || nm.contains("vgate") || nm.contains("adapter");
                    if (!looksCan) continue;
                    if ("bt-elm".equals(c.kind) && CanLink.parseBitrate(text("ComboBoxBR")) > 500000) {
                        AppLog.i("BT", "автоподключение: пропуск ELM \"" + btName(c.bt) + "\" - ELM327 не держит скорость >500 кбит/с");
                        continue;
                    }
                    out.add(c);
                }
                else if (mode.equals("Bluetooth SLCAN")) out.add(new Candidate(c.bt, "bt-slcan", c.label));
                else if (mode.equals("Bluetooth ELM327")) out.add(new Candidate(c.bt, "bt-elm", c.label));
            }
        }
        return out;
    }

    private boolean btEnabledSafe() {
        try {
            return btAdapter != null && btAdapter.isEnabled();
        } catch (Exception e) {
            AppLog.i("BT", "isEnabled недоступен (нет разрешения?): " + e);
            return false;
        }
    }

    private boolean btConnectGranted() {
        if (btAdapter == null) return false;
        if (Build.VERSION.SDK_INT < 31) return true;
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean btScanGranted() {
        if (btAdapter == null) return false;
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestBtPermissions(boolean forScan) {
        List<String> need = new ArrayList<String>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (!btConnectGranted()) need.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (forScan && !btScanGranted()) need.add(Manifest.permission.BLUETOOTH_SCAN);
        } else if (forScan && Build.VERSION.SDK_INT >= 23 && !btScanGranted()) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (need.isEmpty()) return;
        AppLog.i("BT", "запрос разрешений: " + need);
        requestPermissions(need.toArray(new String[need.size()]), REQ_BT);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        AppLog.i("PERM", "req=" + req + " perms=" + java.util.Arrays.toString(perms) + " grants=" + java.util.Arrays.toString(grants));
        if (req != REQ_BT) return;
        if (pendingCand != null && pendingCand.bt != null) {
            if (btConnectGranted()) {
                Candidate pc = pendingCand;
                List<Candidate> q = candQueue != null ? candQueue : Collections.singletonList(pc);
                int idx = candIdx >= 0 ? candIdx : 0;
                pendingCand = null;
                connectCandidates(q, idx, candAuto);
                return;
            }
            toast("Нет разрешения Bluetooth - подключение невозможно");
            pendingCand = null;
            scheduleNextCandidate();
        }
        if (pendingScan && btConnectGranted() && btScanGranted()) {
            pendingScan = false;
            startBtScan();
        }
    }

    private void startBtScan() {
        if (btAdapter == null) {
            toast("Bluetooth не поддерживается на этом устройстве");
            return;
        }
        if (!btConnectGranted() || !btScanGranted()) {
            pendingScan = true;
            requestBtPermissions(true);
            return;
        }
        if (!btEnabledSafe()) {
            toast("Bluetooth выключен: включите его в настройках Android и повторите поиск");
            AppLog.i("BT", "попытка сканирования при выключенном Bluetooth");
            return;
        }
        btFound.clear();
        boolean started;
        try {
            started = btAdapter.startDiscovery();
        } catch (Exception e) {
            AppLog.e("BT", "startDiscovery не удался", e);
            toast("Не удалось начать поиск Bluetooth: " + e.getMessage());
            return;
        }
        AppLog.i("BT", "поиск Bluetooth начат: " + started);
        toast("Поиск Bluetooth-адаптеров (~12 с). Сопряжённые устройства уже в списке.");
        logMsg("Поиск Bluetooth-адаптеров...");
        refreshUsbList();
    }

    private final BroadcastReceiver btRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            AppLog.i("BT", "событие " + a);
            if (BluetoothDevice.ACTION_FOUND.equals(a)) {
                BluetoothDevice d = null;
                try {
                    if (Build.VERSION.SDK_INT >= 33) d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                    else d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                } catch (Exception ignored) {
                }
                if (d != null) {
                    boolean known = false;
                    for (BluetoothDevice x : btFound) if (x.getAddress().equals(d.getAddress())) known = true;
                    if (!known) btFound.add(d);
                    AppLog.i("BT", "найдено: " + btName(d) + " " + d.getAddress());
                    refreshUsbList();
                }
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(a)) {
                refreshUsbList();
                logMsg("Поиск Bluetooth завершён, найдено: " + btFound.size());
                if (pendingShowAdapters) {
                    pendingShowAdapters = false;
                    h.post(new Runnable() {
                        @Override public void run() { showAdapterDialog(); }
                    });
                }
            }
        }
    };

    private void showAdapterDialog() {
        AppLog.act("открыт список адаптеров для принудительного выбора");
        refreshUsbList();
        if (adapterEntries.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("Адаптеры не найдены")
                    .setMessage("Подключите USB-адаптер (PCAN-USB / Systec USB-CAN) или:\n"
                            + "1) включите Bluetooth, 2) сопрягите адаптер в настройках Android, "
                            + "3) нажмите «Сканировать Bluetooth».")
                    .setNeutralButton("Сканировать Bluetooth", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            pendingShowAdapters = true;
                            startBtScan();
                        }
                    })
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        String[] labels = new String[adapterEntries.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = adapterEntries.get(i).label;
        new AlertDialog.Builder(this)
                .setTitle("Адаптер (принудительно)")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        connectForced(adapterEntries.get(w));
                    }
                })
                .setNeutralButton("Сканировать Bluetooth", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        pendingShowAdapters = true;
                        startBtScan();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void connectForced(Candidate c) {
        AppLog.act("принудительный выбор адаптера из списка: " + c.label);
        if (link != null && link.isRunning()) {
            AppLog.i("LINK", "смена адаптера: старый закрывается без кадра ВЫКЛ");
            disconnect(false);
        }
        forcedUsb = c.usb;
        forcedBt = c.bt;
        forcedBtKind = c.kind;
        autoSuppressed = false;
        Ui.ComboV ad = (Ui.ComboV) v("ComboBoxAD");
        if (ad != null) {
            String txt = "Авто";
            if ("pcan".equals(c.kind)) txt = "PCAN-USB";
            else if ("systec".equals(c.kind)) txt = "Systec USB-CAN";
            else if ("gs".equals(c.kind)) txt = "gs_usb";
            else if ("slcan".equals(c.kind)) txt = "SLCAN";
            else if ("bt-elm".equals(c.kind)) txt = "Bluetooth ELM327";
            else if ("bt-slcan".equals(c.kind)) txt = "Bluetooth SLCAN";
            ad.setText(txt);
            prefs.edit().putString("adapterMode", txt).apply();
        }
        connect();
    }

    private void tryAutoConnect() {
        if (!prefs.getBoolean("autoConnect", true)) {
            AppLog.i("LINK", "автоподключение выключено в настройках (МЕНЮ)");
            return;
        }
        if (autoSuppressed) {
            AppLog.i("LINK", "автоподключение пропущено: пользователь отключал адаптер кнопкой ВЫКЛ");
            return;
        }
        if (link != null && link.isRunning()) return;
        String mode = text("ComboBoxAD");
        if (mode.length() == 0) mode = "Авто";
        if (mode.equals("Демо")) return;
        if (forcedUsb != null || forcedBt != null) {
            connect();
            return;
        }
        List<Candidate> cands = buildCandidates(mode);
        if (cands.isEmpty()) {
            AppLog.i("LINK", "автоподключение: адаптеры не найдены (режим " + mode + "), список - на странице CAN-СВЯЗЬ");
            logMsg("Автоподключение: адаптер не найден. Подключите USB или выберите в списке.");
            return;
        }
        AppLog.act("автоподключение, кандидатов: " + cands.size() + " (режим " + mode + ")");
        connectCandidates(cands, 0, true);
    }

    private void connectCandidates(final List<Candidate> cands, final int idx, final boolean auto) {
        if (cands == null || idx >= cands.size()) {
            candAuto = false;
            candQueue = null;
            candIdx = -1;
            AppLog.i("LINK", "все попытки подключения исчерпаны");
            logMsg("Адаптер не подключился. Выберите адаптер в списке на странице CAN-СВЯЗЬ.");
            return;
        }
        final Candidate c = cands.get(idx);
        candQueue = cands;
        candIdx = idx;
        candAuto = auto;
        AppLog.i("LINK", (auto ? "автоподключение" : "подключение") + " попытка " + (idx + 1) + "/" + cands.size() + ": " + c.label);
        if (c.usb != null) {
            if (!usb.hasPermission(c.usb)) {
                pendingCand = c;
                pendingMode = c.kind;
                Intent in = new Intent(ACTION_USB);
                in.setPackage(getPackageName());
                int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                AppLog.i("USB", "запрос разрешения на доступ к устройству " + c.label);
                logMsg("Разрешите доступ к USB-адаптеру...");
                usb.requestPermission(c.usb, PendingIntent.getBroadcast(this, 0, in, fl));
                return;
            }
            startUsb(c.usb, false);
        } else {
            if (!btConnectGranted()) {
                pendingCand = c;
                AppLog.i("BT", "запрос разрешения Bluetooth для " + c.label);
                logMsg("Нужно разрешение Bluetooth...");
                requestBtPermissions(false);
                return;
            }
            startBt(c.bt, c.kind);
        }
    }

    private void connect() {
        AppLog.act("подключение (ОТОБР), выбор адаптера: " + text("ComboBoxAD") + ", скорость: " + text("ComboBoxBR"));
        if (link != null && link.isRunning()) {
            toast("Уже подключено");
            return;
        }
        autoSuppressed = false;
        if (forcedUsb != null) {
            List<Candidate> one = new ArrayList<Candidate>();
            one.add(new Candidate(forcedUsb, kind(forcedUsb) == null ? "unknown" : kind(forcedUsb), "принудительно выбранный USB"));
            connectCandidates(one, 0, false);
            return;
        }
        if (forcedBt != null) {
            List<Candidate> one = new ArrayList<Candidate>();
            one.add(new Candidate(forcedBt, forcedBtKind, "принудительно выбранный Bluetooth"));
            connectCandidates(one, 0, false);
            return;
        }
        String mode = text("ComboBoxAD");
        if (mode.length() == 0) mode = "Авто";
        if (mode.equals("Демо")) {
            startLink(new DemoLink(this), false);
            return;
        }
        List<Candidate> cands = buildCandidates(mode);
        if (cands.isEmpty()) {
            boolean peak = false;
            for (UsbDevice x : usb.getDeviceList().values()) if ("peak".equals(kind(x))) peak = true;
            toast(peak ? "Найден адаптер PEAK другой модели (не PCAN-USB 0c72:000c): не поддерживается"
                    : "Адаптер не найден. Список устройств - на странице CAN-СВЯЗЬ");
            showPage(P_COMM);
            return;
        }
        connectCandidates(cands, 0, false);
    }

    private void startUsb(UsbDevice d) {
        startUsb(d, false);
    }

    private void startUsb(UsbDevice d, boolean forced) {
        String k = kind(d);
        if (k == null || k.equals("peak")) {
            toast("Тип адаптера не поддерживается");
            AppLog.i("LINK", "startUsb отклонён: kind=" + k);
            scheduleNextCandidate();
            return;
        }
        if (!forced) {
            Ui.ComboV ad = (Ui.ComboV) v("ComboBoxAD");
            String want = ad == null ? "" : ad.getText();
            // gs_usb и SLCAN по USB иногда неотличимы по VID - уважаем явный выбор, но не для PCAN/Systec (VID однозначен)
            if (want.equals("SLCAN") && (k.equals("gs") || k.equals("slcan"))) k = "slcan";
            if (want.equals("gs_usb") && (k.equals("gs") || k.equals("slcan"))) k = "gs";
        }
        CanLink nl;
        if (k.equals("pcan")) nl = new PcanUsbLink(usb, d, this);
        else if (k.equals("systec")) nl = new SystecUsbLink(usb, d, this);
        else if (k.equals("gs")) nl = new GsUsbLink(usb, d, this);
        else nl = new SlcanLink(usb, d, this);
        startLink(nl, true);
    }

    private void startBt(BluetoothDevice d, String kind) {
        int mode = BtCanLink.MODE_AUTO;
        if ("bt-elm".equals(kind)) mode = BtCanLink.MODE_ELM;
        else if ("bt-slcan".equals(kind)) mode = BtCanLink.MODE_SLCAN;
        startLink(new BtCanLink(d, mode, this), true);
    }

    /** После неудачной попытки в авторежиме - следующая кандидатура; в ручном - ничего. */
    private void scheduleNextCandidate() {
        if (!candAuto || candQueue == null) return;
        final List<Candidate> q = candQueue;
        final int next = candIdx + 1;
        candAuto = false;
        h.postDelayed(new Runnable() {
            @Override public void run() { connectCandidates(q, next, true); }
        }, 400);
    }


    private void startLink(final CanLink l, final boolean bus) {
        tel.clear();
        arr.resetBursts();
        lastRx = 0;
        connectAt = System.currentTimeMillis();
        link = l;
        linkIsBus = bus;
        dash.connected = true;
        AppLog.i("LINK", "запуск источника: " + l.name() + (bus ? " (шина)" : " (без передачи)"));
        final int br = CanLink.parseBitrate(text("ComboBoxBR"));
        logMsg("Подключение: " + l.name() + (bus ? ", " + br + " бит/с" : ""));
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    l.start(br);
                    if (bus) {
                        // ОТОБР: кадр подтверждён записью обмена, нужен для начала передачи данных прибором
                        Cmd v = Cmd.fixed("View");
                        l.send(v.frame);
                        record(v, "ОК (подключение)");
                    }
                    candAuto = false;
                    candQueue = null;
                    candIdx = -1;
                    pendingCand = null;
                } catch (Exception e) {
                    AppLog.e("LINK", "Не удалось подключиться (" + l.name() + ")", e);
                    if (link == l) link = null;
                    dash.connected = false;
                    toast("Не удалось подключиться: " + e.getMessage());
                    logMsg("Ошибка подключения: " + e.getMessage());
                    l.stop();
                    scheduleNextCandidate();
                }
            }
        });
    }

    private void disconnect(final boolean sendOff) {
        final CanLink l = link;
        AppLog.act("отключение" + (sendOff ? " (ВЫКЛ)" : ""));
        autoSuppressed = true;
        candAuto = false;
        if (l == null) {
            toast("Не подключено");
            return;
        }
        link = null;
        dash.connected = false;
        final boolean bus = linkIsBus;
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (sendOff && bus && l.isRunning()) {
                        Cmd e = Cmd.fixed("End");
                        l.send(e.frame);
                        record(e, "ОК (отключение)");
                    }
                } catch (Exception ex) {
                    logMsg("ВЫКЛ: " + ex.getMessage());
                }
                l.stop();
            }
        });
        logMsg("Отключено");
    }

    @Override
    public void onFrame(CanFrame f) {
        AppLog.can("RX", f, null);
        tel.put(f);
        feedGraph(f);
        arr.onFrame(f);
        lastRx = f.t;
        rateN++;
    }

    /** Живое значение канала массива в физических единицах (как лист «Именованный»/графики файла). */
    private Double arrChannelValue(int i) {
        if (i < 0 || i >= ARR_CH_SRC.length || ARR_CH_SRC[i] == null) return null;
        Double raw = tel.value(ARR_CH_SRC[i], Telemetry.LEFT, true);
        if (raw == null) return null;
        return ArrayCapture.graphPhysical(i, raw.doubleValue());
    }

    /** Живое значение функции из списка инвертора (графики обоих инверторов на странице МАССИВ). */
    private Double arrExtraValue(ArrExtraCh ch) {
        if (ch == null || ch.src == null) return null;
        if ("G_PERIOD".equals(ch.src)) {
            Double raw = tel.value(ch.src, ch.side, true);
            if (raw == null || raw.doubleValue() <= 0) return null;
        }
        return tel.value(ch.src, ch.side, false);
    }

    private void feedExtraGraphs(Ui.GraphStackV g, ArrExtraCh[] list, int firstRow,
                                 int frameSide, int suf) {
        for (int k = 0; k < list.length; k++) {
            ArrExtraCh ch = list[k];
            if (ch.side != frameSide || ch.src == null || ch.suffix != suf) continue;
            Double v = arrExtraValue(ch);
            if (v != null) g.push(firstRow + k, v.doubleValue());
        }
    }

    /** Живые значения левого инвертора - в 20 графиков Шапки, правого и левого - в доп. графики
     *  внизу страницы МАССИВ (по суффиксу кадра). После открытия файла массива показывается файл. */
    private void feedGraph(CanFrame f) {
        Ui.GraphStackV g = graphStack;
        if (g == null || arrFileMode) return;
        int side = f.id & 0xFFFF0000;
        if (side != Telemetry.LEFT && side != Telemetry.RIGHT) return;
        int suf = f.id & 0xFFFF;
        if (side == Telemetry.LEFT) {
            for (int i = 0; i < ARR_CH_SRC.length; i++) {
                if (ARR_CH_SRC[i] == null || ARR_CH_SUFFIX[i] != suf) continue;
                Double v = arrChannelValue(i);
                if (v != null) g.push(i, v.doubleValue());
            }
        }
        feedExtraGraphs(g, ARR_EXTRA_LEFT, ARR_LEFT_FIRST_ROW, side, suf);
        feedExtraGraphs(g, ARR_EXTRA_RIGHT, ARR_RIGHT_FIRST_ROW, side, suf);
        if (recOn && side == Telemetry.LEFT && suf == 0x1000) recordCurrent(f.t);
    }

    @Override
    public void onClosed(final String why) {
        AppLog.i("LINK", "источник закрыт: " + why);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (link == null) return;      // остановлено пользователем
                link = null;
                dash.connected = false;
                logMsg("Источник закрыт: " + why);
                toast("Источник закрыт: " + why);
            }
        });
    }

    private final BroadcastReceiver usbRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            AppLog.i("USB", "событие " + a);
            if (ACTION_USB.equals(a)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                AppLog.i("USB", "ответ на запрос разрешения: " + (d == null ? "нет устройства" : i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) ? "разрешено" : "отказано"));
                if (d != null && i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    if (pendingCand != null && pendingCand.usb != null) {
                        Candidate pc = pendingCand;
                        List<Candidate> q = candQueue != null ? candQueue : Collections.singletonList(pc);
                        int idx = candIdx >= 0 ? candIdx : 0;
                        boolean au = candAuto;
                        pendingCand = null;
                        connectCandidates(q, idx, au);
                    } else {
                        startUsb(d);
                    }
                } else {
                    toast("Нет разрешения на доступ к USB-устройству");
                    pendingCand = null;
                    scheduleNextCandidate();
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a)) {
                refreshUsbList();
                if (!autoSuppressed && prefs.getBoolean("autoConnect", true)) {
                    h.postDelayed(new Runnable() {
                        @Override public void run() { tryAutoConnect(); }
                    }, 600);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                refreshUsbList();
                autoSuppressed = false;
            }
        }
    };

    // ------------------------------------------------------------------ периодическое обновление

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            try {
                dash.update(now);
                if (now - rateT >= 1000) {
                    CanLink statLink = link;
                    AppLog.i("STAT", "кадров всего=" + tel.total + " в секунду=" + rateN + " источник="
                            + (statLink == null ? "нет" : statLink.name()) + " кабина=" + tel.cabinFresh(now, Dash.LINK_MS)
                            + " инв1=" + tel.fresh(Telemetry.LEFT, now, Dash.LINK_MS) + " инв2=" + tel.fresh(Telemetry.RIGHT, now, Dash.LINK_MS)
                            + " страница=" + page);
                    rate = (int) (rateN - 0);
                    rateN = 0;
                    rateT = now;
                }
                if (page == P_COMM && now - lastGrid > 500) {
                    lastGrid = now;
                    View g = v("StringGridRc");
                    if (g instanceof Ui.GridV) ((Ui.GridV) g).setRows(tel.table(now));
                }
                if (arrProg1 != null) {
                    arrProg1.setText(arr.percent(0x0081) + "%");
                    arrProg2.setText(arr.percent(0x0082) + "%");
                    arrProgOsc.setText(arr.percent(0x0110) + "%");
                    arrProgArch.setText(arr.percent(0x0120) + "%");
                }
                if (arrBarArch != null) arrBarArch.set(arr.percent(0x0120), "");
                if (arrBarOsc != null) arrBarOsc.set(arr.percent(0x0110), "");
                if (kabBarArch != null) kabBarArch.set(arr.percent(0x0120), "");
                if (kabBarOsc != null) kabBarOsc.set(arr.percent(0x0110), "");
                clockP.setText(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(now)));
                dateP.setText(new SimpleDateFormat("dd.MM.yyyy", Locale.US).format(new Date(now)));
                CanLink l = link;
                if (l != null && linkIsBus && lastRx == 0 && now - connectAt > 2500) {
                    // как в исходной программе: нет ответа - адаптер закрывается
                    logMsg("Нет ответа от прибора - отключение");
                    toast("Нет ответа от прибора");
                    disconnect(false);
                }
                // Автосохранение: полные пачки (архив/осциллограмма/массивы) сохраняются сразу
                // по получении всех кадров, остальные - по паузе приёма.
                List<ArrayCapture.Out> outs = arr.flushComplete();
                outs.addAll(arr.flush(now, 3000, false));
                saveOuts(outs);
                String dropped = arr.takeDropNotes();
                if (dropped != null) arrLog(dropped);
                if (arr.archiveVersion() != archShownVersion) {
                    archShownVersion = arr.archiveVersion();
                    archOverrideHeads = null;
                    archOverrideRows = null;
                    refreshArchTable();
                    if (outs.size() > 0) arrLog("Архив аварий принят, сохранён автоматически, таблица обновлена");
                }
                String s1 = l == null ? "Нет подключения" : l.name() + (l.isRunning() ? "" : " (останов)");
                status1.setText(s1 + (sendAllowed ? " | ПЕРЕДАЧА РАЗРЕШЕНА" : " | только приём"));
                status2.setText("Кадров: " + tel.total + "  " + rate + "/с");
            } catch (Exception e) {
                AppLog.once("TICK", "Ошибка в периодическом обновлении", e);
            }
            h.postDelayed(this, 200);
        }
    };

    private void saveOuts(final List<ArrayCapture.Out> outs) {
        if (outs.isEmpty()) return;
        io.execute(new Runnable() {
            @Override
            public void run() {
                for (ArrayCapture.Out o : outs) {
                    String p = Files.saveDownload(MainActivity.this, o.name, o.data);
                    if (p != null && o.cls == 0x0110) lastSavedOscPath = p;
                    AppLog.i("FILE", "сохранение " + o.name + " (" + o.data.length + " байт): " + (p == null ? "ОШИБКА" : p));
                    logMsg(p == null ? "Не удалось сохранить " + o.name : "Сохранено: " + p);
                    arrLog(p == null ? "Не удалось сохранить " + o.name : "Сохранено: " + p);
                }
                toast("Принятые массивы сохранены в XLS в Загрузки/" + Files.DIR);
            }
        });
    }

    // ------------------------------------------------------------------ меню и диалоги

    private void showMenu() {
        final String[] items = {
                sendAllowed ? "Запретить передачу" : "Разрешить передачу",
                dash.raw ? "Показывать значения в единицах" : "Показывать сырые слова",
                (link != null && link.isRunning()) ? "Отключиться (ВЫКЛ)" : "Подключиться (ОТОБР)",
                getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        ? "Вертикальный режим: ВЫКЛЮЧИТЬ" : "Вертикальный режим: ВКЛЮЧИТЬ",
                "Выбрать адаптер…",
                prefs.getBoolean("autoConnect", true) ? "Автоподключение: ВЫКЛЮЧИТЬ" : "Автоподключение: ВКЛЮЧИТЬ",
                "Демо-режим (без адаптера)",
                "Воспроизвести запись…",
                "Список адаптеров (CAN-СВЯЗЬ)",
                "Сохранить принятые массивы сейчас",
                "О программе и гипотезах"};
        new AlertDialog.Builder(this).setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int which) {
                AppLog.act("МЕНЮ: " + items[which]);
                switch (which) {
                    case 0:
                        toggleSend();
                        break;
                    case 1:
                        dash.raw = !dash.raw;
                        break;
                    case 2:
                        if (link != null && link.isRunning()) disconnect(true);
                        else connect();
                        break;
                    case 3: {
                        // Вертикальный режим: ориентацию можно просто повернуть телефон (sensor),
                        // или принудительно включить этот пункт - окно не ужимается по ширине,
                        // в вертикали видна половина формы, остальное - горизонтальной прокруткой.
                        if (getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
                            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR);
                            AppLog.act("ориентация: авто (вертикальный режим выключен)");
                            toast("Вертикальный режим выключен (авто)");
                        } else {
                            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                            AppLog.act("ориентация: принудительно вертикальная");
                            toast("Вертикальный режим включён. Форма прокручивается горизонтально.");
                        }
                        break;
                    }
                    case 4:
                        showAdapterDialog();
                        break;
                    case 5: {
                        boolean now = !prefs.getBoolean("autoConnect", true);
                        prefs.edit().putBoolean("autoConnect", now).apply();
                        AppLog.act("автоподключение " + (now ? "включено" : "выключено"));
                        toast(now ? "Автоподключение включено" : "Автоподключение выключено");
                        if (now) tryAutoConnect();
                        break;
                    }
                    case 6:
                        if (link != null) disconnect(false);
                        startLink(new DemoLink(MainActivity.this), false);
                        break;
                    case 7:
                        Intent in = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        in.addCategory(Intent.CATEGORY_OPENABLE);
                        in.setType("*/*");
                        startActivityForResult(in, REQ_OPEN);
                        break;
                    case 8:
                        showPage(P_COMM);
                        refreshUsbList();
                        break;
                    case 9:
                        saveOuts(arr.flush(System.currentTimeMillis(), 0, true));
                        break;
                    default:
                        about();
                }
            }
        }).show();
    }

    private void toggleSend() {
        if (sendAllowed) {
            sendAllowed = false;
            AppLog.act("передача запрещена");
            toast("Передача запрещена");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Разрешить передачу команд?")
                .setMessage("Команды уйдут в шину и могут изменить работу оборудования. Большинство команд не проверено на стенде; "
                        + "каждая такая команда ещё раз подтверждается. Автоповтора нет. Прошивка не поддерживается.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Разрешить", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        sendAllowed = true;
                        AppLog.act("передача РАЗРЕШЕНА");
                    }
                })
                .show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        AppLog.i("LIFE", "onActivityResult req=" + req + " res=" + res + " data=" + (data == null ? null : data.getData()));
        if (req == REQ_ARRAY && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            String nm = null;
            Cursor c = null;
            try {
                c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) nm = c.getString(0);
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
            if (nm == null || nm.length() == 0) nm = u.getLastPathSegment() == null ? "массив" : u.getLastPathSegment();
            loadArrayFile(new ArchFile(nm, u, null, 0));
            return;
        }
        if (req == REQ_ARCH && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            String nm = null;
            Cursor c = null;
            try {
                c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) nm = c.getString(0);
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
            if (nm == null || nm.length() == 0) nm = u.getLastPathSegment() == null ? "архив" : u.getLastPathSegment();
            loadArchiveFile(new ArchFile(nm, u, null, 0));
            return;
        }
        if (req == REQ_ARCH_CSV && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            String nm = null;
            Cursor c = null;
            try {
                c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) nm = c.getString(0);
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
            if (nm == null || nm.length() == 0) nm = u.getLastPathSegment() == null ? "архив.csv" : u.getLastPathSegment();
            loadArchiveCsvFile(new ArchFile(nm, u, null, 0));
            return;
        }
        if (req == REQ_OPEN && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            try {
                InputStream in = getContentResolver().openInputStream(u);
                if (in == null) throw new Exception("не открыть");
                if (link != null) disconnect(false);
                String nm = u.getLastPathSegment() == null ? "" : u.getLastPathSegment();
                tel.clear();
                lastRx = 0;
                link = new ReplayLink(in, nm, this);
                linkIsBus = false;
                dash.connected = true;
                final CanLink l = link;
                io.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            l.start(0);
                        } catch (Exception e) {
                            toast(e.getMessage());
                        }
                    }
                });
            } catch (Exception e) {
                toast("Не удалось открыть запись: " + e.getMessage());
            }
        }
    }

    private static final String[] LOGIC_NAMES = new String[24];

    static {
        LOGIC_NAMES[7] = "EX_OFF";
        LOGIC_NAMES[6] = "KM1_SWITCH";
        LOGIC_NAMES[5] = "EX_CONTROL_PIN";
        LOGIC_NAMES[4] = "INV_CONTROL_PIN";
        LOGIC_NAMES[3] = "Ex_Flag";
        LOGIC_NAMES[2] = "KM1_STATUS";
        LOGIC_NAMES[23] = "DISCARGE";
        LOGIC_NAMES[22] = "QF3_STATUS";
        LOGIC_NAMES[21] = "GROUND";
        // По записям 29.11/logs1/logs5: Состояние дверей = бит19 (или 17, в записях всегда вместе),
        // Состояние QF4 = бит20 (в logs5 бит20=0 при QF4=0, хотя биты 17/19=1).
        LOGIC_NAMES[19] = "DOOR_STATUS";
        LOGIC_NAMES[20] = "QF4_STATUS";
        LOGIC_NAMES[18] = "DRIVE (педаль газа)";
        LOGIC_NAMES[16] = "HANDLE_BRAKE (ручник)";
    }

    // Подписи окон расшифровок - из форм TDiskrEntersCC/TDiskretExitCC/TStateKey (29.11) и снимков экрана.
    // Формат записи: {бит, "имя - описание"}.
    private static final String[][] CAB_BUTTONS = {
            {"0", "Enter"}, {"1", "Down"}, {"2", "Right"}, {"3", "Left"}, {"4", "Esc"}, {"5", "Up"},
            {"6", "Bright"}, {"7", "Contrast"}, {"8", "Def"}, {"9", "Del"}, {"10", "F1"}, {"11", "Reset"}
    };
    private static final String[][] CAB_INPUTS = {
            {"2", "PedalAccel_1 - включение системы управления on/off (1/0) вкл/выкл"},
            {"3", "PedalAccel_2 - педаль газа on/off (1/0) начальное положение"},
            {"4", "MotDirect_F - направление движения (бит 1): вперёд (01), назад (10), нейтраль (00)"},
            {"5", "MotDirect_B - направление движения (бит 2): вперёд (01), назад (10), нейтраль (00)"},
            {"14", "HandBrake - ручной тормоз on/off (0/1)"},
            {"15", "StabilSpeed - режим стабилизации скорости on/off (1/0)"}
    };
    private static final String[][] CAB_OUTPUTS = {
            {"2", "System_State_3 - LED (red HL1 of BDC)"},
            {"3", "System_State_4 - LED (blue HL1 of BDC)"},
            {"4", "System_State_5 - LED (green HL1 of BDC)"},
            {"5", "System_State_6 - LED (red HL2 of BDC)"},
            {"6", "System_State_7 - LED (blue HL2 of BDC)"},
            {"10", "SpeedLimit_GREEN - LED (green HL5 of cabin panel)"},
            {"11", "SpeedLimit_RED - LED (red HL5 of cabin panel)"},
            {"12", "SpeedStabil_GREEN - LED (red HL4 of cabin panel)"},
            {"13", "Ready_GREEN - LED (red HL4 of cabin panel)"},
            {"14", "OverHeat_GREEN - LED (green HL6 of cabin panel)"},
            {"15", "OverHeat_RED - LED (red HL3 of cabin panel)"},
            {"16", "BreakDown_RED - LED (red HL1 of cabin panel)"},
            {"17", "Ready_RED - LED (green HL6 of cabin panel)"},
            {"18", "BreakDown_RED - LED (red HL2 of cabin panel)"},
            {"19", "Ready_RED - LED (green HL2 of cabin panel)"}
    };
    private static final String[] FAULT_LABELS_1 = {
            "IA_ZERO_FAULT", "IB_ZERO_FAULT", "EX_FAULT", "Igen_FAULT", "IA_FAULT", "IB_FAULT",
            "IC_FAULT", "UD_FAULT", "nU_FAULT", "GROUND_FAULT", "Ivg_FAULT", "STOP_FAULT",
            "SYNC_FAULT", "QF_ FAULT", "SHORT_ FAULT", "DRIVER_ FAULT"
    };
    private static final String[] FAULT_LABELS_2 = {
            "CHOPPER_29/9-10_ FAULT", "CHOPPER_27-28/7-8_ FAULT", "DRIVER_21/1_ FAULT", "DRIVER_22/2_ FAULT",
            "DRIVER_23/3_ FAULT", "DRIVER_24/4_ FAULT", "DRIVER_25/5_ FAULT", "DRIVER_26/6_ FAULT"
    };
    // Биты слова FaultCode2 -> панели F18..F25 окна TFaultCodeInf (выведено по снимкам окон в logs1/logs3/28.11:
    // 1333->{19,20,21,22,23,24,25}, 3333->{18..25}, B333->{18..25}; биты 13 и 15 оба дают F18).
    private static final int[] FAULT2_BITS = {13, 0, 1, 4, 5, 8, 9, 12};

    private void showNamed(String title, int w, String[][] entries) {
        StringBuilder sb = new StringBuilder();
        if (w < 0) {
            sb.append("Данных нет");
        } else {
            sb.append(String.format(Locale.US, "0x%X = %s\n\n", w, Telemetry.binTrim(w)));
            for (String[] e : entries) {
                int b = Integer.parseInt(e[0]);
                sb.append(String.format(Locale.US, "бит %2d = %d  %s\n", b, (w >> b) & 1, e[1]));
            }
        }
        new AlertDialog.Builder(this).setTitle(title).setMessage(sb.toString()).setPositiveButton("OK", null).show();
    }

    private void showFaults(int base, String title) {
        CanFrame f = tel.get(base);
        StringBuilder sb = new StringBuilder();
        if (f == null) {
            sb.append("Данных нет");
        } else {
            int fc1 = Telemetry.u16(f.data, 0, 7);
            int fc2 = Telemetry.u16(f.data, 1, 2);
            sb.append(String.format(Locale.US, "FaultCode1=%04X  FaultCode2=%04X\n\n", fc1, fc2));
            for (int i = 0; i < 16; i++) {
                sb.append(String.format(Locale.US, "бит %2d = %d  %s\n", i, (fc1 >> i) & 1, FAULT_LABELS_1[i]));
            }
            sb.append("\n");
            for (int i = 0; i < FAULT_LABELS_2.length; i++) {
                int b = FAULT2_BITS[i];
                int v = ((fc2 >> b) & 1) != 0 ? 1 : 0;
                if (i == 0 && ((fc2 >> 15) & 1) != 0) v = 1;   // бит15 тоже даёт F18 по снимку B333
                sb.append(String.format(Locale.US, "бит %2d = %d  %s\n", b, v, FAULT_LABELS_2[i]));
            }
            sb.append("\nРасшифровка второго слова - по записям logs1/logs3/28.11, не стенд.");
        }
        new AlertDialog.Builder(this).setTitle(title).setMessage(sb.toString()).setPositiveButton("OK", null).show();
    }

    private void showLogic(String title, int w) {
        showBits(title, w, 24, LOGIC_NAMES);
    }

    private void showBits(String title, int w, int bits, String[] names) {
        StringBuilder sb = new StringBuilder();
        if (w < 0) {
            sb.append("Данных нет");
        } else {
            sb.append(String.format(Locale.US, "0x%X = %s\n\n", w, Telemetry.bin(w, bits)));
            for (int i = bits - 1; i >= 0; i--) {
                String nm = names != null && i < names.length && names[i] != null ? names[i] : "";
                sb.append(String.format(Locale.US, "бит %2d = %d  %s\n", i, (w >> i) & 1, nm));
            }
        }
        new AlertDialog.Builder(this).setTitle(title).setMessage(sb.toString()).setPositiveButton("OK", null).show();
    }

    private void about() {
        new AlertDialog.Builder(this).setTitle("Монитор БелАЗ (Android)")
                .setMessage("Экраны КАБИНА, ПРИВОД, CAN-СВЯЗЬ повторяют раскладку Monitor.exe.\n\n"
                        + "Передача команд разрешена всегда по умолчанию (запретить/разрешить можно в МЕНЮ); непроверенные команды подтверждаются отдельно. "
                        + "Журнал отправки: send_log.txt в папке данных приложения.\n\n"
                        + "Биты логического слова и коды неисправностей уточнены по записям из Monitor_NEW (29.11, logs, logs1, logs3, logs5, logs8 и др.); "
                        + "не подтверждёнными остаются: дверь (бит17 или 19), второе слово кодов неисправностей частично, светодиоды кабины L1-L4.\n\n"
                        + "Адаптеры: PCAN-USB, Systec USB-CAN, gs_usb, SLCAN (USB), Bluetooth SLCAN и ELM327 (SPP). "
                        + "ELM327 держит только до 500 кбит/с - для шины 1 Мбит/с он не подходит.\n\n"
                        + "Прошивка (PrgLeft/PrgRight) не реализована.")
                .setPositiveButton("OK", null).show();
    }
}
