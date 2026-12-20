package ru.monitor.belaz;

/** Кадр CAN. Программа БелАЗ использует только расширенные 29-битные кадры. */
final class CanFrame {
    final int id;
    final boolean ext;
    final byte[] data;
    final long t;

    CanFrame(int id, boolean ext, byte[] data, long t) {
        this.id = id;
        this.ext = ext;
        this.data = data;
        this.t = t;
    }

    /** Расширенный кадр из 8 байт (недостающие - нули). */
    static CanFrame of(int id, int... b) {
        byte[] d = new byte[8];
        for (int i = 0; i < 8 && i < b.length; i++) d[i] = (byte) b[i];
        return new CanFrame(id, true, d, System.currentTimeMillis());
    }

    String hex() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02X", data[i] & 0xFF));
        }
        return sb.toString();
    }
}
