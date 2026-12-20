package ru.monitor.belaz;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bluetooth CAN-адаптер по SPP (RFCOMM). Два семейства прошивок:
 *  - SLCAN (Lawicel): текстовые команды S8/O/C/T..., как CANable по Bluetooth (ESP32/HC-05 модули). 1 Мбит/с поддерживается (S8).
 *  - ELM327: AT-команды, мониторинг ATMA, отправка через ATSH+данные, настройка ATPB (как драйвер ядра can327).
 *    У ELM327 скорости только 500 кбит/с/n (n=1..64) - 1 Мбит/с он не держит, старт с такой скоростью честно отклоняется.
 * Режим AUTO выбирается по имени устройства (ELM/OBD/VGate - ELM, остальные - SLCAN).
 */
final class BtCanLink extends CanLink {
    static final int MODE_SLCAN = 1;
    static final int MODE_ELM = 2;
    static final int MODE_AUTO = 3;

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final BluetoothDevice dev;
    private int mode;
    private BluetoothSocket sock;
    private InputStream in;
    private OutputStream out;
    private volatile boolean open = false;
    private final AtomicBoolean closedNotified = new AtomicBoolean(false);
    private Thread readerTh;
    private Thread dispatchTh;

    // --- ELM state
    private final BlockingQueue<String> lineQ = new LinkedBlockingQueue<String>(2048);
    private volatile boolean txnActive = false;
    private volatile boolean monitoring = false;
    private volatile boolean lastExt = true;
    private int elmDivisor = 1;
    private final List<String> txnLines = new ArrayList<String>();
    private final Object txnLock = new Object();
    private final Object sendLock = new Object();
    private final AtomicBoolean resuming = new AtomicBoolean(false);

    BtCanLink(BluetoothDevice dev, int mode, Events ev) {
        super(ev);
        this.dev = dev;
        this.mode = mode;
    }

    @SuppressLint("MissingPermission")
    private String devName() {
        try {
            String n = dev.getName();
            return n == null ? "" : n;
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    String name() {
        String kind = mode == MODE_ELM ? "ELM327" : "SLCAN";
        String dn = devName();
        return "Bluetooth " + (dn.length() > 0 ? dn : dev.getAddress()) + " (" + kind + ")";
    }

    private void writeRaw(byte[] b) throws IOException {
        out.write(b);
        out.flush();
    }

    private void writeStr(String s) throws IOException {
        writeRaw(s.getBytes("UTF-8"));
    }

    private static String slcanCode(int bitrate) {
        switch (bitrate) {
            case 10000: return "S0";
            case 20000: return "S1";
            case 50000: return "S2";
            case 100000: return "S3";
            case 125000: return "S4";
            case 250000: return "S5";
            case 500000: return "S6";
            case 800000: return "S7";
            case 1000000: return "S8";
            default: throw new IllegalArgumentException("SLCAN: скорость " + bitrate + " бит/с не поддерживается (нужна одна из 10к..1М)");
        }
    }

    @Override
    void start(int bitrate) throws Exception {
        String dn = devName();
        if (mode == MODE_AUTO) {
            String low = dn.toLowerCase(Locale.US);
            mode = (low.contains("elm") || low.contains("obd") || low.contains("vgate") || low.contains("v-link"))
                    ? MODE_ELM : MODE_SLCAN;
            AppLog.i("BT", "AUTO: устройство \"" + dn + "\" -> режим " + (mode == MODE_ELM ? "ELM327" : "SLCAN"));
        }
        if (mode == MODE_ELM) {
            elmDivisor = elmDivisorFor(bitrate);   // бросит исключение для 1 Мбит/с и т.п. - до открытия сокета
        }
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) throw new IOException("Bluetooth не поддерживается на этом устройстве");
        try {
            ad.cancelDiscovery();
        } catch (Exception ignored) {
        }
        AppLog.i("BT", "подключение SPP к " + dn + " " + dev.getAddress() + ", режим=" + (mode == MODE_ELM ? "ELM" : "SLCAN"));
        sock = dev.createRfcommSocketToServiceRecord(SPP_UUID);
        sock.connect();
        in = sock.getInputStream();
        out = sock.getOutputStream();
        open = true;
        if (mode == MODE_ELM) startElm(bitrate);
        else startSlcan(bitrate);
    }

    // ------------------------------------------------------------------ SLCAN

    private void startSlcan(int bitrate) throws Exception {
        String code;
        try {
            code = slcanCode(bitrate);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage());
        }
        writeStr("\rC\r");
        Thread.sleep(60);
        writeStr(code + "\r");
        Thread.sleep(60);
        writeStr("O\r");
        running = true;
        readerTh = new Thread(new Runnable() {
            @Override public void run() { slcanReadLoop(); }
        }, "bt-slcan-rx");
        readerTh.setDaemon(true);
        readerTh.start();
        AppLog.i("BT", "SLCAN запущен: " + code + " (" + bitrate + " бит/с)");
    }

