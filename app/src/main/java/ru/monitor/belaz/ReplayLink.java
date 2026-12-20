package ru.monitor.belaz;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Воспроизведение записи обмена (canlog_*.csv, candump, timeline.txt) с исходным темпом. Передача отключена. */
final class ReplayLink extends CanLink {
    private static final Pattern RE_TL = Pattern.compile(
            "^(\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d)(?:\\.(\\d+))?\\s+CAN\\s+RX\\s+id=(\\w+)\\s+\\w+\\s+(?:RTR\\s+)?dlc=\\d+\\s+data=(\\w*)");
    private static final Pattern RE_CSV = Pattern.compile("^(\\d+\\.\\d+),RX,(\\w+),\\d,\\d,\\d+,(\\w*),");
    private static final Pattern RE_DUMP = Pattern.compile("^\\((\\d+\\.\\d+)\\)\\s+\\w+\\s+(\\w+)#(\\w*)");

    private final InputStream in;
    private final String label;
    private Thread th;

    ReplayLink(InputStream in, String label, Events ev) {
        super(ev);
        this.in = in;
        this.label = label;
    }

    @Override
    String name() {
        return "Запись " + label;
    }

    @Override
    void start(int bitrate) {
        running = true;
        th = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "replay");
        th.setDaemon(true);
        th.start();
    }

    private static byte[] hex(String h) {
        byte[] d = new byte[8];
        for (int i = 0; i < 8 && 2 * i + 2 <= h.length(); i++) {
            d[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        }
        return d;
    }

    private static double parseTime(String ymdhms, String frac) {
        // YYYY-MM-DD hh:mm:ss -> секунды от начала суток (достаточно для интервалов)
        double h = Integer.parseInt(ymdhms.substring(11, 13));
        double m = Integer.parseInt(ymdhms.substring(14, 16));
        double s = Integer.parseInt(ymdhms.substring(17, 19));
        double f = frac == null ? 0 : Double.parseDouble("0." + frac);
        return h * 3600 + m * 60 + s + f;
    }

    private void loop() {
        double t0 = -1;
        long w0 = 0;
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String ln;
            while (running && (ln = br.readLine()) != null) {
                double t;
                int id;
                byte[] d;
                try {
                    Matcher m = RE_TL.matcher(ln);
                    if (m.find()) {
                        t = parseTime(m.group(1), m.group(2));
                        id = (int) Long.parseLong(m.group(3), 16);
                        d = hex(m.group(4));
                    } else {
                        m = RE_CSV.matcher(ln);
                        if (!m.find()) m = RE_DUMP.matcher(ln);
                        if (!m.find(0)) continue;
                        t = Double.parseDouble(m.group(1));
                        id = (int) Long.parseLong(m.group(2), 16);
                        d = hex(m.group(3));
                    }
                } catch (Exception e) {
                    continue;
                }
                if (t0 < 0) {
                    t0 = t;
                    w0 = System.currentTimeMillis();
                }
                long due = w0 + (long) ((t - t0) * 1000);
                long wait = due - System.currentTimeMillis();
                if (wait > 2000) {
                    w0 -= wait - 50;
                    wait = 50;
                }
                if (wait > 0) Thread.sleep(wait);
                ev.onFrame(new CanFrame(id & 0x1FFFFFFF, true, d, System.currentTimeMillis()));
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            running = false;
            ev.onClosed("ошибка чтения записи: " + e.getMessage());
            return;
        }
        running = false;
        ev.onClosed("запись закончилась");
    }

    @Override
    void send(CanFrame f) {
        // воспроизведение: передача не выполняется
    }

    @Override
    void stop() {
        running = false;
        if (th != null) th.interrupt();
        try {
            in.close();
        } catch (Exception ignored) {
        }
    }
}
