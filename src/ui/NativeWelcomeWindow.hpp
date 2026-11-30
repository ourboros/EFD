#pragma once

#include "Theme.hpp"
#include "engine/AsyncPipelineEngine.hpp"
#include "platform/windows/SystemTrayManager.hpp"
#include "ui/FatigueFloatingIndicator.hpp"
#include "vision/CameraService.hpp"
#include <atomic>
#include <chrono>
#include <string>
#include <memory>
#include <vector>
#include <algorithm>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <windowsx.h>
#include <objidl.h>
#include <gdiplus.h>
#endif

namespace efd {

enum class UIStage : uint8_t {
    Welcome,                // 階段 1: 歡迎介面 (Logo + 感謝協助測試EFD + 開始按鈕)
    GroupSelection,         // 交叉設計分組 (研究人員選擇 A / B 組，選定後鎖定)
    CalibrationInstruction, // 階段 2: 說明與演示預覽介面 (預覽動畫視窗 + 3大操作指南 + 「我準備好了」按鈕)
    CountdownWait,          // 階段 3: 3 秒倒數計時等待 (3 -> 2 -> 1 -> 開始！)
    ActiveCalibration,      // 階段 4: 實際多點眼動提取 (黃點全螢幕多點移動採樣)
    CalibrationResult,      // 階段 5: 測驗完成提示 (個人化基準數值卡片 + 進入監控中心)
    MainDashboard,          // 階段 6: 即時疲勞監控中心 (動態跳動實時數據)
    SettingsPanel,          // 階段 7: 設定與重測眼動數據畫面 (靈敏度、相機切換、立即重測)
    StudyCompletedGate,     // 階段 8: 施測結束門禁 (資產 5.png: 「施測結束，請填寫後測問卷並解除安裝系統」)
    QuestionnaireSubmitted  // 階段 9: 後測問卷填寫完成 (資產 6.png: 「填寫成功!感謝您協助施測」)
};

// 僅供測試：以指令列參數模擬研究天數 (--debug-study-day N、--debug-mark-synced)，啟用時不上傳研究試算表
struct DebugStudyOptions {
    int studyDay = 0;               // > 0 時跳到第 N 天 (15 = 已過第 14 天)
    bool markSyncedToday = false;   // 模擬當晚 21:00 上傳成功
    bool testAlert = false;         // 啟動 5 秒後跳出一次疲勞自評對話框 (測試主視窗隱藏時是否看得到)
    bool enabled() const { return studyDay > 0 || markSyncedToday || testAlert; }
};

class NativeWelcomeWindow {
public:
    explicit NativeWelcomeWindow(int width = 960, int height = 640, bool startInBackground = false,
                                 const DebugStudyOptions& debug = {});
    ~NativeWelcomeWindow();

    int run();
    AsyncPipelineEngine& getEngine() { return m_engine; }

    void showMainWindow();
    void toggleFloatingHUD();
    void minimizeToTray();
    void setStage(UIStage stage);

private:
    int m_width;
    int m_height;
    bool m_startInBackground = false;
    AsyncPipelineEngine m_engine;
    bool m_studyCompleted = false;        // 已填寫後測問卷：研究結束，不再偵測
    bool m_debugStudyOptions = false;     // 以 --debug-study-day 等參數測試 (不上傳、不建立排程)
    bool m_debugTestAlert = false;
    int64_t m_lastCompletionUploadTryMs = 0;
    static constexpr int64_t kPostTestRemindIntervalSec = 2 * 3600;   // 同一天內再次跳出問卷頁的間隔
    UIStage m_currentStage = UIStage::Welcome;

    // 即時遙測數據快照 (用於儀表板繪製)
    EngineTelemetry m_latestTelemetry;
    std::string m_dashboardMessage = "EFD 系統即時監控中...";

