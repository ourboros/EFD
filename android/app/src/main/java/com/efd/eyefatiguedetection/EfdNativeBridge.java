package com.efd.eyefatiguedetection;

import android.util.Log;

public class EfdNativeBridge {
    private static final String TAG = "EFD_NativeBridge";
    private static boolean sLibraryLoaded = false;

    // 引擎未啟動或原生層異常時回傳的狀態；UI 需據此顯示「偵測引擎未啟動」，不可顯示假數值
    public static final String ENGINE_NOT_RUNNING_JSON = "{\"engineRunning\":false}";

    static {
        try {
            System.loadLibrary("efd_jni");
            sLibraryLoaded = true;
            Log.i(TAG, "libefd_jni.so successfully loaded.");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to load libefd_jni.so: " + t.getMessage(), t);
            sLibraryLoaded = false;
        }
    }

    public static boolean isLoaded() {
        return sLibraryLoaded;
    }

    public static boolean initEngine() {
        if (!sLibraryLoaded) return false;
        try {
            return nativeInitEngine();
        } catch (Throwable t) {
            Log.e(TAG, "nativeInitEngine failed: " + t.getMessage(), t);
            return false;
        }
    }

    public static boolean initEngineWithPath(String storageDir) {
        if (!sLibraryLoaded) return false;
        try {
            return nativeInitEngineWithPath(storageDir);
        } catch (Throwable t) {
            Log.e(TAG, "nativeInitEngineWithPath failed: " + t.getMessage(), t);
            return false;
        }
    }

    public static boolean isEngineRunning() {
        if (!sLibraryLoaded) return false;
        try {
            return nativeIsEngineRunning();
        } catch (Throwable t) {
            Log.e(TAG, "nativeIsEngineRunning failed: " + t.getMessage(), t);
            return false;
        }
    }

    // 兩段式校準：beginCalibration() 開始收集 -> 數秒後 finishCalibration() 驗證有效人臉幀
    public static void beginCalibration() {
        if (!sLibraryLoaded) return;
        try {
            nativeBeginCalibration();
        } catch (Throwable t) {
            Log.e(TAG, "nativeBeginCalibration failed: " + t.getMessage(), t);
        }
    }

    public static boolean finishCalibration() {
        if (!sLibraryLoaded) return false;
        try {
            return nativeFinishCalibration();
        } catch (Throwable t) {
            Log.e(TAG, "nativeFinishCalibration failed: " + t.getMessage(), t);
            return false;
        }
    }

    public static boolean hasSavedCalibration() {
        if (!sLibraryLoaded) return false;
        try {
            return nativeHasSavedCalibration();
        } catch (Throwable t) {
            Log.e(TAG, "nativeHasSavedCalibration failed: " + t.getMessage(), t);
            return false;
        }
    }

    public static void setSimulatedEyeOpenness(float openness) {
        if (!sLibraryLoaded) return;
        try {
            nativeSetSimulatedEyeOpenness(openness);
        } catch (Throwable t) {
            Log.e(TAG, "nativeSetSimulatedEyeOpenness failed: " + t.getMessage(), t);
        }
    }

    public static String getTelemetryJson() {
        if (!sLibraryLoaded) {
            return ENGINE_NOT_RUNNING_JSON;
        }
        try {
            return nativeGetTelemetryJson();
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetTelemetryJson failed: " + t.getMessage(), t);
            return ENGINE_NOT_RUNNING_JSON;
        }
    }

    // 取出待發送的疲勞警報 (讀後即清除)；只應由 EfdForegroundService 呼叫
    public static String consumeAlertJson() {
        if (!sLibraryLoaded) return "{\"level\":0}";
        try {
            return nativeConsumeAlertJson();
        } catch (Throwable t) {
            Log.e(TAG, "nativeConsumeAlertJson failed: " + t.getMessage(), t);
            return "{\"level\":0}";
        }
    }

    // 產生並保存解鎖憑證；失敗時回傳空字串 (不再回傳假憑證)
    public static String submitQuestionnaire(String surveyData) {
        if (!sLibraryLoaded) return "";
        try {
            String token = nativeSubmitQuestionnaire(surveyData);
            return (token == null || "ERROR".equals(token)) ? "" : token;
        } catch (Throwable t) {
            Log.e(TAG, "nativeSubmitQuestionnaire failed: " + t.getMessage(), t);
            return "";
        }
    }

    // 已保存的解鎖憑證；尚未填寫後測問卷或引擎未啟動時為空字串
    public static String getUnlockToken() {
        if (!sLibraryLoaded) return "";
        try {
            String token = nativeGetUnlockToken();
            return token == null ? "" : token;
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetUnlockToken failed: " + t.getMessage(), t);
            return "";
        }
    }

