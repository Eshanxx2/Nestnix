package com.eshan.nestnix;

import android.app.job.JobParameters;
import android.app.job.JobService;

/**
 * Periodic / network-constrained backup trigger (JobScheduler).
 * Public top-level class with BIND_JOB_SERVICE in the manifest, as Android
 * requires. Prefers the foreground service for long uploads; if the system
 * refuses a background foreground-service start, runs the pass on a job
 * thread instead — dedupe makes an interrupted pass safe to resume.
 */
public class BackupJobService extends JobService {
    private volatile boolean stopped = false;

    @Override public boolean onStartJob(JobParameters params) {
        stopped = false;
        if (!AutoBackup.anyEnabled(this)) return false;
        if (AutoBackup.isRunning()) return false;
        try {
            AutoBackup.startService(this);
            return false; // service owns the work now
        } catch (Exception e) {
            // ForegroundServiceStartNotAllowedException (API 31+) etc.:
            // fall back to running inside the job.
            new Thread(() -> {
                boolean ok = AutoBackup.runBackup(this, null);
                jobFinished(params, !ok && !stopped);
            }, "nestnix-backup-job").start();
            return true;
        }
    }

    @Override public boolean onStopJob(JobParameters params) {
        stopped = true;
        // Ask the pass to pause; unfinished files stay pending (not marked
        // done) and the job is rescheduled.
        AutoBackup.requestCancel();
        return true;
    }
}
