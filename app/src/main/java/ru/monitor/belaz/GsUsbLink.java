package ru.monitor.belaz;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;

/** Адаптер gs_usb / candleLight (CANable с прошивкой candlelight). */
final class GsUsbLink extends CanLink {
    private static final int REQ_HOST_FORMAT = 0;
    private static final int REQ_BITTIMING = 1;
    private static final int REQ_MODE = 2;
    private static final int REQ_BT_CONST = 4;
    private static final int OUT = 0x41;   // host->device, vendor, interface
    private static final int IN = 0xC1;    // device->host, vendor, interface

    private final UsbManager mgr;
    private final UsbDevice dev;
    private UsbDeviceConnection conn;
    private UsbInterface intf;
    private UsbEndpoint epIn;
    private UsbEndpoint epOut;
    private Thread th;
    private int echo = 0;
    private int frameSize = 20;

    GsUsbLink(UsbManager mgr, UsbDevice dev, Events ev) {
        super(ev);
        this.mgr = mgr;
        this.dev = dev;
    }

    @Override
    String name() {
        return "gs_usb";
    }

    private static void le32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    private static int rd32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private int ctrl(int type, int req, int value, byte[] buf) {
        return conn.controlTransfer(type, req, value, intf.getId(), buf, buf == null ? 0 : buf.length, 1000);
    }

    @Override
    void start(int bitrate) throws Exception {
        conn = mgr.openDevice(dev);
        if (conn == null) throw new IOException("Не удалось открыть USB-устройство (нет разрешения?)");
        intf = null;
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface it = dev.getInterface(i);
            UsbEndpoint in = null;
            UsbEndpoint out = null;
            for (int e = 0; e < it.getEndpointCount(); e++) {
                UsbEndpoint ep = it.getEndpoint(e);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
                else out = ep;
            }
            if (in != null && out != null) {
                intf = it;
                epIn = in;
                epOut = out;
                break;
            }
        }
        if (intf == null) throw new IOException("Не найден интерфейс с bulk-конечными точками");
        if (!conn.claimInterface(intf, true)) throw new IOException("claimInterface не удался");

        byte[] hf = new byte[4];
        le32(hf, 0, 0x0000BEEF);
        conn.controlTransfer(OUT, REQ_HOST_FORMAT, 1, intf.getId(), hf, 4, 1000);

        int fclk = 48000000;
        int[] c = new int[]{1, 16, 1, 8, 4, 1, 1024, 1};
        byte[] bc = new byte[40];
        int n = conn.controlTransfer(IN, REQ_BT_CONST, 0, intf.getId(), bc, 40, 1000);
        if (n >= 40) {
            fclk = rd32(bc, 4);
            for (int i = 0; i < 8; i++) c[i] = rd32(bc, 8 + 4 * i);
        }
        int[] tm = timing(fclk, bitrate, c);
        byte[] bt = new byte[20];
        int tseg1 = tm[1];
        int prop = 1;
        int ph1 = Math.max(1, tseg1 - prop);
        le32(bt, 0, prop);
        le32(bt, 4, ph1);
        le32(bt, 8, tm[2]);
        le32(bt, 12, 1);
        le32(bt, 16, tm[0]);
        if (conn.controlTransfer(OUT, REQ_BITTIMING, 0, intf.getId(), bt, 20, 1000) < 0) {
            throw new IOException("Не удалось задать скорость шины");
        }
        byte[] mode = new byte[8];
        le32(mode, 0, 1);   // GS_CAN_MODE_START
        le32(mode, 4, 0);   // без флагов (без временных меток)
        if (conn.controlTransfer(OUT, REQ_MODE, 0, intf.getId(), mode, 8, 1000) < 0) {
            throw new IOException("Не удалось запустить канал CAN");
        }
        frameSize = 20;
        running = true;
        th = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop();
            }
        }, "gs_usb-rx");
        th.setDaemon(true);
        th.start();
    }

    /** Подбор делителя и сегментов: возвращает {brp, tseg1, tseg2}. */
    private static int[] timing(int fclk, int bitrate, int[] c) {
        int t1min = c[0], t1max = c[1], t2min = c[2], t2max = c[3], brpMin = c[5], brpMax = c[6], brpInc = Math.max(1, c[7]);
        for (int tq = 25; tq >= 8; tq--) {
            long den = (long) bitrate * tq;
            if (fclk % den != 0) continue;
            int brp = (int) (fclk / den);
            if (brp < brpMin || brp > brpMax || (brp - brpMin) % brpInc != 0) continue;
            int tseg1 = (int) Math.round(tq * 0.875) - 1;
            int tseg2 = tq - 1 - tseg1;
            if (tseg1 > t1max || tseg1 < t1min || tseg2 < t2min || tseg2 > t2max) continue;
            return new int[]{brp, tseg1, tseg2};
        }
        throw new IllegalStateException("Нет подходящих таймингов для " + bitrate + " бит/с при " + fclk + " Гц");
    }

    private void readLoop() {
        byte[] buf = new byte[512];
        String why = "остановлено";
        while (running) {
            int n = conn.bulkTransfer(epIn, buf, buf.length, 100);
            if (n < 0) {
                continue;
            }
            for (int off = 0; off + frameSize <= n; off += frameSize) {
                int echoId = rd32(buf, off);
                if (echoId != -1) continue;       // эхо своей передачи
                int canId = rd32(buf, off + 4);
                int dlc = buf[off + 8] & 0x0F;
                if ((canId & 0x40000000) != 0 || (canId & 0x20000000) != 0) continue;   // RTR и ошибки
                boolean ext = (canId & 0x80000000) != 0;
                byte[] d = new byte[8];
                System.arraycopy(buf, off + 12, d, 0, 8);
                if (dlc < 8) {
                    for (int i = dlc; i < 8; i++) d[i] = 0;
                }
                ev.onFrame(new CanFrame(canId & 0x1FFFFFFF, ext, d, System.currentTimeMillis()));
            }
        }
        ev.onClosed(why);
    }

    @Override
    void send(CanFrame f) throws Exception {
        if (!running) throw new IOException("Адаптер не запущен");
        byte[] b = new byte[20];
        le32(b, 0, (echo++) & 0x7FFFFFFF);
        le32(b, 4, f.id | (f.ext ? 0x80000000 : 0));
        b[8] = 8;
        b[9] = 0;
        b[10] = 0;
        b[11] = 0;
        System.arraycopy(f.data, 0, b, 12, Math.min(8, f.data.length));
        int n = conn.bulkTransfer(epOut, b, 20, 1000);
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
            if (conn != null && intf != null) {
                byte[] mode = new byte[8];
                conn.controlTransfer(OUT, REQ_MODE, 0, intf.getId(), mode, 8, 500);
                conn.releaseInterface(intf);
            }
        } catch (Exception ignored) {
        }
        if (conn != null) conn.close();
        conn = null;
    }
}
