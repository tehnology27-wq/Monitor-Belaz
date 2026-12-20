package ru.monitor.belaz;

/** Общий интерфейс источника кадров CAN (USB-адаптер, демо, воспроизведение записи). */
abstract class CanLink {
    interface Events {
        void onFrame(CanFrame f);

        void onClosed(String why);
    }

    protected final Events ev;
    protected volatile boolean running = false;

    CanLink(Events ev) {
        this.ev = ev;
    }

    abstract String name();

    abstract void start(int bitrate) throws Exception;

    abstract void send(CanFrame f) throws Exception;

    abstract void stop();

    boolean isRunning() {
        return running;
    }

    /** Разбор бодрейта "1 Мб" / "500 Кб" в бит/с. */
    static int parseBitrate(String s) {
        try {
            String t = s.trim();
            int i = 0;
            while (i < t.length() && Character.isDigit(t.charAt(i))) i++;
            int n = Integer.parseInt(t.substring(0, i));
            if (t.contains("Мб") || t.toLowerCase().contains("mb")) return n * 1000000;
            return n * 1000;
        } catch (Exception e) {
            return 1000000;
        }
    }
}
