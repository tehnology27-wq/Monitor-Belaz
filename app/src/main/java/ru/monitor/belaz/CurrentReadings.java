package ru.monitor.belaz;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** XLS записи текущих показаний (страница МАССИВ, кнопка «Старт»/«Стоп»).
 *  Один лист «Текущие показания»: время и 20 каналов (имена и единицы как в Шапка.xls). */
final class CurrentReadings {
    private CurrentReadings() {}

    static final int CHANNELS = ArrayCapture.NAMES.length;

    static byte[] xls(List<Object[]> rows) {
        Xls.Sheet sh = new Xls.Sheet("Текущие показания");
        Object[] head = new Object[CHANNELS + 1];
        Object[] units = new Object[CHANNELS + 1];
        head[0] = "Время";
        units[0] = "";
        for (int c = 0; c < CHANNELS; c++) {
            head[c + 1] = ArrayCapture.NAMES[c];
            units[c + 1] = ArrayCapture.UNITS[c];
        }
        sh.add(head);
        sh.add(units);
        for (Object[] row : rows) sh.addRow(Arrays.asList(row));
        return Xls.write(Collections.singletonList(sh));
    }
}
