package net.kianouch.watchclaude;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Vérifie les mises à jour en arrière-plan (toutes les 3 h) et prévient par notification. */
public class UpdateJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean retry = false;
            try {
                Updater.backgroundCheck(this);
            } catch (Exception e) {
                retry = true;   // réseau indisponible : Android relancera plus tard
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
