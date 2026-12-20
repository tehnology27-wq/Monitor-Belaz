package ru.monitor.belaz;

import java.util.Calendar;

/** Команды Монитора. Данные и статусы - из protocol.json (tx_commands). Неуказанные байты - нули. */
final class Cmd {
    static final int VERIFIED = 0;   // подтверждено записью обмена
    static final int CODE = 1;       // выведено из кода программы, не проверено
    static final int UNKNOWN = 2;    // назначение не выяснено

    final String key;
    final String title;
    final CanFrame frame;
    final int status;

    Cmd(String key, String title, CanFrame f, int status) {
        this.key = key;
        this.title = title;
        this.frame = f;
        this.status = status;
    }

    static final int ID_CTRL = 0x00010001;
    static final int ID_MODE = 0x10000000;
    static final int ID_PAR = 0x00010004;
    static final int ID_SVC = 0x00010006;

    /** Команда с фиксированными байтами по ключу кнопки; null, если такой нет. */
    static Cmd fixed(String key) {
        switch (key) {
            case "Start": return c(key, "СТАРТ", ID_CTRL, CODE, 0xFF);
            case "Stop": return c(key, "СТОП", ID_CTRL, CODE, 0xEE);
            case "Lon": return c(key, "Первый Вкл", ID_CTRL, CODE, 0x08);
            case "Loff": return c(key, "Первый Выкл", ID_CTRL, CODE, 0x04);
            case "Ron": return c(key, "Второй Вкл", ID_CTRL, CODE, 0x02);
            case "Roff": return c(key, "Второй Выкл", ID_CTRL, CODE, 0x01);
            case "QA1": return c(key, "Запрос массива", ID_CTRL, VERIFIED, 0x55);
            case "RA1": return c(key, "Сброс аварии", ID_CTRL, VERIFIED, 0x50);
            case "D2": return c(key, "ХОД 2", 0x00000001, CODE, 0x02);
            case "D3": return c(key, "ХОД 3", 0x00000001, CODE, 0x08);
            case "B1": return c(key, "ТОРМОЗ 1", 0x00000001, CODE, 0x04);
            case "B2": return c(key, "ТОРМОЗ 2", 0x00000001, CODE, 0x10);
            case "For": return c(key, "ВПЕРЕД", ID_MODE, CODE, 0x04);
            case "Back": return c(key, "НАЗАД", ID_MODE, CODE, 0x08);
            case "N00": return c(key, "НЕЙТР", ID_MODE, CODE, 0x0C);
            case "Sp": return c(key, "Выбег", ID_MODE, CODE, 0x20);
            case "Hol": return c(key, "Стаб", ID_MODE, CODE, 0x10);
            case "View": return c(key, "ОТОБР", ID_MODE, VERIFIED, 0xEE);
            case "End": return c(key, "ВЫКЛ", ID_MODE, VERIFIED, 0xAA);
            case "ArrAx": return c(key, "Скачать архив", ID_SVC, VERIFIED, 0x03);
            default: return null;
        }
    }

    private static Cmd c(String key, String title, int id, int st, int... d) {
        return new Cmd(key, title, CanFrame.of(id, d), st);
    }

    /** Ввод значений Ka..Kf: int16 big-endian в байтах 2,3. */
    static Cmd kValue(String k, int v) {
        int lim[] = kLimits(k);
        v = Math.max(lim[0], Math.min(lim[1], v));
        int id;
        int d0;
        switch (k) {
            case "Ka": id = ID_PAR; d0 = 0x40; break;
            case "Kb": id = ID_PAR; d0 = 0x20; break;
            case "Kc": id = 0x00010002; d0 = 0x50; break;
            case "Kd": id = 0x00010002; d0 = 0x70; break;
            case "Ke": id = 0x00010003; d0 = 0x50; break;
            default: id = 0x00010003; d0 = 0x70; break;
        }
        return new Cmd(k, "Ввод " + k + " = " + v, CanFrame.of(id, d0, 0, (v >> 8) & 0xFF, v & 0xFF), CODE);
    }

    /** {min, max} слайдера Ka..Kf. */
    static int[] kLimits(String k) {
        switch (k) {
            case "Ka":
            case "Kb": return new int[]{0, 5000};
            case "Kc":
            case "Ke": return new int[]{-14000, 14000};
            default: return new int[]{0, 18000};
        }
    }

    /** Ввод параметра (K1..K4): 80 PP HH LL. Значение ограничивается пределами; null - пределы неизвестны. */
    static Cmd param(int n, int p, String pname, int v) {
        int[] lim = Params.limits(pname);
        if (lim == null) return null;
        v = Math.max(lim[0], Math.min(lim[1], v));
        return new Cmd("K" + n, "Параметр " + pname + " = " + v, CanFrame.of(ID_PAR, 0x80, p, (v >> 8) & 0xFF, v & 0xFF),
                n == 4 ? VERIFIED : CODE);
    }

    /** Ввод каналов: 07 00 NN MM (подтверждено записью). */
    static Cmd channels(int a, int b) {
        return new Cmd("Ch", "Каналы " + a + ", " + b, CanFrame.of(ID_PAR, 0x07, 0, a & 0xFF, b & 0xFF), VERIFIED);
    }

    /** Ввод режима ND: FF NN (подтверждено записью). */
    static Cmd mode(int n) {
        return new Cmd("ND", "Режим " + n, CanFrame.of(ID_PAR, 0xFF, n & 0xFF), VERIFIED);
    }

    /** Запрос осциллограммы N (1..16): 07 N-1 (подтверждено записью). */
    static Cmd oscillogram(int n) {
        return new Cmd("ChKK", "Осциллограмма " + n, CanFrame.of(ID_SVC, 0x07, (n - 1) & 0xFF), VERIFIED);
    }

    static int bcd(int v) {
        return ((v / 10) << 4) | (v % 10);
    }

    /** Установка даты и времени: 01 DD MM YY hh mm ss, цифры по байтам (подтверждено записью). */
    static Cmd date(Calendar c) {
        return new Cmd("Date", "Дата и время", CanFrame.of(ID_SVC, 0x01,
                bcd(c.get(Calendar.DAY_OF_MONTH)), bcd(c.get(Calendar.MONTH) + 1), bcd(c.get(Calendar.YEAR) % 100),
                bcd(c.get(Calendar.HOUR_OF_DAY)), bcd(c.get(Calendar.MINUTE)), bcd(c.get(Calendar.SECOND))), VERIFIED);
    }

    /** Произвольный кадр со страницы CAN-связь. */
    static Cmd manual(int id, int dlc, int[] d) {
        return new Cmd("MANUAL", String.format("Кадр %08X", id), CanFrame.of(id, d), UNKNOWN);
    }

    static boolean isFirmware(CanFrame f) {
        return f.id == ID_CTRL && (f.data[0] & 0xFF) == 0x11 && ((f.data[1] & 0xFF) == 0x01 || (f.data[1] & 0xFF) == 0x02);
    }
}
