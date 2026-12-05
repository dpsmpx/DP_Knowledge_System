/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import net.gsantner.markor.R;
import net.gsantner.markor.model.AppSettings;
import java.io.File;
import java.util.Arrays;

/** Only an explicitly authorized scoped workspace may be read. */
public final class KnowledgeDailyBackupWorker extends Worker {
    private static final String CHANNEL = "dpks_scoped_backup_v1";
    private static final long RESERVE = 128L * 1024 * 1024;

    public KnowledgeDailyBackupWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @NonNull @Override public Result doWork() {
        Context context = getApplicationContext();
        String grant = getInputData().getString(KnowledgeDailyBackup.DATA_GRANT);
        if (!KnowledgeDailyBackup.allowed(context, grant) || isStopped()) {
            KnowledgeDailyBackup.record(context, grant, KnowledgeDailyBackup.PAUSED);
            return Result.success();
        }
        try {
            KnowledgeBackupScope.decode(grant);
            setForegroundAsync(foreground(context)).get();
        } catch (Exception denied) {
            KnowledgeDailyBackup.record(context, grant, KnowledgeDailyBackup.ERROR);
            return getRunAttemptCount() < 2 ? Result.retry() : Result.success();
        }
        synchronized (KnowledgeWorkspaceOperations.LOCK) {
            long epoch = KnowledgeWorkspaceOperations.selectionEpoch();
            KnowledgeWorkspaceSession.RootSelection selected = () -> AppSettings.get(context).getNotebookDirectory();
            File root = KnowledgeVaultBinding.capture(selected.current());
            File cache = context.getCacheDir();
            long[] lastSpaceCheck = {Long.MIN_VALUE};
            boolean[] enough = {false};
            KnowledgeWorkspaceOperations.Access access = () -> {
                if (isStopped() || Thread.currentThread().isInterrupted()
                        || !KnowledgeDailyBackup.allowed(context, grant)
                        || !KnowledgeWorkspaceOperations.isSelectionCurrent(epoch)
                        || !KnowledgeVaultBinding.matches(root, selected.current())) return false;
                long now = SystemClock.elapsedRealtime();
                if (lastSpaceCheck[0] == Long.MIN_VALUE || now - lastSpaceCheck[0] >= 1000) {
                    enough[0] = cache.getUsableSpace() >= RESERVE
                            && context.getNoBackupFilesDir().getUsableSpace() >= RESERVE;
                    lastSpaceCheck[0] = now;
                }
                return enough[0];
            };
            char[] password = null;
            File temporary = null;
            try {
                KnowledgeBackupScope scope = KnowledgeBackupScope.decode(grant);
                scope.require(context.getNoBackupFilesDir(), root, epoch, selected,
                        () -> KnowledgeDailyBackup.currentGrant(context), access);
                password = KnowledgeDailyBackup.password(context, grant);
                try (KnowledgeScopedBackupSnapshot.Prepared prepared = KnowledgeScopedBackupSnapshot.prepare(
                        context, root, epoch, grant, selected,
                        () -> KnowledgeDailyBackup.currentGrant(context), access, password)) {
                    File destination = KnowledgeDailyBackupFiles.destination(context.getNoBackupFilesDir(), grant);
                    temporary = KnowledgeDailyBackupFiles.copyVerified(prepared.ciphertext, destination, access);
                    scope.require(context.getNoBackupFilesDir(), root, epoch, selected,
                            () -> KnowledgeDailyBackup.currentGrant(context), access);
                    File permanent = KnowledgeDailyBackup.publish(context, grant, temporary, prepared.summary, access);
                    try { KnowledgeDailyBackupFiles.retain(permanent); } catch (Exception retained) { /* keep old copies */ }
                }
                return Result.success();
            } catch (Exception failed) {
                boolean paused = !access.allowed();
                KnowledgeDailyBackup.record(context, grant, paused ? KnowledgeDailyBackup.PAUSED : KnowledgeDailyBackup.ERROR);
                return paused || getRunAttemptCount() >= 2 ? Result.success() : Result.retry();
            } finally {
                if (temporary != null) temporary.delete();
                if (password != null) Arrays.fill(password, '\0');
            }
        }
    }

    private static ForegroundInfo foreground(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    context.getString(R.string.knowledge_daily_backup_title), NotificationManager.IMPORTANCE_LOW));
        Notification notification = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(context.getString(R.string.knowledge_daily_backup_running))
                .setOnlyAlertOnce(true).setSilent(true).setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW).build();
        return new ForegroundInfo(40521, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    }
}
