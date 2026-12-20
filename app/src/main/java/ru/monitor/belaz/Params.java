package ru.monitor.belaz;

/** Пределы параметров по именам (из Setup.ini пользователя). */
final class Params {
    private Params() {}

    /** null - пределы неизвестны (команда не отправляется). */
    static int[] limits(String name) {
        String n = name.trim();
        switch (n) {
            case "OVERFLOW": return new int[]{100, 7000};
            case "Iqots_1": return new int[]{500, 25000};
            case "Urs1max": return new int[]{100, 28000};
            case "Uimax": return new int[]{3000, 32000};
            case "QF_Allow_Diff": return new int[]{0, 2000};
            case "K1": return new int[]{0, 64};
            case "K2": return new int[]{0, 32};
            case "K3": return new int[]{5, 20};
            case "K4": return new int[]{1, 10};
            case "Kirs": return new int[]{3, 20};
            case "Krs1":
            case "Krs2": return new int[]{1, 10};
            case "Kp": return new int[]{0, 5};
            case "Ki": return new int[]{0, 15};
            case "Kum": return new int[]{0, 100};
            case "K1pe":
            case "Kigen": return new int[]{0, 10};
            case "KpRvg":
            case "KiRvg": return new int[]{0, 20};
            case "Ktest":
            case "Flash": return null;   // служебные: из приложения не отправляются
            case "c_Iv_MAX": return new int[]{0, 255};
            default:
                if (n.startsWith("c_")) return new int[]{0, 220};
                return null;
        }
    }
}
