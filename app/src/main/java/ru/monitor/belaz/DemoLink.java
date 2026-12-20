package ru.monitor.belaz;

/** Демонстрационный источник: синтетические кадры в формате прибора. Ничего не передаёт в шину. */
final class DemoLink extends CanLink {
    private Thread th;

    DemoLink(Events ev) {
        super(ev);
    }

    @Override
    String name() {
        return "Демо";
    }

    @Override
    void start(int bitrate) {
        running = true;
        th = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "demo");
        th.setDaemon(true);
        th.start();
    }

    private static byte[] pack(int w0, int w1, int w2, int w3) {
        byte[] d = new byte[8];
        d[0] = (byte) w0;
        d[7] = (byte) (w0 >> 8);
        d[1] = (byte) w1;
        d[2] = (byte) (w1 >> 8);
        d[3] = (byte) w2;
        d[4] = (byte) (w2 >> 8);
        d[5] = (byte) w3;
        d[6] = (byte) (w3 >> 8);
        return d;
    }

    private void emit(int id, byte[] d) {
        ev.onFrame(new CanFrame(id, true, d, System.currentTimeMillis()));
    }

    private void loop() {
        long n = 0;
        while (running) {
            double t = n * 0.1;
            for (int side = 0; side < 2; side++) {
                int base = side == 0 ? Telemetry.LEFT : Telemetry.RIGHT;
                double ph = side * 0.8;
                int rpmDiv = (int) (6248076 / (1100 + 300 * Math.sin(t * 0.3 + ph)));
                emit(base + 0x1000, pack((int) (1500 + 400 * Math.sin(t + ph)), rpmDiv, 120, (int) (2400 + 300 * Math.sin(t))));
                emit(base + 0x2000, pack((int) (800 + 200 * Math.sin(t)), (int) (400 + 300 * Math.sin(t * 0.5 + ph)), 30, (int) (1500 + 900 * Math.sin(t + ph))));
                emit(base + 0x3000, pack(500, 700, 40, (int) (1200 + 600 * Math.sin(t * 0.7))));
                emit(base + 0x4000, pack((int) (3000 + 500 * Math.sin(t)), 250, 260, (int) (6500 + 500 * Math.sin(t * 0.4))));
                emit(base + 0x5000, pack(100, 120, 20, 0));
                emit(base + 0x6000, pack(50, 60, 0, 0));
                byte[] v = new byte[8];
                v[1] = (byte) (2100 & 0xFF);
                v[2] = (byte) (2100 >> 8);
                v[3] = (byte) (1500 & 0xFF);
                v[4] = (byte) (1500 >> 8);
                emit(base + 0x7000, v);
                byte[] lg = new byte[8];
                lg[3] = (byte) 0x44;
                lg[4] = 0;
                lg[5] = (byte) 0x30;
                emit(base, lg);
            }
            byte[] c1 = new byte[8];
            int temp = (int) ((24 + 2 * Math.sin(t * 0.1)) * 4);
            c1[1] = (byte) temp;
            c1[2] = (byte) (temp >> 8);
            c1[3] = (byte) (n & 0xFF);
            c1[4] = (byte) ((n >> 8) & 0xFF);
            emit(Telemetry.CAB_TEMP, c1);
            byte[] c2 = new byte[8];
            c2[1] = (byte) 0xA5;
            c2[2] = (byte) 0x5A;
            c2[3] = 0x10;
            c2[4] = 0x02;
            emit(Telemetry.CAB_STATE, c2);
            byte[] c3 = new byte[8];
            c3[1] = 0x0F;
            c3[3] = 0x05;
            emit(Telemetry.CAB_IO, c3);
            n++;
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                break;
            }
        }
        ev.onClosed("демо остановлено");
    }

    @Override
    void send(CanFrame f) {
        // демо: ничего не отправляем
    }

    @Override
    void stop() {
        running = false;
        if (th != null) th.interrupt();
    }
}
