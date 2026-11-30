package com.efd.eyefatiguedetection;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleService;

import org.json.JSONObject;

/**
 * 常駐前景服務：擁有 C++ 偵測引擎與相機，App 介面被劃掉後仍持續偵測與提醒。
 * 引擎的生命週期只由本服務管理 (Activity 不得停止引擎)。
 */
public class EfdForegroundService extends LifecycleService {
    private static final String TAG = "EFD_ForegroundService";
    private static final long SYNC_CHECK_INTERVAL_MS = 30_000L;

    /** 常駐通知的「停止偵測」按鈕。 */
    public static final String ACTION_STOP_MONITORING = "com.efd.eyefatiguedetection.action.STOP_MONITORING";
    /** 使用者主動停止偵測：看門狗與開機提醒不再要求重新開始，直到使用者再次開啟 App。 */
    public static final String PREF_STOPPED_BY_USER = "monitoring_stopped_by_user";

    public static boolean isStoppedByUser(android.content.Context context) {
        return context.getSharedPreferences("efd_prefs", MODE_PRIVATE).getBoolean(PREF_STOPPED_BY_USER, false);
    }

    public static void setStoppedByUser(android.content.Context context, boolean stopped) {
        context.getSharedPreferences("efd_prefs", MODE_PRIVATE).edit().putBoolean(PREF_STOPPED_BY_USER, stopped).apply();
    }

    /** 前景 Activity 顯示中時接收疲勞警報 (改以對話框呈現，不重複發通知)。 */
    public interface AlertListener {
        /** alertTimeMs 為提醒出現的 epoch 毫秒；0 代表測試通知 (不詢問眼睛疲勞程度)。 */
        void onFatigueAlert(String message, long alertTimeMs);
    }

    /** 以通知送出、尚未詢問眼睛疲勞程度的提醒時間 (0 = 沒有)。 */
    private static final String PREF_PENDING_EYE_FATIGUE_ALERT = "pending_eye_fatigue_alert_ms";

    public static void setPendingEyeFatigueAlert(android.content.Context context, long alertTimeMs) {
        context.getSharedPreferences("efd_prefs", MODE_PRIVATE).edit()
                .putLong(PREF_PENDING_EYE_FATIGUE_ALERT, alertTimeMs).apply();
    }

    /** 目前待詢問的提醒時間 (不清除；0 = 沒有)。 */
    public static long peekPendingEyeFatigueAlert(android.content.Context context) {
        return context.getSharedPreferences("efd_prefs", MODE_PRIVATE).getLong(PREF_PENDING_EYE_FATIGUE_ALERT, 0L);
    }

    /** 偵測服務最近一次運作的時間 (每 30 秒更新)；App 開啟時用來判斷背景偵測是否中斷過久。 */
    public static final String PREF_MONITOR_HEARTBEAT_MS = "monitor_heartbeat_ms";

