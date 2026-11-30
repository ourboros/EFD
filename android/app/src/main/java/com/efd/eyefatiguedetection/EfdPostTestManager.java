package com.efd.eyefatiguedetection;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/**
 * 14 天施測結束後的後測問卷門禁。
 *
 * 第 14 天 21:00 上傳成功後 (或第 15 天起) 由 C++ StudyWorkflowTracker 鎖定為 Locked；
 * 本類別負責在 App 介面、前景服務、21:00 鬧鐘、看門狗與開機時提醒受試者填寫問卷 (每天至少一次)，
 * 並在填寫後上傳完成狀態、停止偵測與所有背景鬧鐘。
 */
public final class EfdPostTestManager {
    private static final String TAG = "EFD_PostTest";

    public static final String SURVEY_URL = "https://forms.gle/y5f1jTnrrtsxz65G9";
    /** 點問卷通知開啟 App 時直接顯示問卷頁。 */
    public static final String EXTRA_OPEN_POST_TEST = "efd_open_post_test";
    public static final int POST_TEST_NOTIFICATION_ID = 1004;
    /** 同一天內再次提醒的間隔 (另外每天第一次檢查一定提醒)。 */
    public static final long REMIND_INTERVAL_SEC = 4 * 3600L;

    /** 與 native-lib 的 setDataDirectory(…, "test_study_config.json") 相同。 */
    private static final String CONFIG_FILE = "test_study_config.json";
    private static final String PREFS = "efd_prefs";
    private static final String PREF_COMPLETION_UPLOAD_PENDING = "post_test_completion_upload_pending";

    private EfdPostTestManager() {}

    // ---------------------------------------------------------------------
    // 狀態
    // ---------------------------------------------------------------------

    /** 直接讀 C++ 設定檔 (不需啟動引擎)：已填寫後測問卷、研究完成。 */
    public static boolean isStudyCompleted(@NonNull Context context) {
        JSONObject cfg = readConfig(context);
        if (cfg == null) return false;
        return cfg.optInt("status", 0) == 2 || !cfg.optString("unlockToken", "").isEmpty();
    }

    /** 已保存的解鎖憑證 (直接讀設定檔；研究完成後引擎已停止也讀得到)。 */
    @NonNull
    public static String readUnlockToken(@NonNull Context context) {
        JSONObject cfg = readConfig(context);
        return cfg == null ? "" : cfg.optString("unlockToken", "");
    }

    private static JSONObject readConfig(@NonNull Context context) {
        File f = new File(context.getFilesDir(), CONFIG_FILE);
        if (!f.exists()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 64 * 1024)];
            int n = in.read(buf);
            return new JSONObject(new String(buf, 0, Math.max(0, n), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.w(TAG, "讀取研究設定檔失敗: " + t.getMessage());
            return null;
        }
    }

    /**
     * 不啟動引擎的粗略判斷：設定檔已是 Locked，或依起始日已到第 14 天以後。
     * 背景鬧鐘 (看門狗每 15 分鐘) 只在可能需要提醒時才載入引擎，第 1~13 天不額外耗電。
     */
    static boolean mayNeedPostTest(@NonNull Context context) {
        JSONObject cfg = readConfig(context);
        if (cfg == null) return false;
        if (cfg.optInt("status", 0) == 1) return true;
        int start = cfg.optInt("startDate", 0);
        if (start <= 0) return false;
        java.util.Calendar s = java.util.Calendar.getInstance();
        s.clear();
        s.set(start / 10000, (start % 10000) / 100 - 1, start % 100, 12, 0, 0);
        java.util.Calendar today = java.util.Calendar.getInstance();
        today.set(java.util.Calendar.HOUR_OF_DAY, 12);
        today.set(java.util.Calendar.MINUTE, 0);
        today.set(java.util.Calendar.SECOND, 0);
        long elapsedDays = Math.round((today.getTimeInMillis() - s.getTimeInMillis()) / 86_400_000.0);
        return elapsedDays >= 13;
    }

    private static boolean ensureEngine(@NonNull Context context) {
        if (EfdNativeBridge.isEngineRunning()) return true;
        if (isStudyCompleted(context)) return false;   // 研究完成後不再啟動引擎
        return EfdNativeBridge.initEngineWithPath(context.getApplicationContext().getFilesDir().getAbsolutePath());
    }

    // ---------------------------------------------------------------------
    // 提醒
    // ---------------------------------------------------------------------