    // 系統設定狀態 (全部支援 Toggle Switch 滑動開關模式)
    bool m_soundAlertEnabled = true;
    // 靈敏度 Toggle 的狀態直接讀寫引擎 (m_engine.getSensitivity())，並保存在設定檔
    bool m_autoSyncNightly = true;        // 每晚 21:00 自動上傳數據 Toggle
    bool m_syntheticCameraMode = false;

#ifdef _WIN32
    HWND m_hwnd = nullptr;
    ULONG_PTR m_gdiplusToken = 0;
    std::unique_ptr<Gdiplus::Image> m_logoImage;   // 資產 4.png
    std::unique_ptr<Gdiplus::Image> m_asset5Image; // 資產 5.png (施測結束)
    std::unique_ptr<Gdiplus::Image> m_asset6Image; // 資產 6.png (填寫成功)

    // 原生系統托盤與置頂懸浮指標 HUD
    SystemTrayManager m_trayManager;
    FatigueFloatingIndicator m_floatingIndicator;

    // 動畫與時間計算
    float m_animTimeSec = 0.0f;
    float m_stageTimeSec = 0.0f;
    std::chrono::steady_clock::time_point m_lastAlertNotificationTime{};
    float m_calibratedUserBiasX = 0.0f;
    float m_calibratedUserBiasY = 0.0f;
    bool m_userPositionBiasDetected = false;

    // 階段 2 預覽演示動畫座標
    float m_demoDotX = 0.5f;
    float m_demoDotY = 0.5f;

    // 階段 4 實際校準動畫座標與進度
    float m_targetDotX = 0.5f;
    float m_targetDotY = 0.5f;
    float m_calibrationProgress = 0.0f;
    bool m_lastCalibrationOk = true;      // 最近一次校準是否取得足夠有效人臉幀
    bool m_recalibrationNoticePending = false; // 舊校準無效，啟動後需提醒重新校準
    float m_countdownFaceSec = 0.0f;      // 倒數頁連續偵測到臉的秒數 (偵測到臉才倒數)
    bool m_calibrationExtended = false;   // 校準是否因有效畫面不足而延長
    // 監控畫面顯示用的在座狀態：連續 3 秒未偵測到臉才顯示離座 (遙測執行緒寫入、繪圖執行緒讀取)
    std::atomic<bool> m_displayPresent{true};
    std::chrono::steady_clock::time_point m_noFaceSince{};
    bool m_noFaceTiming = false;

    // 頂部導覽列按鈕區域 (Tab Navigation)
    std::vector<RECT> m_navTabRects;
    int m_hoveredNavTab = -1;

    // 按鈕區域
    RECT m_startBtnRect{};
    RECT m_groupABtnRect{};
    RECT m_groupBBtnRect{};
    RECT m_groupBackBtnRect{};
    RECT m_readyBtnRect{};
    RECT m_backWelcomeBtnRect{};
    RECT m_skipCalibBtnRect{};
    RECT m_skipCountdownBtnRect{};
    RECT m_proceedDashboardBtnRect{};
    RECT m_closeBgResultBtnRect{};
    RECT m_restartCalibBtnRect{};
    RECT m_recalibBtnRect{};
    RECT m_settingsBtnRect{};
    RECT m_toggleFloatingBtnRect{};
    RECT m_minimizeTrayBtnRect{};
    RECT m_endStudyBtnRect{};
    RECT m_fillQuestionnaireBtnRect{};
    RECT m_returnDashboardBtnRect{};
    RECT m_exitAppBtnRect{};
    RECT m_saveSettingsBtnRect{};
    RECT m_recalibFromSettingsBtnRect{};
    RECT m_toggleSoundBtnRect{};
    RECT m_toggleCamModeBtnRect{};
    RECT m_sensitivityBtnRect{};
    RECT m_autoStartBtnRect{};    // 開機自動啟動按鈕
    RECT m_manualSyncBtnRect{};   // 手動立即同步數據按鈕
    RECT m_cameraPrevBtnRect{};   // 相機切換 ← 按鈕
    RECT m_cameraNextBtnRect{};   // 相機切換 → 按鈕
    RECT m_cameraRefreshBtnRect{}; // 重新掃描相機按鈕

