package ru.monitor.belaz;

import android.app.Application;

/** Запускает журнал раньше любого другого кода приложения. */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        AppLog.init(this);
    }
}
