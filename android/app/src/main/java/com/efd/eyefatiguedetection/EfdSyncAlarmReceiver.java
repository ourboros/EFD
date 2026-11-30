package com.efd.eyefatiguedetection;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class EfdSyncAlarmReceiver extends BroadcastReceiver {
    private static final String TAG = "EFD_SyncAlarmReceiver";
    public static final String EXTRA_IS_RETRY = "efd_is_retry";

    @Override
    public void onReceive(Context context, Intent intent) {
        boolean isRetry = intent != null && intent.getBooleanExtra(EXTRA_IS_RETRY, false);
        // 填寫後測問卷後的完成狀態尚未上傳成功：重試上傳 (研究已結束，不再做每日同步)
        if (EfdPostTestManager.isCompletionUploadPending(context)) {
            Log.i(TAG, "重試上傳後測完成狀態");
            EfdPostTestManager.uploadCompletion(context);
            return;
        }
        if (EfdPostTestManager.isStudyCompleted(context)) {
            return;
        }
        // 21:00 也是後測問卷的每日提醒時機 (第 15 天起當晚上傳成功前也要提醒)
        EfdPostTestManager.remindIfDue(context, EfdPostTestManager.REMIND_INTERVAL_SEC, true);
        if (isRetry) {
            // 重試時依當下時間重新判斷 (21:00 前的重試屬於補傳，不可標記為今天)
            Log.i(TAG, "上傳失敗後的 10 分鐘重試鬧鐘觸發");
            EfdSyncManager.checkAndPerformDailySync(context, "Retry_AlarmManager_Sync");
        } else {
            Log.i(TAG, "21:00 (9 PM) 每日同步鬧鐘觸發，呼叫 EfdSyncManager 執行單次同步...");
            EfdSyncManager.checkAndPerformDailySync(context, "Nightly_2100_AlarmManager_Sync");
        }
    }
}
