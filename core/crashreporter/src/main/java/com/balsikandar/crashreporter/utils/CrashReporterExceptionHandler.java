package com.balsikandar.crashreporter.utils;

public class CrashReporterExceptionHandler implements Thread.UncaughtExceptionHandler {

    private Thread.UncaughtExceptionHandler exceptionHandler;

    public CrashReporterExceptionHandler() {
        this.exceptionHandler = Thread.getDefaultUncaughtExceptionHandler();
    }

    @Override
    public void uncaughtException(Thread thread, Throwable throwable) {

        // eDEX: a known OkHttp bug on its background worker; only that worker ends, the launcher keeps running.
        if (de.mm20.launcher2.crashreporter.OkHttpTaskRunnerBug.INSTANCE.matches(thread, throwable)) {
            CrashUtil.saveNonFatal(throwable);
            return;
        }

        CrashUtil.saveCrashReport(throwable);

        exceptionHandler.uncaughtException(thread, throwable);
    }
}
