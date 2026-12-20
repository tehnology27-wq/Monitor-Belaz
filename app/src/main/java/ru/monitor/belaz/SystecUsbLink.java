package ru.monitor.belaz;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;
import java.util.Locale;

/**
 * SYS TEC sysWORXX USB-CANmodul1/2 (VID 0878, PID 1101/1103/1104/1105/1121/1122/1123/1125/1145/1181...).
 * Это тот самый адаптер исходной программы (USBCAN32.dll, Ucan*). Протокол по открытому
 * Linux-драйверу systec_can.c: команды 8 байт на MSG_OUT, ответ 8 байт с MSG_IN,
 * кадры данных по 16 байт на DATA_OUT/DATA_IN, статус - interrupt IN (4 байта).
 * Конечные точки берутся по порядку дескрипторов интерфейса, как в драйвере ядра:
 * 0 DATA_OUT(bulk), 1 MSG_OUT(bulk), 2 DATA_IN(bulk), 3 MSG_IN(bulk), 4 STAT_IN(interrupt).
 * Канал всегда 0. На живом адаптере не проверено.
 */
final class SystecUsbLink extends CanLink {
    private static final int CMD_INITIALIZE = 1;
    private static final int CMD_SHUTDOWN = 4;
    private static final int CMD_RESET = 5;
    private static final int CMD_READEEPROM = 6;
    private static final int CMD_SETAMR = 11;
    private static final int CMD_SETACR = 12;
    private static final int CMD_SETCANMODE = 13;
    private static final int CMD_SETBAUDRATE_EX = 25;

    private static final int EE_RENUMTYP = 0x00;
    private static final int EE_PID = 0x03;
    private static final int EE_SERIALNR = 0x08;
    private static final int EE_DEVICENR = 0x0C;
    private static final int EE_STATUS_TIMEOUT = 0x11;

    private final UsbManager mgr;
    private final UsbDevice dev;
    private final Object cmdLock = new Object();
    private final Object sendLock = new Object();
    private UsbDeviceConnection conn;
    private UsbInterface intf;
    private UsbEndpoint dataOut;
    private UsbEndpoint msgOut;
    private UsbEndpoint dataIn;
    private UsbEndpoint msgIn;
    private UsbEndpoint statIn;
    private Thread th;
    private Thread statTh;
    private volatile boolean statLoggedFail = false;
    private int lastStatus = Integer.MIN_VALUE;
    private String serial = "";
    private boolean chan1Logged = false;

    SystecUsbLink(UsbManager mgr, UsbDevice dev, Events ev) {
        super(ev);
        this.mgr = mgr;
        this.dev = dev;
    }