    bool m_isHoveringStartBtn = false;
    bool m_isHoveringReadyBtn = false;
    bool m_isHoveringBackWelcomeBtn = false;
    bool m_isHoveringSkipCalibBtn = false;
    bool m_isHoveringProceedDashboardBtn = false;
    bool m_isHoveringCloseBgResultBtn = false;
    bool m_isHoveringRestartCalibBtn = false;
    bool m_isHoveringRecalibBtn = false;
    bool m_isHoveringSettingsBtn = false;
    bool m_isHoveringToggleFloatingBtn = false;
    bool m_isHoveringMinimizeTrayBtn = false;
    bool m_isHoveringEndStudyBtn = false;
    bool m_isHoveringFillQuestionnaireBtn = false;
    bool m_isHoveringReturnDashboardBtn = false;
    bool m_isHoveringExitAppBtn = false;
    bool m_isHoveringSaveSettingsBtn = false;
    bool m_isHoveringRecalibFromSettingsBtn = false;
    bool m_isHoveringToggleSoundBtn = false;
    bool m_isHoveringToggleCamModeBtn = false;
    bool m_isHoveringSensitivityBtn = false;
    bool m_isHoveringAutoStartBtn = false;
    bool m_isHoveringManualSyncBtn = false;
    bool m_isHoveringCameraPrevBtn = false;
    bool m_isHoveringCameraNextBtn = false;
    bool m_isHoveringCameraRefreshBtn = false;

    // 相機設備清單與選擇狀態
    std::vector<CameraDeviceInfo> m_cameraDevices;
    int m_selectedCameraIndex = 0;     // 當前選中的設備在 m_cameraDevices 中的索引
    std::string m_cameraErrorMsg;      // 切換相機時的錯誤訊息
    bool m_cameraListLoaded = false;   // 是否已掃描過設備清單

    static LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam);
    void onPaint(HWND hwnd);
    void onTimerTick();
    void handleMouseClick(int x, int y);

    // 繪製頂部全局快速導覽列
    void drawTopNavigationBar(Gdiplus::Graphics& g, int w, int h);

    // 各階段專屬 GDI+ 繪製函式
    void drawWelcomeScreen(Gdiplus::Graphics& g, int w, int h);
    void drawGroupSelection(Gdiplus::Graphics& g, int w, int h);
    void confirmStudyGroup(const std::string& group);
    // 提醒出現時詢問眼睛疲勞程度 (0~10)，在 UI 執行緒顯示
    void showEyeFatigueQuestion(int64_t alertTimeMs);
    void drawCalibrationInstruction(Gdiplus::Graphics& g, int w, int h);
    void drawCountdownWait(Gdiplus::Graphics& g, int w, int h);
    void drawActiveCalibration(Gdiplus::Graphics& g, int w, int h);
    void drawCalibrationResult(Gdiplus::Graphics& g, int w, int h);
    void drawMainDashboard(Gdiplus::Graphics& g, int w, int h);
    void drawSettingsPanel(Gdiplus::Graphics& g, int w, int h);
    void drawStudyCompletedGate(Gdiplus::Graphics& g, int w, int h);
    void drawQuestionnaireSubmitted(Gdiplus::Graphics& g, int w, int h);

    // 後測問卷待填寫：視窗被隱藏或不在問卷頁時，依提醒間隔重新顯示問卷頁並發通知
    void checkPostTestGate();
    // 研究期間的背景常駐：開機自動啟動 (只預設一次) 與每日 21:00 工作排程
    void ensureStudyBackgroundLaunch();
    // 填寫後測問卷：停止偵測、移除開機自動啟動與每日排程
    void finishStudyMonitoring();
    // 完成狀態尚未上傳成功時重試
    void uploadCompletionIfPending();
#endif
};

} // namespace efd
