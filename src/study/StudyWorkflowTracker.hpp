#pragma once

#include "efd/types.hpp"
#include <string>
#include <chrono>
#include <functional>
#include <mutex>

namespace efd {

enum class StudyStatus : uint8_t {
    ActiveMonitoring = 0,   // Day 1 ~ 14: 正常監控採樣 (第 14 天 21:00 上傳成功前)
    LockedForPostTest = 1,  // 第 14 天 21:00 上傳成功後或第 15 天起：等待後測問卷 (資產 5.png)，照常記錄與提醒
    CompletedUnlocked = 2   // 問卷填寫成功，已取得解鎖 Token (資產 6.png)
};

class StudyWorkflowTracker {
public:
    explicit StudyWorkflowTracker(const std::string& configPath = "efd_study_config.json");
    ~StudyWorkflowTracker() = default;

    void setConfigPath(const std::string& path);
    bool initialize();

    std::string getSubjectUuid() const;
    StudyStatus getStatus() const;
    int getCurrentDay() const;
    float getStudyProgressPercent() const;
    std::string getUnlockToken() const;

    // 上傳 JSON 的 status 欄位：Active / Locked / Completed
    static const char* statusLabel(StudyStatus status);

    // 推進科研天數 (支援 Time-Warp 加速測試)；day 可大於 14 (例如 15 = 已過第 14 天)，
    // 狀態依新天數重新計算 (已填寫問卷者不變)
    void setTimeWarpDay(int day);
    void advanceDay();

    // 時鐘注入 (單元測試模擬第 14 天 21:00、第 15 天等)；傳入空函式恢復系統時鐘
    using Clock = std::function<std::chrono::system_clock::time_point()>;
    void setClock(Clock clock);

    // 研究最後一天 (天數上限)；當天 21:00 上傳成功後或過了這一天即進入後測門禁
    static constexpr int kFinalStudyDay = 14;

    // 後測問卷待填寫 (門禁已鎖定且尚未取得憑證)
    bool isPostTestPending() const;
    // 是否該再提醒填寫問卷：待填寫，且從未提醒、已跨日或距上次提醒已滿 minIntervalSec 秒
    bool shouldRemindPostTest(int64_t minIntervalSec) const;
    void markPostTestReminded();
    int64_t getLastPostTestReminderSec() const;

    // 填寫後測問卷後的「完成」狀態是否已上傳成功 (失敗時下次開啟或稍後重試)
    bool isCompletionUploaded() const;
    void setCompletionUploaded(bool uploaded);

    // 觸發第 14 天施測結束門禁鎖定 (資產 5.png)
    void triggerPostStudyLock();

    // 提交後測問卷並獲取安全解鎖代碼 (資產 6.png)
    std::string submitQuestionnaire(const std::string& questionnairePayload);

    // 重設實驗週期 (供測試使用)
    void resetStudy(const std::string& newUuid = "");

    // 啟動次數與初始設定狀態 (判斷首次開啟或第二次及往後開啟)
    int getLaunchCount() const;
    bool isSecondOrSubsequentLaunch() const;
    bool isInitialSetupCompleted() const;
    void setInitialSetupCompleted(bool completed);

    // 初次校準成功：標記完成並保存個人化基準，下次啟動直接沿用
    void markInitialSetupCompleted(const CalibrationData& calibration);
    CalibrationData getSavedCalibration() const;

    // 提示靈敏度 (0 低 / 1 標準 / 2 高)，保存在設定檔中
    int getSensitivityLevel() const;
    void setSensitivityLevel(int level);

    // 交叉設計組別 ("A" / "B"；空字串 = 未分組，全程提醒)，由研究人員在歡迎介面後選擇，選定後鎖定
    // A 組：第 1-7 天只收數據、第 8-14 天提醒；B 組相反
    static constexpr int kCrossoverSwitchDay = 8;
    std::string getStudyGroup() const;
    bool setStudyGroup(const std::string& group);   // 只接受 "A" / "B"，已選定時不可更改
    bool areAlertsEnabledToday() const;
    static bool alertsEnabledFor(const std::string& group, int studyDay);

    // 雲端同步端點 (支援 Google 試算表 Web App 或科研中心 API)
    std::string getCloudSyncEndpoint() const;
    void setCloudSyncEndpoint(const std::string& endpoint);

    // 取得與更新最後成功同步科研數據的日期 (YYYYMMDD，用於防止重複上傳)
    int getLastSyncedDate() const;
    void setLastSyncedDate(int dateInt);
    int64_t getStudyStartTimestamp() const;

    // 起始日期 (YYYYMMDD) 與即時刷新天數
    int getStartDate() const;
    void setStartDate(int dateInt);
    int refreshStudyProgress();

private:
    std::string m_configPath;
    std::string m_subjectUuid;
    int m_currentDay = 1;
    StudyStatus m_status = StudyStatus::ActiveMonitoring;
    std::string m_unlockToken;
    int64_t m_studyStartTimestamp = 0;
    int m_startDate = 0;
    int m_launchCount = 0;
    bool m_hasCompletedInitialSetup = false;
    float m_savedBaselineEar = 0.0f;
    float m_savedEarStdDev = 0.0f;
    float m_savedThresholdEar = 0.0f;
    std::string m_cloudSyncEndpoint = kDefaultCloudSyncEndpoint;
    int m_lastSyncedDate = 0;
    int m_sensitivityLevel = 1;
    std::string m_studyGroup;
    int64_t m_lastPostTestReminderSec = 0;
    bool m_completionUploaded = false;
    Clock m_clock;
    mutable std::mutex m_mutex;

    int refreshStudyProgressUnlocked();
    bool initializeUnlocked();
    void resetInMemoryUnlocked();
    void warpToDayUnlocked(int day);
    static int toJdn(int y, int m, int d);
    static int fromJdn(int jdn);
    std::chrono::system_clock::time_point nowUnlocked() const;
    int64_t nowSecUnlocked() const;
    int todayDateIntUnlocked() const;
    static int dateIntOf(int64_t epochSec);

    void saveConfigUnlocked();
    void loadConfigUnlocked();
    std::string generateRandomUuid();
};

} // namespace efd

