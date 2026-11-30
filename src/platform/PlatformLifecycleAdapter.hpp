#pragma once

#include "efd/types.hpp"
#include <string>
#include <functional>
#include <chrono>
#include <atomic>
#include <mutex>

namespace efd {

enum class PlatformType : uint8_t {
    Windows,
    Android,
    Generic
};

enum class AppLifecycleState : uint8_t {
    Active,      // 前景活躍運行中
    Background,  // 切換至背景 (Android 後台服務)
    Suspended,   // 系統休眠或鎖屏掛起
    Resumed,     // 從休眠或背景中喚醒
    Terminating  // 應用程式關閉前夕
};

struct LifecycleEvent {
    AppLifecycleState previousState;
    AppLifecycleState currentState;
    int64_t elapsedBackgroundSeconds = 0;
    std::string details;
};

class PlatformLifecycleAdapter {
public:
    using LifecycleCallback = std::function<void(const LifecycleEvent& event)>;

    explicit PlatformLifecycleAdapter(PlatformType platform = PlatformType::Windows);
    ~PlatformLifecycleAdapter();

    // 取得當前運行的平台類型
    PlatformType getPlatformType() const;
    std::string getPlatformName() const;

    // 取得當前應用程式生命週期狀態
    AppLifecycleState getCurrentState() const;

    // 註冊生命週期變更回呼
    void setLifecycleCallback(LifecycleCallback callback);

    // 觸發生命週期轉換 (由各平台原生系統事件呼叫，如 Android Activity / Windows WndProc)
    void transitionTo(AppLifecycleState newState, const std::string& details = "");

    // 模擬或通知系統睡眠 / 進入背景
    void notifySystemSleep();

    // 模擬或通知系統喚醒 / 回到前景 (Hot Resume)
    void notifySystemWake();

    // 平台特定功能檢查
    bool supportsForegroundService() const;
    bool supportsSystemTray() const;
    bool supportsHotResume() const;

    // 開機自動啟動 (Windows 登錄檔；Android 不支援)
    bool isAutoStartEnabled() const;
    bool setAutoStartEnabled(bool enable);
    // 已啟用開機自動啟動時，把登錄的路徑更新為目前執行檔 (資料夾搬移、換新版或舊版 .bat 少了 --background 時，
    // 開機會找不到程式或彈出主視窗)；回傳是否有改寫
    bool refreshAutoStartPath();

    // 研究期間每天 21:00 由工作排程器以 --background 啟動 EFD (已在執行時只會通知既有程式檢查後測門禁)：
    // 受試者關掉 EFD 或開機自動啟動失效時，仍會恢復偵測，第 14 天以後也一定會跳出後測問卷。
    // 以目前執行檔路徑覆寫 (搬移資料夾後自動更新)；回傳是否成功
    bool setDailyLaunchTaskEnabled(bool enable);
    // 首次完成校準 (或舊版升級後第一次啟動) 時預設開啟開機自動啟動，只套用一次；
    // 之後受試者在設定頁關閉會被尊重。回傳是否這次套用了預設值
    bool applyDefaultAutoStartOnce();

    // 格式化當前平台狀態摘要
    std::string getStatusSummary() const;

private:
    PlatformType m_platform;
    std::atomic<AppLifecycleState> m_currentState{AppLifecycleState::Active};
    std::chrono::system_clock::time_point m_backgroundStartTime;
    int64_t m_lastBackgroundDurationSec = 0;

    mutable std::mutex m_callbackMutex;
    LifecycleCallback m_callback;
};

} // namespace efd

