package local.bookdoctorc;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.IOException;
import java.security.GeneralSecurityException;

public final class LanShareService extends Service {
    private static final String STOP = "local.bookdoctorc.lan.STOP";
    private static final String CHANNEL = "mook_lan_share";
    private static final int NOTIFICATION = 612;
    private LanShare sharing;
    private LanDiscovery discovery;
    private LanHost host;
    private boolean destroyed, initializing, started;
    private String error;
    private final Runnable shareObserver = () -> {
        if (host != null) host.sharingChanged();
    };

    @Override public void onCreate() {
        super.onCreate();
        sharing = LanShare.get(this);
        sharing.addObserver(shareObserver);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            sharing.enable(false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!sharing.enabled() || !LanShare.permitted(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (started || initializing) return START_STICKY;
        try {
            showForeground();
            var power = getSystemService(PowerManager.class);
            if (power != null) android.util.Log.i("MookLan", "Sharing service foreground, idle="
                    + power.isDeviceIdleMode() + ", batteryExempt=" + power.isIgnoringBatteryOptimizations(getPackageName()));
        } catch (RuntimeException unavailable) {
            error = "系统未允许启动局域网共享";
            stopSelf();
            return START_NOT_STICKY;
        }
        initializing = true;
        new Thread(this::initialize, "mook-lan-start").start();
        return START_STICKY;
    }

    private void initialize() {
        try {
            LanHost candidate = new LanHost(getApplicationContext(), sharing, this::playbackChanged);
            getMainExecutorCompat(() -> {
                if (destroyed || !sharing.enabled()) {
                    candidate.close();
                    return;
                }
                initializing = false;
                started = true;
                host = candidate;
                sharing.started();
                host.start();
                discovery = new LanDiscovery(getApplicationContext(), sharing);
                discovery.start(host.port(), sharing.deviceId(), sharing.ownName());
            });
        } catch (IOException | GeneralSecurityException | RuntimeException failure) {
            android.util.Log.w("MookLan", "Cannot start shared-device service", failure);
            getMainExecutorCompat(() -> {
                if (destroyed) return;
                error = "无法启动局域网共享，请重新开启";
                stopSelf();
            });
        }
    }

    private void getMainExecutorCompat(Runnable action) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(action);
    }

    private void playbackChanged(int count) {
        if (destroyed) return;
        sharing.setPlaybackClients(count);
        try {
            showForeground();
        } catch (RuntimeException unavailable) {
            android.util.Log.w("MookLan", "Cannot update sharing notification", unavailable);
        }
    }

    private void showForeground() {
        Notification note = notification();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIFICATION, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION, note);
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "局域网共享", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 311,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 312,
                new Intent(this, LanShareService.class).setAction(STOP), flags);
        int clients = sharing.playbackClients();
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle("MookDoctorC · 局域网共享")
                .setContentText(clients > 0 ? "正在向" + clients + "台设备共享音频 · 后台驻留中"
                        : "已绑定设备可以访问授权的资源")
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "停止共享", stop).build())
                .build();
    }

    @Override public void onDestroy() {
        destroyed = true;
        android.util.Log.i("MookLan", "Sharing service stopped");
        sharing.removeObserver(shareObserver);
        if (discovery != null) discovery.close();
        if (host != null) host.close();
        sharing.stopped(error);
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