    @Override
    String name() {
        return "Systec USB-CAN" + serial;
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n && i < b.length; i++) sb.append(String.format(Locale.US, "%02X ", b[i] & 0xFF));
        return sb.toString().trim();
    }

    private static void putBe32(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    private void findEndpoints() throws IOException {
        if (dev.getInterfaceCount() < 1) throw new IOException("У Systec-адаптера нет USB-интерфейсов");
        intf = dev.getInterface(0);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < intf.getEndpointCount(); i++) {
            UsbEndpoint ep = intf.getEndpoint(i);
            sb.append(String.format(Locale.US, " [%d]=%02X %s %s", i, ep.getAddress(),
                    ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK ? "bulk" :
                            ep.getType() == UsbConstants.USB_ENDPOINT_XFER_INT ? "int" : "?", 
                    ep.getDirection() == UsbConstants.USB_DIR_IN ? "IN" : "OUT"));
        }
        AppLog.i("SYSTEC", "конечные точки:" + sb);
        if (intf.getEndpointCount() < 5) {
            throw new IOException("У адаптера нет ожидаемых 5 конечных точек Systec (DATA/MSG/STAT). "
                    + "Возможно, модуль в загрузчике (bootloader), а не в рабочем режиме прошивки.");
        }
        dataOut = intf.getEndpoint(0);
        msgOut = intf.getEndpoint(1);
        dataIn = intf.getEndpoint(2);
        msgIn = intf.getEndpoint(3);
        statIn = intf.getEndpoint(4);
        if (!conn.claimInterface(intf, true)) throw new IOException("claimInterface не удался");
    }

    /** Команда адаптеру: 8 байт в MSG_OUT, ответ 8 байт из MSG_IN. null - ответа нет. */
    private byte[] cmd(int code, byte[] payload6) throws IOException {
        synchronized (cmdLock) {
            byte[] b = new byte[8];
            b[0] = (byte) code;
            if (payload6 != null) System.arraycopy(payload6, 0, b, 1, Math.min(6, payload6.length));
            // байт канала - всегда в позиции 6 (как в драйвере ядра: cmd_data[6] = chan_no)
            b[6] = 0;
            int n = conn.bulkTransfer(msgOut, b, 8, 1000);
            if (n < 0) throw new IOException("Systec: ошибка записи команды " + code);
            byte[] r = new byte[8];
            int k = conn.bulkTransfer(msgIn, r, 8, 1000);
            AppLog.i("SYSTEC", "команда " + hex(b, 8) + " -> " + (k > 0 ? hex(r, k) : "нет ответа"));
            return k > 0 ? r : null;
        }
    }

    private void cmdStrict(int code, byte[] payload6, String what) throws IOException {
        byte[] r = cmd(code, payload6);
        if (r == null) throw new IOException("Systec: нет ответа на команду " + what);
    }

    private int readEeprom(int addr) {
        try {
            byte[] p = new byte[6];
            p[0] = (byte) addr;
            byte[] r = cmd(CMD_READEEPROM, p);
            return r == null ? -1 : r[2] & 0xFF;
        } catch (Exception e) {
            AppLog.i("SYSTEC", "чтение EEPROM @" + addr + " не удалось: " + e.getMessage());
            return -1;
        }
    }

    /**
     * Регистр SETBAUDRATE_EX (baud_ex_reg из драйвера systec_can.c).
     * Тайминги подбираются перебором: точная скорость clock/(brp*totalTq),
     * точка выборки как можно ближе к 75% (в исходной программе BTR1=0x14 - тоже 75%),
     * при равной точке - большее число квантований.
     */
    static int baudExReg(int bitrate, int clock, boolean gen4, boolean fast) {
        int bestBrp = -1, bestSeg1 = 0, bestPh2 = 0, bestTotal = 0;
        double bestErr = 1e9;
        for (int total = 8; total <= 25; total++) {
            for (int ph2 = 1; ph2 <= 8; ph2++) {
                int seg1 = total - 1 - ph2;              // prop_seg + phase_seg1
                if (seg1 < 2 || seg1 > 16) continue;
                long den = (long) bitrate * total;
                if (den <= 0 || clock % den != 0) continue;
                long brpL = clock / den;
                int brpMax = gen4 ? 255 : 127;
                if (brpL < 1 || brpL > brpMax) continue;
                double sample = (1.0 + seg1) / total;
                double err = Math.abs(sample - 0.75);
                if (err < bestErr - 1e-9 || (Math.abs(err - bestErr) < 1e-9 && total > bestTotal)) {
                    bestErr = err;
                    bestTotal = total;
                    bestSeg1 = seg1;
                    bestPh2 = ph2;
                    bestBrp = (int) brpL;
                }
            }
        }
        if (bestBrp < 0) throw new IllegalArgumentException(
                "Systec: нет таймингов для " + bitrate + " бит/с при тактовой " + clock + " Гц");
        AppLog.i("SYSTEC", String.format(Locale.US,
                "тайминг: скорость=%d clock=%d gen4=%s brp=%d seg(prop+ph1)=%d ph2=%d totalTq=%d точка=%.1f%%",
                bitrate, clock, gen4, bestBrp, bestSeg1, bestPh2, bestTotal, (1.0 + bestSeg1) / bestTotal * 100));
        if (gen4) {
            int reg = (bestBrp - 1) & 0x3FF;
            reg |= ((bestSeg1 - 1) & 0xF) << 16;         // FIELD: phase1+prop-1
            reg |= ((bestPh2 - 1) & 0x7) << 20;
            reg |= 0x40000000;                            // Gen4 slow/fast marker (бит 30)
            if (fast) reg |= 0x80000000;                  // бит 31 - high performance (30 MHz)
            return reg;
        } else {
            int phase1 = Math.min(8, Math.max(1, bestSeg1 - 1));
            int prop = bestSeg1 - phase1;
            if (prop > 8) {
                prop = 8;
                phase1 = bestSeg1 - prop;
            }
            int reg = (bestPh2 - 1) & 0x7;
            reg |= ((phase1 - 1) & 0x7) << 4;
            reg |= ((prop - 1) & 0x7) << 8;
            reg |= ((bestBrp - 1) & 0x7F) << 16;
            return reg;
        }
    }

    @Override
    void start(int bitrate) throws Exception {
        AppLog.i("SYSTEC", String.format(Locale.US, "открытие %s, скорость %d бит/с", dev.getDeviceName(), bitrate));
        conn = mgr.openDevice(dev);
        if (conn == null) throw new IOException("Не удалось открыть USB-устройство (нет разрешения?)");
        try {
            findEndpoints();
            // серийник и номер устройства - только для журнала, не обязательны
            StringBuilder sn = new StringBuilder();
            boolean snOk = true;
            for (int i = 0; i < 4; i++) {
                int v = readEeprom(EE_SERIALNR + i);
                if (v < 0) snOk = false;
                else sn.append(String.format(Locale.US, "%02X", v));
            }
            int devNo = readEeprom(EE_DEVICENR);
            if (snOk) serial = " №" + sn + (devNo >= 0 ? "/" + devNo : "");
            AppLog.i("SYSTEC", "адаптер: " + name() + ", USB PID=" + String.format(Locale.US, "%04X", dev.getProductId()));

            cmdStrict(CMD_SHUTDOWN, null, "SHUTDOWN(0)");

            // продукт из EEPROM: бит0 - двухканальный, бит5 - поколение 4
            int pidLo = readEeprom(EE_PID);
            int pidHi = readEeprom(EE_PID + 1);
            int eepromPid = (pidLo < 0 ? 0 : pidLo) | ((pidHi < 0 ? 0 : pidHi) << 8);
            boolean gen4 = (eepromPid & 0x20) != 0;
            boolean fast = false;
            int clock = 48000000;
            if (gen4) {
                int renum = readEeprom(EE_RENUMTYP);
                fast = renum >= 0 && (renum & 0x04) != 0;
                clock = fast ? 30000000 : 24000000;
            }
            AppLog.i("SYSTEC", String.format(Locale.US,
                    "EEPROM PID=%04X gen4=%s fast=%s clock=%d dual=%s", eepromPid, gen4, fast, clock, (eepromPid & 1) != 0));

            int baudEx;
            try {
                baudEx = baudExReg(bitrate, clock, gen4, fast);
            } catch (IllegalArgumentException e) {
                throw new IOException(e.getMessage());
            }
            byte[] pBaud = new byte[6];
            putLe32(pBaud, 0, baudEx);
            cmdStrict(CMD_SETBAUDRATE_EX, pBaud, "SETBAUDRATE_EX");

            cmdStrict(CMD_RESET, null, "RESET(0)");

            byte[] pAmr = new byte[6];
            putBe32(pAmr, 0, 0xFFFFFFFF);
            cmdStrict(CMD_SETAMR, pAmr, "SETAMR");

            byte[] pAcr = new byte[6];
            putBe32(pAcr, 0, 0);
            cmdStrict(CMD_SETACR, pAcr, "SETACR");

            byte[] pMode = new byte[6];
            pMode[0] = 0; // NORMAL
            cmdStrict(CMD_SETCANMODE, pMode, "SETCANMODE");

            cmdStrict(CMD_INITIALIZE, null, "INITIALIZE(0)");

            // контрольный таймаут статуса из EEPROM - только для журнала/предупреждения
            long stTimeout = 0;
            boolean stOk = true;
            for (int i = 0; i < 4; i++) {
                int v = readEeprom(EE_STATUS_TIMEOUT + i);
                if (v < 0) stOk = false;
                else stTimeout |= (long) v << (8 * i);
            }
            if (stOk && stTimeout != 0) {
                AppLog.i("SYSTEC", "status_timeout=" + stTimeout + " мс (адаптер требует опроса STAT_IN; "
                        + "в Android interrupt-передачи недоступны штатно - пробуем bulkTransfer, см. журнал)");
            } else {
                AppLog.i("SYSTEC", "status_timeout=0 или не читается (контроль статуса выключен)");
            }

            running = true;
            th = new Thread(new Runnable() {
                @Override public void run() { readLoop(); }
            }, "systec-rx");
            th.setDaemon(true);
            th.start();
            statTh = new Thread(new Runnable() {
                @Override public void run() { statLoop(); }
            }, "systec-stat");
            statTh.setDaemon(true);
            statTh.start();
        } catch (Exception e) {
            running = false;
            try {
                if (conn != null) {
                    if (intf != null) conn.releaseInterface(intf);
                    conn.close();
                }
            } catch (Exception ignored) {
            }
            conn = null;
            throw e;
        }
    }

    private void statLoop() {
        byte[] buf = new byte[4];
        while (running) {
            int n;
            try {
                n = conn.bulkTransfer(statIn, buf, 4, 200);
            } catch (Throwable t) {
                n = -1;
            }
            if (n >= 4) {
                int st = ((buf[0] & 0xFF) << 24) | ((buf[1] & 0xFF) << 16) | ((buf[2] & 0xFF) << 8) | (buf[3] & 0xFF);
                if (st != lastStatus) {
                    lastStatus = st;
                    AppLog.i("SYSTEC", String.format(Locale.US, "статус %08X", st));
                }
            } else if (!statLoggedFail) {
                statLoggedFail = true;
                AppLog.i("SYSTEC", "STAT_IN через bulkTransfer не читается (n=" + n + ") - статус адаптера недоступен, "
                        + "приём/передача кадров от этого не зависят");
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void readLoop() {
        byte[] buf = new byte[512];
        while (running) {
            int n = conn.bulkTransfer(dataIn, buf, buf.length, 100);
            if (n < 16) continue;
            try {
                decode(buf, n);
            } catch (RuntimeException e) {
                AppLog.once("SYSTEC", "ошибка разбора пакета " + hex(buf, n), e);
            }
        }
        ev.onClosed("остановлено");
    }

    private void decode(byte[] b, int n) {
        for (int p = 0; p + 16 <= n; p += 16) {
            int format = b[p] & 0xFF;
            int dlc = Math.min(8, format & 0x0F);
            boolean ext = (format & 0x80) != 0;
            boolean rtr = (format & 0x40) != 0;
            boolean chan1 = (format & 0x10) != 0;
            int raw16 = ((b[p + 1] & 0xFF) << 8) | (b[p + 2] & 0xFF);
            if (raw16 == 0xFCFF && (format & 0x0F) != 0) continue;   // служебное сообщение метки времени
            if (chan1) {
                if (!chan1Logged) {
                    chan1Logged = true;
                    AppLog.i("SYSTEC", "кадры второго канала игнорируются (открыт только канал 0/CAN1)");
                }
                continue;
            }
            int id;
            byte[] d = new byte[8];
            if (ext) {
                int raw = ((b[p + 1] & 0xFF) << 24) | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 8) | (b[p + 4] & 0xFF);
                id = (raw >> 3) & 0x1FFFFFFF;
                System.arraycopy(b, p + 5, d, 0, dlc);
            } else {
                id = (raw16 >> 5) & 0x7FF;
                System.arraycopy(b, p + 3, d, 0, dlc);
            }
            if (!rtr) ev.onFrame(new CanFrame(id, ext, d, System.currentTimeMillis()));
        }
    }

    @Override
    void send(CanFrame f) throws Exception {
        synchronized (sendLock) {
            if (!running || conn == null) throw new IOException("Адаптер не запущен");
            byte[] b = new byte[16];
            int format = Math.min(8, f.data.length);
            if (f.ext) format |= 0x80;
            b[0] = (byte) format;
            if (f.ext) {
                putBe32(b, 1, f.id << 3);
                System.arraycopy(f.data, 0, b, 5, Math.min(8, f.data.length));
            } else {
                int raw = (f.id & 0x7FF) << 5;
                b[1] = (byte) (raw >> 8);
                b[2] = (byte) raw;
                System.arraycopy(f.data, 0, b, 3, Math.min(8, f.data.length));
            }
            int n = conn.bulkTransfer(dataOut, b, 16, 1000);
            if (n < 0) throw new IOException("Ошибка передачи USB (Systec)");
        }
    }

    @Override
    void stop() {
        running = false;
        try {
            if (th != null) th.join(500);
        } catch (InterruptedException ignored) {
        }
        try {
            if (conn != null && msgOut != null) cmdStrict(CMD_SHUTDOWN, null, "SHUTDOWN при остановке");
        } catch (Exception ignored) {
        }
        try {
            if (conn != null) {
                if (intf != null) conn.releaseInterface(intf);
                conn.close();
            }
        } catch (Exception ignored) {
        }
        conn = null;
    }
}
