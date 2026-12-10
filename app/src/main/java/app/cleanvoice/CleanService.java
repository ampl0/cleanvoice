package app.cleanvoice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

/**
 * Foreground service that keeps long cleaning jobs alive (and visible)
 * while the user is in another screen, the app is backgrounded, or the
 * screen is off. The Activity drives the actual work; this service owns
 * the foreground notification, progress updates and the completion
 * notification. If the user force-stops or swipes the app away, Android
 * may still stop the process — that platform rule cannot be overridden.
 */
public final class CleanService extends Service {
    private static final String CHANNEL_ID = "cleaning";
    private static final int FG_ID = 1001;
    private static final int DONE_ID = 1002;

    private static CleanService instance;
    private NotificationManager notifications;
    private long lastUpdateMs;
    private int lastPct = -1;

    static synchronized void start(Context context) {
        Intent intent = new Intent(context, CleanService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception ignored) {
            // Background-start restrictions etc. — cleaning still runs in-app.
        }
    }

    static synchronized void stop(Context context) {
        try {
            context.stopService(new Intent(context, CleanService.class));
        } catch (Exception ignored) {
        }
    }

    static synchronized void progress(String text, int pct) {
        CleanService svc = instance;
        if (svc == null || svc.notifications == null) return;
        long now = SystemClock.elapsedRealtime();
        if (pct == lastPctStatic(svc) && now - svc.lastUpdateMs < 2000) return;
        svc.lastUpdateMs = now;
        svc.lastPct = pct;
        try {
            Notification.Builder builder = svc.buildNotification(text, pct, true);
            svc.notifications.notify(FG_ID, builder.build());
        } catch (Throwable ignored) {
            // Notification service unavailable (e.g. headless guest without a
            // binder thread pool) — cleaning itself must never be interrupted.
        }
    }

    private static int lastPctStatic(CleanService svc) {
        return svc.lastPct;
    }

    static void finished(Context context, String title, String text, boolean isError) {
        NotificationManager nm = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(context);
        Notification.Builder builder = baseBuilder(context, isError);
        builder.setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setOnlyAlertOnce(false);
        try {
            nm.notify(DONE_ID, builder.build());
        } catch (Exception ignored) {
        }
        stop(context);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        notifications = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        ensureChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notification = buildNotification("Preparing…", 0, true).build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(FG_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(FG_ID, notification);
            }
        } catch (Exception ignored) {
            try { startForeground(FG_ID, notification); } catch (Exception ignored2) {}
        }
        lastUpdateMs = 0;
        lastPct = -1;
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        try { stopForeground(true); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification.Builder buildNotification(String text, int pct, boolean ongoing) {
        Notification.Builder builder = baseBuilder(this, false);
        builder.setContentTitle("Cleaning audio")
                .setContentText(text)
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true);
        if (pct >= 0) {
            builder.setProgress(100, pct, false);
        }
        return builder;
    }

    private static Notification.Builder baseBuilder(Context context, boolean isError) {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);
        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pending = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        builder.setSmallIcon(R.drawable.ic_stat_wave)
                .setContentIntent(pending)
                .setCategory(isError
                        ? Notification.CATEGORY_ERROR
                        : Notification.CATEGORY_PROGRESS);
        return builder;
    }

    private static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Cleaning audio", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Progress and results for background cleaning jobs");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        } catch (Throwable ignored) {
            // Some environments (headless guests) have no working notification
            // binder; the service must still start and clean.
        }
    }
}