    private void slcanReadLoop() {
        byte[] buf = new byte[512];
        StringBuilder sb = new StringBuilder();
        try {
            while (open) {
                int n = in.read(buf);
                if (n < 0) break;
                for (int i = 0; i < n; i++) {
                    char ch = (char) (buf[i] & 0xFF);
                    if (ch == '\r' || ch == '\n') {
                        if (sb.length() > 0) {
                            parseSlcan(sb.toString());
                            sb.setLength(0);
                        }
                    } else if (ch != 7) {
                        if (sb.length() < 64) sb.append(ch);
                    }
                }
            }
        } catch (IOException e) {
            if (running) AppLog.i("BT", "SLCAN чтение прервано: " + e);
        }
        running = false;
        notifyClosed("остановлено");
    }

    private void parseSlcan(String s) {
        if (s.length() < 2) return;
        try {
            char k = s.charAt(0);
            if (k == 'T') {
                int id = (int) Long.parseLong(s.substring(1, 9), 16);
                int dlc = Character.digit(s.charAt(9), 16);
                byte[] d = new byte[8];
                for (int i = 0; i < dlc && i < 8; i++) d[i] = (byte) Integer.parseInt(s.substring(10 + 2 * i, 12 + 2 * i), 16);
                ev.onFrame(new CanFrame(id & 0x1FFFFFFF, true, d, System.currentTimeMillis()));
            } else if (k == 't') {
                int id = Integer.parseInt(s.substring(1, 4), 16);
                int dlc = Character.digit(s.charAt(4), 16);
                byte[] d = new byte[8];
                for (int i = 0; i < dlc && i < 8; i++) d[i] = (byte) Integer.parseInt(s.substring(5 + 2 * i, 7 + 2 * i), 16);
                ev.onFrame(new CanFrame(id, false, d, System.currentTimeMillis()));
            }
        } catch (Exception ignored) {
        }
    }