    // 提示靈敏度 (0 低 / 1 標準 / 2 高)；由 C++ 保存到設定檔
    public static void setSensitivity(int level) {
        if (!sLibraryLoaded) return;
        try {
            nativeSetSensitivity(level);
        } catch (Throwable t) {
            Log.e(TAG, "nativeSetSensitivity failed: " + t.getMessage(), t);
        }
    }

    // 引擎未啟動時回傳 -1
    public static int getSensitivity() {
        if (!sLibraryLoaded) return -1;
        try {
            return nativeGetSensitivity();
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetSensitivity failed: " + t.getMessage(), t);
            return -1;
        }
    }

    public static void triggerTestAlert() {
        if (!sLibraryLoaded) return;
        try {
            nativeTriggerTestAlert();
        } catch (Throwable t) {
            Log.e(TAG, "nativeTriggerTestAlert failed: " + t.getMessage(), t);
        }
    }

    public static void sendFrame(byte[] frameData, int width, int height, int rotation) {
        if (!sLibraryLoaded || frameData == null) return;
        try {
            nativeSendFrame(frameData, width, height, rotation);
        } catch (Throwable t) {
            Log.e(TAG, "nativeSendFrame failed: " + t.getMessage(), t);
        }
    }

    /**
     * MediaPipe 偵測結果：normalizedXyz 為 0~1 正規化特徵點 (x, y, z) 依序排列，沒有臉時傳 null；
     * width / height 為實際分析的畫面尺寸；blink 分數 0 睜 ~ 1 閉，未提供時傳負值。只送數值，影像不送進 C++。
     */
    public static void sendLandmarks(float[] normalizedXyz, int width, int height, int rotation,
                                     float blinkLeft, float blinkRight, float lookDown) {
        if (!sLibraryLoaded) return;
        try {
            nativeSendLandmarks(normalizedXyz, width, height, rotation, blinkLeft, blinkRight, lookDown);
        } catch (Throwable t) {
            Log.e(TAG, "nativeSendLandmarks failed: " + t.getMessage(), t);
        }
    }

    // 自動畫面方向搜尋目前要額外旋轉的角度 (0 / 90 / 270)
    public static int getExtraRotation() {
        if (!sLibraryLoaded) return 0;
        try {
            return nativeGetExtraRotation();
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetExtraRotation failed: " + t.getMessage(), t);
            return 0;
        }
    }

    // 螢幕關閉時暫停引擎 (期間視同離座)，螢幕開啟後恢復
    public static void pauseEngine() {
        if (!sLibraryLoaded) return;
        try {
            nativePauseEngine();
        } catch (Throwable t) {
            Log.e(TAG, "nativePauseEngine failed: " + t.getMessage(), t);
        }
    }

    public static void resumeEngine() {
        if (!sLibraryLoaded) return;
        try {
            nativeResumeEngine();
        } catch (Throwable t) {
            Log.e(TAG, "nativeResumeEngine failed: " + t.getMessage(), t);
        }
    }

    // 交叉設計組別 ("A" / "B")；選定後鎖定，回傳 false 代表無效或已選了另一組
    public static boolean setStudyGroup(String group) {
        if (!sLibraryLoaded || group == null) return false;
        try {
            return nativeSetStudyGroup(group);
        } catch (Throwable t) {
            Log.e(TAG, "nativeSetStudyGroup failed: " + t.getMessage(), t);
            return false;
        }
    }

    // 尚未分組或引擎未啟動時回傳空字串
    public static String getStudyGroup() {
        if (!sLibraryLoaded) return "";
        try {
            String g = nativeGetStudyGroup();
            return g == null ? "" : g;
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetStudyGroup failed: " + t.getMessage(), t);
            return "";
        }
    }

    // 提醒出現時的眼睛疲勞自評 (0~10；-1 = 略過或逾時)
    public static void recordEyeFatigueResponse(long alertTimeMs, int eyeFatigue, float responseSec) {
        if (!sLibraryLoaded) return;
        try {
            nativeRecordEyeFatigueResponse(alertTimeMs, eyeFatigue, responseSec);
        } catch (Throwable t) {
            Log.e(TAG, "nativeRecordEyeFatigueResponse failed: " + t.getMessage(), t);
        }
    }

    // 冷卻或快篩非採樣時段，相機應關閉
    public static boolean isCameraSuspended() {
        if (!sLibraryLoaded) return false;
        try {
            return nativeIsCameraSuspended();
        } catch (Throwable t) {
            Log.e(TAG, "nativeIsCameraSuspended failed: " + t.getMessage(), t);
            return false;
        }
    }

    // 引擎未啟動時回傳空字串，由 UI 顯示「--」
    public static String getSubjectUuid() {
        if (!sLibraryLoaded) return "";
        try {
            return nativeGetSubjectUuid();
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetSubjectUuid failed: " + t.getMessage(), t);
            return "";
        }
    }

