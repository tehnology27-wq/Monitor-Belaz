package ru.monitor.belaz;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * PEAK PCAN-USB (0c72:000c), собственный USB-протокол адаптера (по описанию в драйвере ядра Linux peak_usb/pcan_usb.c).
 * Командные блоки по 16 байт: [0] - группа, [1] - номер, [2..15] - аргументы; конечные точки: команды 0x01/0x81, кадры 0x02/0x82.
 * Генератор SJA1000 на 8 МГц, скорость задаётся значениями BTR0/BTR1.
 */
final class PcanUsbLink extends CanLink {
    private static final int EP_CMD_OUT = 0x01;
    private static final int EP_CMD_IN = 0x81;
    private static final int EP_MSG_OUT = 0x02;
    private static final int EP_MSG_IN = 0x82;

    private static final int G_BITRATE = 0x01;
    private static final int G_BUS = 0x03;
    private static final int G_SN = 0x06;
    private static final int G_REGISTER = 0x09;
    private static final int GET = 1;
    private static final int SET = 2;

    private final UsbManager mgr;
    private final UsbDevice dev;
    private UsbDeviceConnection conn;
    private final List<UsbInterface> claimed = new ArrayList<UsbInterface>();
    private UsbEndpoint cmdOut;
    private UsbEndpoint cmdIn;
    private UsbEndpoint msgOut;
    private UsbEndpoint msgIn;
    private Thread th;
    private int txCount = 0;
    private String serial = "";

    PcanUsbLink(UsbManager mgr, UsbDevice dev, Events ev) {
        super(ev);
        this.mgr = mgr;
        this.dev = dev;
    }

    @Override
    String name() {
        return "PCAN-USB" + serial;
    }