    private void slcanSend(CanFrame f) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(f.ext ? 'T' : 't');
        sb.append(f.ext ? String.format(Locale.US, "%08X", f.id) : String.format(Locale.US, "%03X", f.id));
        sb.append(8);
        for (int i = 0; i < 8; i++) sb.append(String.format(Locale.US, "%02X", f.data[i] & 0xFF));
        sb.append('\r');
        writeStr(sb.toString());
    }

    // ------------------------------------------------------------------ ELM327

    private static int elmDivisorFor(int bitrate) throws IOException {
        if (bitrate == 1000000 || bitrate > 500000) {
            throw new IOException("ELM327 не поддерживает " + bitrate + " бит/с: у ELM327 скорости только 500000/n "
                    + "(максимум 500 кбит/с). Для шины 1 Мбит/с нужен SLCAN/PCAN/Systec-адаптер; здесь выберите скорость 500 Кб или ниже.");
        }
        if (bitrate <= 0 || 500000 % bitrate != 0) {
            throw new IOException("ELM327 не поддерживает скорость " + bitrate + " бит/с (только 500000/n: 500к, 250к, 125к, 100к...)");
        }
        int d = 500000 / bitrate;
        if (d < 1 || d > 64) throw new IOException("ELM327: делитель вне диапазона 1..64 для " + bitrate);
        return d;
    }

    private void startElm(int bitrate) throws Exception {
        AppLog.i("BT", "ELM старт: скорость " + bitrate + ", делитель ATPB=" + elmDivisor);
        dispatchTh = new Thread(new Runnable() {
            @Override public void run() { elmDispatchLoop(); }
        }, "bt-elm-dispatch");
        dispatchTh.setDaemon(true);
        dispatchTh.start();
        readerTh = new Thread(new Runnable() {
            @Override public void run() { elmReadLoop(); }
        }, "bt-elm-rx");
        readerTh.setDaemon(true);
        readerTh.start();
        Thread.sleep(150); // дать адаптеру проснуться после SPP-подключения

        String banner = cmdElm("AT WS", 2500);
        AppLog.i("BT", "ELM баннер: " + banner.replace("\n", " / "));
        if (banner.trim().length() == 0) {
            throw new IOException("ELM327 не отвечает на AT WS (это не ELM-адаптер или он не сопряжён как SPP?)");
        }
        // инициализация - по can327 (драйвер ядра Linux): сброс параметров, без автоформатирования ISO, мониторинг
        String[] init = {
                "AT PP FF OFF", "AT M0", "AT AL", "AT BI", "AT CAF0", "AT CFC0", "AT CF 000", "AT CM 000",
                "AT E1", "AT H1", "AT L0", "AT SH 7DF", "AT ST FF", "AT AT0", "AT D1", "AT S1", "AT TP B"
        };
        for (String c : init) cmdElm(c, 1200);
        cmdElm("ATPB 60 " + String.format(Locale.US, "%02X", elmDivisor), 1200); // EFF-отправка, переменный DLC, приём SFF+EFF
        lastExt = true;
        cmdElm("AT R1", 1200);
        cmdElm("AT CSM0", 1200);
        running = true;
        startMonitoring();
        AppLog.i("BT", "ELM запущен (ATMA), скорость " + bitrate);
    }

    private void elmReadLoop() {
        byte[] buf = new byte[512];
        StringBuilder sb = new StringBuilder();
        try {
            while (open) {
                int n = in.read(buf);
                if (n < 0) break;
                for (int i = 0; i < n; i++) {
                    char c = (char) (buf[i] & 0xFF);
                    if (c == '>') {
                        if (sb.length() > 0) {
                            lineQ.offer(sb.toString().trim());
                            sb.setLength(0);
                        }
                        lineQ.offer(">");
                    } else if (c == '\r' || c == '\n') {
                        if (sb.length() > 0) {
                            lineQ.offer(sb.toString().trim());
                            sb.setLength(0);
                        }
                    } else if (c >= 32 && sb.length() < 256) {
                        sb.append(c);
                    }
                }
            }
        } catch (IOException e) {
            if (running) AppLog.i("BT", "ELM чтение прервано: " + e);
        }
        running = false;
        notifyClosed("остановлено");
    }

    private void elmDispatchLoop() {
        while (open) {
            String line;
            try {
                line = lineQ.poll(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                continue;
            }
            if (line == null) continue;
            if (txnActive) {
                synchronized (txnLock) {
                    txnLines.add(line);
                    txnLock.notifyAll();
                }
                continue;
            }
            if (">".equals(line)) continue;
            if (line.contains("BUFFER FULL")) {
                monitoring = false;
                AppLog.i("BT", "ELM: BUFFER FULL - адаптер вышел из мониторинга, возобновляю ATMA");
                if (resuming.compareAndSet(false, true)) {
                    new Thread(new Runnable() {
                        @Override public void run() {
                            try {
                                startMonitoring();
                            } catch (Exception ignored) {
                            }
                            resuming.set(false);
                        }
                    }, "bt-elm-resume").start();
                }
                continue;
            }
            CanFrame f = parseElmFrame(line);
            if (f != null) ev.onFrame(f);
        }
    }

    private void beginTxn() {
        synchronized (txnLock) {
            txnLines.clear();
        }
        txnActive = true;
    }

    private boolean waitPrompt(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (txnLock) {
            while (System.currentTimeMillis() < deadline) {
                if (txnLines.contains(">")) return true;
                try {
                    txnLock.wait(100);
                } catch (InterruptedException e) {
                    return false;
                }
            }
            return txnLines.contains(">");
        }
    }

    private void endTxn() {
        txnActive = false;
        synchronized (txnLock) {
            txnLock.notifyAll();
        }
    }

    /** Команда ELM с ожиданием приглашения '>'. Возвращает полученные строки через перевод строки. */
    private String cmdElm(String cmd, long timeoutMs) throws IOException {
        synchronized (sendLock) {
            return cmdElmLocked(cmd, timeoutMs);
        }
    }

    private String cmdElmLocked(String cmd, long timeoutMs) throws IOException {
        beginTxn();
        writeStr(cmd + "\r");
        boolean ok = waitPrompt(timeoutMs);
        List<String> copy;
        synchronized (txnLock) {
            copy = new ArrayList<String>(txnLines);
        }
        endTxn();
        StringBuilder sb = new StringBuilder();
        for (String l : copy) {
            if (">".equals(l)) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(l);
        }
        AppLog.i("BT", "ELM> " + cmd + (ok ? "" : " (нет '>')") + " -> " + sb.toString().replace("\n", " / "));
        return sb.toString();
    }

    private void kickIntoCmdMode() throws IOException {
        if (!monitoring) return;
        beginTxn();
        writeStr("y"); // dummy-символ выбивает ELM из ATMA в командный режим (как в can327)
        waitPrompt(900);
        endTxn();
        monitoring = false;
    }

    private void startMonitoring() throws IOException {
        synchronized (sendLock) {
            beginTxn();
            writeStr("ATMA\r");
            waitPrompt(900);
            endTxn();
            monitoring = true;
        }
    }

    private static CanFrame parseElmFrame(String line) {
        try {
            String[] p = line.trim().split("\\s+");
            if (p.length >= 6 && p[0].length() == 2 && p[1].length() == 2 && p[2].length() == 2 && p[3].length() == 2
                    && p[4].length() == 1 && Character.digit(p[4].charAt(0), 16) >= 0) {
                // EFF: "12 34 56 78 8 DE AD ..."
                long raw = Long.parseLong(p[0] + p[1] + p[2] + p[3], 16);
                int dlc = Character.digit(p[4].charAt(0), 16);
                byte[] d = decodeHexParts(p, 5, dlc);
                if (d == null) return null;
                return new CanFrame((int) (raw & 0x1FFFFFFFL), true, d, System.currentTimeMillis());
            }
            if (p.length >= 3 && p[0].length() == 3 && p[1].length() == 1 && Character.digit(p[1].charAt(0), 16) >= 0) {
                int id = Integer.parseInt(p[0], 16);
                int dlc = Character.digit(p[1].charAt(0), 16);
                byte[] d = decodeHexParts(p, 2, dlc);
                if (d == null) return null;
                return new CanFrame(id, false, d, System.currentTimeMillis());
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static byte[] decodeHexParts(String[] p, int from, int dlc) {
        StringBuilder h = new StringBuilder();
        for (int i = from; i < p.length; i++) h.append(p[i]);
        if (h.length() < dlc * 2) return null;
        byte[] d = new byte[8];
        for (int i = 0; i < dlc && i < 8; i++) {
            d[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        }
        return d;
    }

    private void elmSend(CanFrame f) throws Exception {
        synchronized (sendLock) {
            if (f.ext != lastExt) {
                kickIntoCmdMode();
                String cfg = f.ext ? "ATPB 60 " : "ATPB E0 ";
                cmdElmLocked(cfg + String.format(Locale.US, "%02X", elmDivisor), 1200);
                lastExt = f.ext;
            } else {
                kickIntoCmdMode();
            }
            if (f.ext) cmdElmLocked("ATSH" + String.format(Locale.US, "%08X", f.id & 0x1FFFFFFF), 1200);
            else cmdElmLocked("ATSH" + String.format(Locale.US, "%03X", f.id & 0x7FF), 1200);
            StringBuilder data = new StringBuilder();
            for (int i = 0; i < 8; i++) data.append(String.format(Locale.US, "%02X", f.data[i] & 0xFF));
            String resp = cmdElmLocked(data.toString(), 1800);
            if (resp.contains("BUFFER FULL")) AppLog.i("BT", "ELM: BUFFER FULL при отправке");
            startMonitoring();
        }
    }

    // ------------------------------------------------------------------ общее

    private void notifyClosed(String why) {
        if (closedNotified.compareAndSet(false, true)) ev.onClosed(why);
    }

    @Override
    void send(CanFrame f) throws Exception {
        if (!running || sock == null) throw new IOException("Bluetooth-адаптер не запущен");
        if (mode == MODE_ELM) elmSend(f);
        else slcanSend(f);
    }

    @Override
    void stop() {
        running = false;
        open = false;
        boolean wasElm = mode == MODE_ELM;
        try {
            if (sock != null && out != null) {
                if (!wasElm) writeStr("C\r");
            }
        } catch (Exception ignored) {
        }
        try {
            if (sock != null) sock.close();
        } catch (Exception ignored) {
        }
        sock = null;
    }
}