    /**
     * 問卷待填寫且到了該提醒的時間 (每天第一次、或距上次已滿 minIntervalSec 秒) 時發通知。
     * @param startEngine 引擎未啟動時是否先載入 (鬧鐘、開機等 App 不在執行的情境)
     * @return 是否發出了提醒
     */
    public static boolean remindIfDue(@NonNull Context context, long minIntervalSec, boolean startEngine) {
        try {
            if (startEngine) {
                if (!EfdNativeBridge.isEngineRunning() && !mayNeedPostTest(context)) return false;
                if (!ensureEngine(context)) return false;
            } else if (!EfdNativeBridge.isEngineRunning()) {
                return false;
            }
            if (!EfdNativeBridge.shouldRemindPostTest(minIntervalSec)) return false;
            postNotification(context);
            EfdNativeBridge.markPostTestReminded();
            Log.i(TAG, "已提醒受試者填寫後測問卷");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "後測問卷提醒失敗: " + t.getMessage());
            return false;
        }
    }

    public static void postNotification(@NonNull Context context) {
        Context app = context.getApplicationContext();
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        new EfdNotificationHudManager(app);   // 確保通知類別已建立

        Intent open = new Intent(app, MainActivity.class);
        open.putExtra(EXTRA_OPEN_POST_TEST, true);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(app, POST_TEST_NOTIFICATION_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0));

        Notification n = new NotificationCompat.Builder(app, EfdNotificationHudManager.ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("14 天施測已完成，請填寫後測問卷")
                .setContentText("點此開啟 EFD 填寫後測問卷，完成後即結束實驗")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(
                        "感謝你 14 天的參與！還差最後一步：點此開啟 EFD，前往填寫後測問卷。"
                        + "填寫完成後 EFD 會停止偵測，之後可以解除安裝。"))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setDefaults(Notification.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        try {
            nm.notify(POST_TEST_NOTIFICATION_ID, n);
        } catch (SecurityException e) {
            // Android 13+ 未授權通知權限：App 開啟時仍會直接顯示問卷頁
        }
    }

    public static void cancelNotification(@NonNull Context context) {
        NotificationManager nm = (NotificationManager) context.getApplicationContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(POST_TEST_NOTIFICATION_ID);
    }

    // ---------------------------------------------------------------------
    // 填寫完成：產生憑證 -> 上傳完成狀態 -> 停止偵測與所有背景鬧鐘
    // ---------------------------------------------------------------------

    /** 使用者按下「前往填寫後測問卷」。回傳解鎖憑證 (失敗時為空字串)。 */
    @NonNull
    public static String completeStudy(@NonNull Context context) {
        Context app = context.getApplicationContext();
        ensureEngine(app);
        String token = EfdNativeBridge.submitQuestionnaire("Study_Post_Survey_Completed");
        cancelNotification(app);
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(PREF_COMPLETION_UPLOAD_PENDING, true).apply();
        uploadCompletion(app);
        return token;
    }

    public static boolean isCompletionUploadPending(@NonNull Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_COMPLETION_UPLOAD_PENDING, false);
    }

    /** 上傳 Completed 狀態與憑證；失敗時 10 分鐘後由 EfdSyncAlarmReceiver 重試。 */
    public static void uploadCompletion(@NonNull Context context) {
        final Context app = context.getApplicationContext();
        if (!EfdNativeBridge.isEngineRunning()) {
            // 研究已完成時 ensureEngine 不啟動引擎；上傳完成狀態仍需引擎產生資料
            EfdNativeBridge.initEngineWithPath(app.getFilesDir().getAbsolutePath());
        }
        EfdHttpSyncBridge.uploadFullPayloadAsync(null, (success, message) -> {
            if (success) {
                Log.i(TAG, "後測完成狀態已上傳");
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .remove(PREF_COMPLETION_UPLOAD_PENDING).apply();
            } else {
                Log.w(TAG, "後測完成狀態上傳失敗，10 分鐘後重試: " + message);
                EfdSyncManager.scheduleRetryAlarm(app);
            }
            // 資料已在上傳執行緒產生完畢，可以停止偵測 (失敗重試時會再載入引擎)
            new Handler(Looper.getMainLooper()).post(() -> stopMonitoring(app, success));
        });
    }

    /** 研究結束：停止前景服務與相機、取消 21:00 同步與看門狗鬧鐘 (上傳成功後連重試鬧鐘一起取消)。 */
    private static void stopMonitoring(@NonNull Context app, boolean uploadDone) {
        try {
            app.stopService(new Intent(app, EfdForegroundService.class));
        } catch (Throwable t) {
            Log.w(TAG, "停止前景服務失敗: " + t.getMessage());
        }
        if (EfdForegroundService.getInstance() == null) {
            EfdNativeBridge.stopEngine();
        }
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.cancel(EfdSyncManager.nightlyAlarmIntent(app));
            am.cancel(EfdWatchdogReceiver.pendingIntent(app));
            if (uploadDone) EfdSyncManager.cancelRetryAlarm(app);
        }
        new EfdNotificationHudManager(app).cancelStartReminder();
        Log.i(TAG, "研究已完成，停止偵測與背景鬧鐘");
    }

    // ---------------------------------------------------------------------
    // 背景鬧鐘：開機後服務尚未啟動時也要有 21:00 鬧鐘，才能提醒填寫問卷
    // ---------------------------------------------------------------------

    public static void scheduleBackgroundAlarms(@NonNull Context context) {
        if (isStudyCompleted(context)) return;
        EfdSyncManager.scheduleNightlyAlarm(context);
        EfdWatchdogReceiver.schedule(context);
    }
}