    /** BTR0BTR1 для SJA1000 при 8 МГц (стандартные значения PEAK). */
    static int btr(int bitrate) {
        switch (bitrate) {
            case 1000000: return 0x0014;
            case 800000: return 0x0016;
            case 500000: return 0x001C;
            case 250000: return 0x011C;
            case 125000: return 0x031C;
            case 100000: return 0x432F;
            case 50000: return 0x472F;
            case 20000: return 0x532F;
            case 10000: return 0x672F;
            default: return -1;
        }
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n && i < b.length; i++) sb.append(String.format("%02X ", b[i] & 0xFF));
        return sb.toString().trim();
    }

    private int badPackets = 0;

    private void findEndpoints() throws IOException {
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface it = dev.getInterface(i);
            boolean used = false;
            for (int e = 0; e < it.getEndpointCount(); e++) {
                UsbEndpoint ep = it.getEndpoint(e);
                int a = ep.getAddress();
                if (a == EP_CMD_OUT) {
                    cmdOut = ep;
                    used = true;
                } else if (a == EP_CMD_IN) {
                    cmdIn = ep;
                    used = true;
                } else if (a == EP_MSG_OUT) {
                    msgOut = ep;
                    used = true;
                } else if (a == EP_MSG_IN) {
                    msgIn = ep;
                    used = true;
                }
            }
            if (used) {
                if (!conn.claimInterface(it, true)) throw new IOException("claimInterface не удался");
                claimed.add(it);
            }
        }
        AppLog.i("PCAN", "конечные точки: cmdOut=" + (cmdOut != null) + " cmdIn=" + (cmdIn != null)
                + " msgOut=" + (msgOut != null) + " msgIn=" + (msgIn != null) + ", интерфейсов занято " + claimed.size());
        if (cmdOut == null || cmdIn == null || msgOut == null || msgIn == null) {
            throw new IOException("У адаптера нет ожидаемых конечных точек PCAN-USB (01/81/02/82)");
        }
    }

    /** Команда: 16 байт, ответ (если есть) вычитывается и возвращается; null - ответа нет. */
    private byte[] cmd(int group, int num, int... args) throws IOException {
        byte[] b = new byte[16];
        b[0] = (byte) group;
        b[1] = (byte) num;
        for (int i = 0; i < args.length && i < 14; i++) b[2 + i] = (byte) args[i];
        int n = conn.bulkTransfer(cmdOut, b, 16, 1000);
        if (n < 0) {
            AppLog.i("PCAN", "команда " + hex(b, 16) + " - ошибка записи");
            throw new IOException("Ошибка записи команды в PCAN-USB");
        }
        byte[] r = new byte[16];
        int k = conn.bulkTransfer(cmdIn, r, 16, num == GET ? 1000 : 100);
        AppLog.i("PCAN", "команда " + hex(b, 16) + " -> ответ " + (k > 0 ? hex(r, k) : "нет"));
        return k > 0 ? r : null;
    }

    @Override
    void start(int bitrate) throws Exception {
        int bt = btr(bitrate);
        if (bt < 0) throw new IOException("PCAN-USB: скорость " + bitrate + " бит/с не поддерживается");
        conn = mgr.openDevice(dev);
        if (conn == null) throw new IOException("Не удалось открыть USB-устройство (нет разрешения?)");
        findEndpoints();
        byte[] sn = cmd(G_SN, GET);
        if (sn != null) {
            long v = (sn[2] & 0xFFL) | ((sn[3] & 0xFFL) << 8) | ((sn[4] & 0xFFL) << 16) | ((sn[5] & 0xFFL) << 24);
            serial = " №" + Long.toHexString(v).toUpperCase();
        }
        // шина выключена, контроллер в режиме INIT, затем скорость и включение
        cmd(G_BUS, SET, 0);
        cmd(G_REGISTER, SET, 0, 1);
        cmd(G_BITRATE, SET, bt & 0xFF, (bt >> 8) & 0xFF);   // arg0 = BTR1, arg1 = BTR0
        cmd(G_BUS, SET, 1);
        Thread.sleep(10);
        running = true;
        th = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop();
            }
        }, "pcan-rx");
        th.setDaemon(true);
        th.start();
    }

    private void readLoop() {
        byte[] buf = new byte[64];
        while (running) {
            int n = conn.bulkTransfer(msgIn, buf, buf.length, 100);
            if (n < 2) continue;
            try {
                decode(buf, n);
            } catch (RuntimeException e) {
                AppLog.once("PCAN", "Ошибка разбора пакета " + hex(buf, n), e);
            }
        }
        ev.onClosed("остановлено");
    }

    private void decode(byte[] b, int n) {
        int cnt = b[1] & 0xFF;
        if (cnt > 20 && badPackets++ < 20) AppLog.i("PCAN", "подозрительный пакет: " + hex(b, n));
        int p = 2;
        int tsIdx = 0;
        for (int r = 0; r < cnt && p < n; r++) {
            int sl = b[p++] & 0xFF;
            if ((sl & 0x40) != 0) {
                // служебная запись: f, n, [метка времени], данные
                int recLen = sl & 0x0F;
                if (p + 2 > n) return;
                int f = b[p] & 0xFF;
                p += 2;
                if ((sl & 0x80) != 0) {
                    p += tsIdx == 0 ? 2 : 1;
                    tsIdx++;
                }
                if (f == 2) recLen = 2;
                else if (f == 3) recLen = 1;
                if (p + recLen > n) return;
                p += recLen;
            } else {
                int dlc = Math.min(8, sl & 0x0F);
                boolean ext = (sl & 0x20) != 0;
                boolean rtr = (sl & 0x10) != 0;
                long w;
                int id;
                if (ext) {
                    if (p + 4 > n) return;
                    w = (b[p] & 0xFFL) | ((b[p + 1] & 0xFFL) << 8) | ((b[p + 2] & 0xFFL) << 16) | ((b[p + 3] & 0xFFL) << 24);
                    p += 4;
                    id = (int) ((w >> 3) & 0x1FFFFFFFL);
                } else {
                    if (p + 2 > n) return;
                    w = (b[p] & 0xFFL) | ((b[p + 1] & 0xFFL) << 8);
                    p += 2;
                    id = (int) (w >> 5);
                }
                boolean srr = (w & 1) != 0;
                p += tsIdx == 0 ? 2 : 1;
                tsIdx++;
                byte[] d = new byte[8];
                if (!rtr) {
                    if (p + dlc > n) return;
                    System.arraycopy(b, p, d, 0, dlc);
                    p += dlc;
                }
                if (srr) p++;
                if (!rtr && !srr) ev.onFrame(new CanFrame(id, ext, d, System.currentTimeMillis()));
            }
        }
    }

    @Override
    void send(CanFrame f) throws Exception {
        if (!running) throw new IOException("Адаптер не запущен");
        byte[] b = new byte[64];
        b[0] = 2;
        b[1] = 1;
        b[2] = (byte) (8 | (f.ext ? 0x20 : 0));
        int p = 3;
        if (f.ext) {
            int w = f.id << 3;
            b[p++] = (byte) w;
            b[p++] = (byte) (w >> 8);
            b[p++] = (byte) (w >> 16);
            b[p++] = (byte) (w >> 24);
        } else {
            int w = f.id << 5;
            b[p++] = (byte) w;
            b[p++] = (byte) (w >> 8);
        }
        System.arraycopy(f.data, 0, b, p, Math.min(8, f.data.length));
        b[63] = (byte) (txCount++ & 0xFF);
        int n = conn.bulkTransfer(msgOut, b, 64, 1000);
        if (n < 0) throw new IOException("Ошибка передачи USB");
    }

    @Override
    void stop() {
        running = false;
        try {
            if (th != null) th.join(500);
        } catch (InterruptedException ignored) {
        }
        try {
            if (conn != null && cmdOut != null) {
                cmd(G_BUS, SET, 0);
                cmd(G_REGISTER, SET, 0, 1);
            }
        } catch (Exception ignored) {
        }
        if (conn != null) {
            for (UsbInterface i : claimed) conn.releaseInterface(i);
            conn.close();
        }
        conn = null;
    }
}
