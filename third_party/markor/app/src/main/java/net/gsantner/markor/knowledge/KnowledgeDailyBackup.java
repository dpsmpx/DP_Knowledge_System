/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.Operation;
import androidx.work.WorkManager;
import net.gsantner.markor.R;
import net.gsantner.markor.activity.AppLockManager;
import net.gsantner.markor.model.AppSettings;
import java.io.File;
import java.io.IOException;
import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.TimeUnit;

/** Opt-in single-notebook schedule. Durable revocation precedes cancellation.
 * Stop uses only GATE; it does not wait for a long workspace capture. */
final class KnowledgeDailyBackup {
    static final String PREF = "dpks_scoped_daily_backup_v1";
    static final String DATA_GRANT = "backup_grant";
    private static final String GRANT = "grant", SECRET = "sealed", ATTEMPT = "attempt",
            STATUS = "status", LAST = "last_verified", COUNT = "count", BYTES = "bytes";
    static final int SUCCESS = 1, PAUSED = 2, ERROR = 3;
    private static final Object GATE = new Object();
    private KnowledgeDailyBackup() { }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }
    static String currentGrant(Context context) { return prefs(context).getString(GRANT, null); }
    static boolean allowed(Context context, String grant) {
        return grant != null && AppLockManager.isDpks(context) && !AppLockManager.isEnabled(context)
                && grant.equals(currentGrant(context));
    }

    private static String name(String grant, boolean periodic) throws IOException {
        KnowledgeBackupScope.decode(grant);
        return "dpks_scoped_backup_" + (periodic ? "daily_" : "now_") + grant.split(":", -1)[3];
    }
    private static Data data(String grant) { return new Data.Builder().putString(DATA_GRANT, grant).build(); }
    private static Constraints constraints(boolean periodic) {
        return new Constraints.Builder().setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true).setRequiresCharging(periodic).build();
    }

    static void start(Context context, File root, long epoch, char[] password,
                      KnowledgeWorkspaceOperations.Access access) throws Exception {
        Context app = context.getApplicationContext();
        final String grant;
        final Operation scheduled;
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            if (!AppLockManager.isDpks(app) || AppLockManager.isEnabled(app) || currentGrant(app) != null)
                throw new IOException("Backup authorization unavailable");
            KnowledgeWorkspaceSession.RootSelection selected = () -> AppSettings.get(app).getNotebookDirectory();
            KnowledgeBackupScope scope = KnowledgeBackupScope.confirm(app.getNoBackupFilesDir(), root,
                    KnowledgeWorkspaceRoute.rootKey(root), epoch, selected,
                    () -> access.allowed() && !AppLockManager.isEnabled(app));
            grant = scope.encode();
            String sealed = KnowledgeDailyBackupKey.seal(grant, password);
            synchronized (GATE) {
                KnowledgeWorkspaceOperations.requireReadAccess(access);
                if (currentGrant(app) != null || AppLockManager.isEnabled(app)
                        || !KnowledgeWorkspaceOperations.isSelectionCurrent(epoch)
                        || !KnowledgeVaultBinding.matches(root, selected.current()))
                    throw new IOException("Backup authorization changed");
                if (!prefs(app).edit().clear().putString(GRANT, grant).putString(SECRET, sealed).commit())
                    throw new IOException("Backup permission persistence failed");
                try {
                    scheduled = WorkManager.getInstance(app).enqueueUniquePeriodicWork(name(grant, true),
                            ExistingPeriodicWorkPolicy.UPDATE,
                            new PeriodicWorkRequest.Builder(KnowledgeDailyBackupWorker.class, 24, TimeUnit.HOURS)
                                    .setInputData(data(grant)).setConstraints(constraints(true)).build());
                } catch (Exception failed) {
                    prefs(app).edit().clear().commit();
                    throw failed;
                }
            }
        }
        try { scheduled.getResult().get(); }
        catch (Exception failure) { if (grant.equals(currentGrant(app))) stop(app, grant); throw failure; }
        if (!grant.equals(currentGrant(app))) throw new IOException("Backup permission revoked");
    }

    static void stop(Context context, String expectedGrant) throws IOException {
        synchronized (GATE) {
            if (expectedGrant == null || !expectedGrant.equals(currentGrant(context)))
                throw new IOException("Backup grant changed");
            if (!prefs(context).edit().clear().commit()) throw new IOException("Backup revocation failed");
            try {
                WorkManager.getInstance(context).cancelUniqueWork(name(expectedGrant, true));
                WorkManager.getInstance(context).cancelUniqueWork(name(expectedGrant, false));
            } catch (RuntimeException ignored) { /* revoked jobs cannot read data */ }
        }
    }

    static void now(Context context, String grant) throws IOException {
        synchronized (GATE) {
            if (!allowed(context, grant)) throw new IOException("Backup disabled or locked");
            WorkManager.getInstance(context).enqueueUniqueWork(name(grant, false), ExistingWorkPolicy.KEEP,
                    new OneTimeWorkRequest.Builder(KnowledgeDailyBackupWorker.class)
                            .setInputData(data(grant)).setConstraints(constraints(false)).build());
        }
    }

    static char[] password(Context context, String grant) throws Exception {
        final String packet;
        synchronized (GATE) {
            if (!allowed(context, grant)) throw new IOException("Backup grant revoked");
            packet = prefs(context).getString(SECRET, null);
        }
        return KnowledgeDailyBackupKey.open(grant, packet);
    }

    static void record(Context context, String grant, int status) {
        synchronized (GATE) {
            if (grant != null && grant.equals(currentGrant(context)))
                prefs(context).edit().putInt(STATUS, status).putLong(ATTEMPT, System.currentTimeMillis()).commit();
        }
    }

    static File publish(Context context, String grant, File temporary,
                        KnowledgePortableArchive.Summary summary, KnowledgeWorkspaceOperations.Access access)
            throws IOException {
        synchronized (GATE) {
            if (!allowed(context, grant)) throw new IOException("Backup permission revoked");
            KnowledgeWorkspaceOperations.requireReadAccess(access);
            File permanent = KnowledgeDailyBackupFiles.publish(temporary,
                    () -> allowed(context, grant) && access.allowed());
            long now = System.currentTimeMillis();
            if (!prefs(context).edit().putInt(STATUS, SUCCESS).putLong(ATTEMPT, now).putLong(LAST, now)
                    .putInt(COUNT, summary.sources).putLong(BYTES, summary.bytes).commit())
                throw new IOException("Verified backup saved but status unavailable");
            return permanent;
        }
    }

    static String describe(Context context, File selected) {
        SharedPreferences p = prefs(context);
        String grant = currentGrant(context);
        String status = context.getString(R.string.knowledge_daily_backup_state_off);
        if (grant != null) {
            try {
                KnowledgeBackupScope.decode(grant);
                status = context.getString(grant.split(":", -1)[1].equals(KnowledgeWorkspaceRoute.rootKey(selected))
                        ? R.string.knowledge_daily_backup_state_on : R.string.knowledge_daily_backup_state_other);
            } catch (Exception bad) { status = context.getString(R.string.knowledge_daily_backup_state_other); }
            if (AppLockManager.isEnabled(context)) status += "\n" + context.getString(R.string.knowledge_daily_backup_lock);
        }
        long at = p.getLong(ATTEMPT, 0);
        if (at == 0) status += "\n\n" + context.getString(R.string.knowledge_daily_backup_state_no_result);
        else {
            int code = p.getInt(STATUS, ERROR);
            long last = p.getLong(LAST, 0);
            DateFormat format = DateFormat.getDateTimeInstance();
            status += "\n\n" + context.getString(R.string.knowledge_daily_backup_state_result,
                    format.format(new Date(at)), context.getString(code == SUCCESS
                            ? R.string.knowledge_daily_backup_success : code == PAUSED
                            ? R.string.knowledge_daily_backup_paused : R.string.knowledge_daily_backup_error),
                    last == 0 ? "—" : format.format(new Date(last)), p.getInt(COUNT, 0),
                    p.getLong(BYTES, 0) / (1024 * 1024));
        }
        return status + "\n\n" + context.getString(R.string.knowledge_daily_backup_local_only);
    }
}
