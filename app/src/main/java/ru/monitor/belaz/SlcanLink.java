package ru.monitor.belaz;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;

/** CANable (и подобные) с прошивкой slcan: виртуальный COM-порт CDC ACM, текстовые команды. */
final class SlcanLink extends CanLink {
    private final UsbManager mgr;
    private final UsbDevice dev;
    private UsbDeviceConnection conn;
    private UsbInterface dataIf;
    private UsbInterface ctrlIf;
    private UsbEndpoint epIn;
    private UsbEndpoint epOut;
    private Thread th;

    SlcanLink(UsbManager mgr, UsbDevice dev, Events ev) {
        super(ev);
        this.mgr = mgr;
        this.dev = dev;
    }

    @Override
    String name() {
        return "SLCAN";
    }

    private static String code(int bitrate) {
        switch (bitrate) {
            case 10000: return "S0";
            case 20000: return "S1";
            case 50000: return "S2";
            case 100000: return "S3";
            case 125000: return "S4";
            case 250000: return "S5";
            case 500000: return "S6";
            case 800000: return "S7";
            default: return "S8";
        }
    }

    private void write(String s) throws IOException {
        byte[] b = s.getBytes();
        int n = conn.bulkTransfer(epOut, b, b.length, 1000);
        if (n < 0) throw new IOException("Ошибка записи в порт");
    }

    @Override
    void start(int bitrate) throws Exception {
        conn = mgr.openDevice(dev);
        if (conn == null) throw new IOException("Не удалось открыть USB-устройство (нет разрешения?)");
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface it = dev.getInterface(i);
            if (it.getInterfaceClass() == UsbConstants.USB_CLASS_COMM) ctrlIf = it;
            UsbEndpoint in = null;
            UsbEndpoint out = null;
            for (int e = 0; e < it.getEndpointCount(); e++) {
                UsbEndpoint ep = it.getEndpoint(e);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
                else out = ep;
            }
            if (in != null && out != null && dataIf == null) {
                dataIf = it;
                epIn = in;
                epOut = out;
            }
        }
        if (dataIf == null) throw new IOException("Не найден последовательный интерфейс");
        if (ctrlIf != null) conn.claimInterface(ctrlIf, true);
        if (!conn.claimInterface(dataIf, true)) throw new IOException("claimInterface не удался");
        int idx = ctrlIf != null ? ctrlIf.getId() : dataIf.getId();
        // 115200 8N1 и сигналы DTR/RTS
        byte[] lc = new byte[]{0x00, (byte) 0xC2, 0x01, 0x00, 0x00, 0x00, 0x08};
        conn.controlTransfer(0x21, 0x20, 0, idx, lc, 7, 500);
        conn.controlTransfer(0x21, 0x22, 0x03, idx, null, 0, 500);
        write("\rC\r");
        Thread.sleep(50);
        write(code(bitrate) + "\r");
        Thread.sleep(50);
        write("O\r");
        running = true;
        th = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop();
            }
        }, "slcan-rx");
        th.setDaemon(true);
        th.start();
    }

    private void readLoop() {
        byte[] buf = new byte[256];
        StringBuilder sb = new StringBuilder();
        while (running) {
            int n = conn.bulkTransfer(epIn, buf, buf.length, 100);
            if (n <= 0) continue;
            for (int i = 0; i < n; i++) {
                char ch = (char) (buf[i] & 0xFF);
                if (ch == '\r') {
                    parse(sb.toString());
                    sb.setLength(0);
                } else if (ch != '\n' && ch != 7) {
                    if (sb.length() < 64) sb.append(ch);
                }
            }
        }
        ev.onClosed("остановлено");
    }

    private void parse(String s) {
        if (s.length() < 2) return;
        char k = s.charAt(0);
        try {
            if (k == 'T') {
                int id = (int) Long.parseLong(s.substring(1, 9), 16);
                int dlc = Character.digit(s.charAt(9), 16);
                byte[] d = new byte[8];
                for (int i = 0; i < dlc && i < 8; i++) {
                    d[i] = (byte) Integer.parseInt(s.substring(10 + 2 * i, 12 + 2 * i), 16);
                }
                ev.onFrame(new CanFrame(id & 0x1FFFFFFF, true, d, System.currentTimeMillis()));
            } else if (k == 't') {
                int id = Integer.parseInt(s.substring(1, 4), 16);
                int dlc = Character.digit(s.charAt(4), 16);
                byte[] d = new byte[8];
                for (int i = 0; i < dlc && i < 8; i++) {
                    d[i] = (byte) Integer.parseInt(s.substring(5 + 2 * i, 7 + 2 * i), 16);
                }
                ev.onFrame(new CanFrame(id, false, d, System.currentTimeMillis()));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    void send(CanFrame f) throws Exception {
        if (!running) throw new IOException("Адаптер не запущен");
        StringBuilder sb = new StringBuilder();
        sb.append(f.ext ? 'T' : 't');
        sb.append(f.ext ? String.format("%08X", f.id) : String.format("%03X", f.id));
        sb.append(8);
        for (int i = 0; i < 8; i++) sb.append(String.format("%02X", f.data[i] & 0xFF));
        sb.append('\r');
        write(sb.toString());
    }

    @Override
    void stop() {
        running = false;
        try {
            if (th != null) th.join(500);
        } catch (InterruptedException ignored) {
        }
        try {
            if (conn != null) {
                write("C\r");
                if (dataIf != null) conn.releaseInterface(dataIf);
                if (ctrlIf != null) conn.releaseInterface(ctrlIf);
            }
        } catch (Exception ignored) {
        }
        if (conn != null) conn.close();
        conn = null;
    }
}