    /** 取出並清除待詢問的提醒時間。 */
    public static synchronized long takePendingEyeFatigueAlert(android.content.Context context) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("efd_prefs", MODE_PRIVATE);
        long t = prefs.getLong(PREF_PENDING_EYE_FATIGUE_ALERT, 0L);
        if (t != 0L) prefs.edit().remove(PREF_PENDING_EYE_FATIGUE_ALERT).apply();
        return t;
    }

    /** 通知按鈕作答：待詢問的正是這次提醒才取出並清除 (已在 App 內作答或已有較新的提醒時回傳 false)。 */
    public static synchronized boolean takePendingEyeFatigueAlert(android.content.Context context, long alertTimeMs) {
        android.content.SharedPreferences prefs = context.getSharedPreferences("efd_prefs", MODE_PRIVATE);
        if (alertTimeMs == 0L || prefs.getLong(PREF_PENDING_EYE_FATIGUE_ALERT, 0L) != alertTimeMs) return false;
        prefs.edit().remove(PREF_PENDING_EYE_FATIGUE_ALERT).apply();
        return true;
    }

    private static volatile AlertListener sAlertListener;

    public static void setAlertListener(@Nullable AlertListener listener) {
        sAlertListener = listener;
    }

    private final IBinder mBinder = new LocalBinder();
    private EfdCameraXManager mCameraManager;
    private EfdNotificationHudManager mHudManager;
    private Handler mHandler;
    private Runnable mTelemetryRunnable;
    private long mLastSyncCheckMs = 0L;
    private String mLastWeekText = null;

    // 相機省電：螢幕關閉，或引擎要求關閉 (冷卻、快篩非採樣時段) 時暫停相機
    private EfdScreenStateReceiver mScreenStateReceiver;
    private boolean mScreenOn = true;

    private static EfdForegroundService sInstance = null;

    public static EfdForegroundService getInstance() {
        return sInstance;
    }

    public EfdCameraXManager getCameraManager() {
        return mCameraManager;
    }

    public class LocalBinder extends Binder {
        public EfdForegroundService getService() {
            return EfdForegroundService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "EfdForegroundService onCreate");

        mHudManager = new EfdNotificationHudManager(this);
        // 已填寫後測問卷：研究結束，不再偵測。以 startForegroundService 啟動時仍須先呼叫 startForeground，
        // 否則系統會判定逾時讓 App 閃退
        if (EfdPostTestManager.isStudyCompleted(this)) {
            Log.i(TAG, "研究已完成，不啟動偵測");
            if (enterForeground()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } else {
                    stopForeground(true);
                }
            }
            stopSelf();
            return;
        }

        if (!enterForeground()) {
            // 沒有相機權限，或服務被系統關閉後在背景自動重啟 (Android 14+ 不允許從背景啟動相機類型前景服務)：
            // 無法繼續偵測，必須讓使用者知道，否則之後完全不會再有任何疲勞提醒
            mHudManager.showMonitoringStoppedReminder();
            stopSelf();
            return;
        }
        sInstance = this;
        mHudManager.cancelStartReminder();
        EfdWatchdogReceiver.schedule(this);

        ensureEngineRunning();

        mCameraManager = new EfdCameraXManager(this, this);
        mCameraManager.startCamera();
        registerScreenStateReceiver();

        EfdSyncManager.scheduleNightlyAlarm(this);

        mHandler = new Handler(Looper.getMainLooper());
        startTelemetryLoop();
    }

    private boolean enterForeground() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "尚未取得相機權限，無法啟動前景偵測服務");
            return false;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(EfdNotificationHudManager.SERVICE_NOTIFICATION_ID,
                        mHudManager.buildForegroundNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            } else {
                startForeground(EfdNotificationHudManager.SERVICE_NOTIFICATION_ID,
                        mHudManager.buildForegroundNotification());
            }
            return true;
        } catch (Throwable t) {
            // 例如 Android 14+ 從背景 (開機廣播) 啟動相機類型前景服務
            Log.e(TAG, "startForeground 失敗: " + t.getMessage(), t);
            return false;
        }
    }

    private void registerScreenStateReceiver() {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        mScreenOn = pm == null || pm.isInteractive();
        mScreenStateReceiver = new EfdScreenStateReceiver(new EfdScreenStateReceiver.Listener() {
            @Override
            public void onScreenOff() {
                mScreenOn = false;
                EfdNativeBridge.pauseEngine();
                updateCameraPower();
            }

            @Override
            public void onUserPresent() {
                if (mScreenOn) return;
                mScreenOn = true;
                EfdNativeBridge.resumeEngine();
                updateCameraPower();
            }
        });
        try {
            mScreenStateReceiver.register(this);
        } catch (Throwable t) {
            Log.w(TAG, "註冊螢幕開關監聽失敗: " + t.getMessage());
        }
        if (!mScreenOn) {
            EfdNativeBridge.pauseEngine();
            updateCameraPower();
        }
    }

    /** 相機只在螢幕開啟、且引擎需要畫面 (非冷卻、非快篩等待) 時開啟。 */
    private void updateCameraPower() {
        if (mCameraManager == null) return;
        boolean shouldRun = mScreenOn && !EfdNativeBridge.isCameraSuspended();
        if (shouldRun && mCameraManager.isPowerPaused()) {
            mCameraManager.resumeCamera();
        } else if (!shouldRun && !mCameraManager.isPowerPaused()) {
            mCameraManager.pauseCamera();
        }
    }

    private void ensureEngineRunning() {
        try {
            if (!EfdNativeBridge.isEngineRunning()) {
                EfdNativeBridge.initEngineWithPath(getFilesDir().getAbsolutePath());
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to init native engine with path: " + t.getMessage());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        if (intent != null && ACTION_STOP_MONITORING.equals(intent.getAction())) {
            Log.i(TAG, "使用者從通知停止偵測");
            setStoppedByUser(this, true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        // intent 為 null = 服務被系統關閉後自動重啟 (START_STICKY)：屬於背景啟動，Android 11 起鏡頭打不開，
        // 留著只會「看起來在偵測」；改為提醒使用者點一下重新開始
        if (intent == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Log.w(TAG, "服務由系統自動重啟 (背景啟動無法使用相機)，改發通知請使用者重新開始");
            if (mHudManager != null && !isStoppedByUser(this)) {
                mHudManager.showMonitoringStoppedReminder();
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        if (sInstance == this) {
            ensureEngineRunning();
        }
        return START_STICKY;
    }

    /**
     * 測試通知：延遲後由 C++ 引擎發出一個測試警報，走與真實疲勞提醒相同的路徑
     * (Activity 在前景時顯示對話框；App 被劃掉或在背景時發送通知)。
     */
    public void scheduleTestAlert(long delayMs) {
        if (mHandler == null) return;
        mHandler.postDelayed(EfdNativeBridge::triggerTestAlert, delayMs);
    }

    private void startTelemetryLoop() {
        mTelemetryRunnable = new Runnable() {
            @Override
            public void run() {
                try {
                    // 警報只在這裡取出一次：前景有 Activity 時改用對話框，否則發送通知
                    JSONObject alert = new JSONObject(EfdNativeBridge.consumeAlertJson());
                    if (alert.optInt("level", 0) == 2) {
                        String message = alert.optString("message", "你的眼睛處於疲勞狀態，請適當休息");
                        // 測試通知不詢問眼睛疲勞程度 (timeMs = 0)
                        long alertTimeMs = alert.optLong("timeMs", 0L);
                        AlertListener listener = sAlertListener;
                        if (listener != null) {
                            listener.onFatigueAlert(message, alertTimeMs);
                        } else {
                            Log.w(TAG, "C++ 狀態機發射重度疲勞警報，發送通知提醒");
                            // 背景時改由通知上的 0~10 按鈕作答；沒按就在使用者下次開啟 App 時補問 (30 分鐘內)
                            if (alertTimeMs > 0) setPendingEyeFatigueAlert(EfdForegroundService.this, alertTimeMs);
                            mHudManager.triggerSevereFatigueAlert("EFD 疲勞提醒", message, alertTimeMs);
                        }
                    }

                    updateCameraPower();

                    long now = System.currentTimeMillis();
                    if (now - mLastSyncCheckMs >= SYNC_CHECK_INTERVAL_MS) {
                        mLastSyncCheckMs = now;
                        EfdSyncManager.checkAndPerformDailySync(EfdForegroundService.this, "EfdForegroundService");
                        // 後測問卷待填寫：每天第一次檢查、之後每 4 小時提醒 (照常記錄與提醒，直到填寫完成)
                        EfdPostTestManager.remindIfDue(EfdForegroundService.this,
                                EfdPostTestManager.REMIND_INTERVAL_SEC, false);
                        getSharedPreferences("efd_prefs", MODE_PRIVATE).edit()
                                .putLong(PREF_MONITOR_HEARTBEAT_MS, now).apply();
                        // 常駐通知顯示本週是否提醒 (交叉設計換週時更新)
                        String weekText = EfdNotificationHudManager.alertWeekText(
                                EfdNativeBridge.getStudyGroup(), EfdNativeBridge.getCurrentDay());
                        if (weekText != null && !weekText.equals(mLastWeekText)) {
                            mLastWeekText = weekText;
                            mHudManager.updateForegroundNotification(weekText);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Telemetry loop error: " + t.getMessage());
                }
                mHandler.postDelayed(this, 1000);
            }
        };
        mHandler.post(mTelemetryRunnable);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        // 介面被劃掉：引擎由服務擁有，確認仍在運作並改回只做影像分析 (不綁定已消失的預覽畫面)
        Log.i(TAG, "使用者將 App 從任務選單中劃掉，背景前台服務持續常駐運作中");
        ensureEngineRunning();
        if (mCameraManager != null) {
            mCameraManager.startCamera();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.i(TAG, "EfdForegroundService onDestroy");
        if (sInstance == this) {
            sInstance = null;
        }
        if (mHandler != null && mTelemetryRunnable != null) {
            mHandler.removeCallbacks(mTelemetryRunnable);
        }
        if (mScreenStateReceiver != null) {
            mScreenStateReceiver.unregister(this);
        }
        if (mCameraManager != null) {
            mCameraManager.stopCamera();
        }
        EfdNativeBridge.stopEngine();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        super.onBind(intent);
        return mBinder;
    }
}