    // 引擎未啟動時回傳 0
    public static int getCurrentDay() {
        if (!sLibraryLoaded) return 0;
        try {
            return nativeGetCurrentDay();
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetCurrentDay failed: " + t.getMessage(), t);
            return 0;
        }
    }

    // 研究狀態 "Active" / "Locked" / "Completed"；引擎未啟動時為空字串
    public static String getStudyStatus() {
        if (!sLibraryLoaded) return "";
        try {
            String s = nativeGetStudyStatus();
            return s == null ? "" : s;
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetStudyStatus failed: " + t.getMessage(), t);
            return "";
        }
    }

    // 後測問卷待填寫；引擎未啟動時回傳 false
    public static boolean isPostTestPending() {
        if (!sLibraryLoaded) return false;
        try {
            return nativeIsPostTestPending();
        } catch (Throwable t) {
            Log.e(TAG, "nativeIsPostTestPending failed: " + t.getMessage(), t);
            return false;
        }
    }

    // 待填寫，且從未提醒、已跨日或距上次提醒已滿 minIntervalSec 秒
    public static boolean shouldRemindPostTest(long minIntervalSec) {
        if (!sLibraryLoaded) return false;
        try {
            return nativeShouldRemindPostTest(minIntervalSec);
        } catch (Throwable t) {
            Log.e(TAG, "nativeShouldRemindPostTest failed: " + t.getMessage(), t);
            return false;
        }
    }

    public static void markPostTestReminded() {
        if (!sLibraryLoaded) return;
        try {
            nativeMarkPostTestReminded();
        } catch (Throwable t) {
            Log.e(TAG, "nativeMarkPostTestReminded failed: " + t.getMessage(), t);
        }
    }

    // 每日上傳成功的標記日期 (YYYYMMDD)；第 14 天當晚上傳成功即進入後測門禁
    public static void markDailySynced(int dateInt) {
        if (!sLibraryLoaded) return;
        try {
            nativeMarkDailySynced(dateInt);
        } catch (Throwable t) {
            Log.e(TAG, "nativeMarkDailySynced failed: " + t.getMessage(), t);
        }
    }

    // 僅供 debug 版時間跳轉
    public static void debugSetStudyDay(int day) {
        if (!sLibraryLoaded || !BuildConfig.DEBUG) return;
        try {
            nativeDebugSetStudyDay(day);
        } catch (Throwable t) {
            Log.e(TAG, "nativeDebugSetStudyDay failed: " + t.getMessage(), t);
        }
    }

    public static String getCloudSyncPayloadJson() {
        if (!sLibraryLoaded) return "";
        try {
            return nativeGetCloudSyncPayloadJson();
        } catch (Throwable t) {
            Log.e(TAG, "nativeGetCloudSyncPayloadJson failed: " + t.getMessage(), t);
            return "";
        }
    }

    public static void stopEngine() {
        if (!sLibraryLoaded) return;
        try {
            nativeStopEngine();
        } catch (Throwable t) {
            Log.e(TAG, "nativeStopEngine failed: " + t.getMessage(), t);
        }
    }

    private static native boolean nativeInitEngine();
    private static native boolean nativeInitEngineWithPath(String storageDir);
    private static native boolean nativeIsEngineRunning();
    private static native void nativeBeginCalibration();
    private static native boolean nativeFinishCalibration();
    private static native boolean nativeHasSavedCalibration();
    private static native void nativeSetSimulatedEyeOpenness(float openness);
    private static native void nativeSendFrame(byte[] frameData, int width, int height, int rotation);
    private static native void nativeSendLandmarks(float[] normalizedXyz, int width, int height, int rotation,
                                                   float blinkLeft, float blinkRight, float lookDown);
    private static native int nativeGetExtraRotation();
    private static native void nativePauseEngine();
    private static native void nativeResumeEngine();
    private static native boolean nativeIsCameraSuspended();
    private static native boolean nativeSetStudyGroup(String group);
    private static native String nativeGetStudyGroup();
    private static native void nativeRecordEyeFatigueResponse(long alertTimeMs, int eyeFatigue, float responseSec);
    private static native String nativeGetTelemetryJson();
    private static native String nativeConsumeAlertJson();
    private static native String nativeGetSubjectUuid();
    private static native int nativeGetCurrentDay();
    private static native String nativeGetCloudSyncPayloadJson();
    private static native String nativeGetStudyStatus();
    private static native boolean nativeIsPostTestPending();
    private static native boolean nativeShouldRemindPostTest(long minIntervalSec);
    private static native void nativeMarkPostTestReminded();
    private static native void nativeMarkDailySynced(int dateInt);
    private static native void nativeDebugSetStudyDay(int day);
    private static native String nativeSubmitQuestionnaire(String surveyData);
    private static native String nativeGetUnlockToken();
    private static native void nativeSetSensitivity(int level);
    private static native int nativeGetSensitivity();
    private static native void nativeTriggerTestAlert();
    private static native void nativeStopEngine();
}
