package com.tempcercana.farmacias;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Tarea en segundo plano que descarga los precios y genera el GIF. */
public class GenJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean retry = false;
            try {
                Gen.run(this);
            } catch (Throwable e) {
                AppLog.add(this, "ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                retry = e instanceof java.io.IOException; // solo si falla la red: el sistema lo reintenta
            }
            jobFinished(params, retry);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
