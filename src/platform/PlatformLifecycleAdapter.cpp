#include "PlatformLifecycleAdapter.hpp"
#include <sstream>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#endif

namespace efd {

PlatformLifecycleAdapter::PlatformLifecycleAdapter(PlatformType platform)
    : m_platform(platform),
      m_currentState(AppLifecycleState::Active),
      m_backgroundStartTime(std::chrono::system_clock::now()) {
}

PlatformLifecycleAdapter::~PlatformLifecycleAdapter() = default;

PlatformType PlatformLifecycleAdapter::getPlatformType() const {
    return m_platform;
}

std::string PlatformLifecycleAdapter::getPlatformName() const {
    switch (m_platform) {
        case PlatformType::Windows: return "Windows (x64/ARM64)";
        case PlatformType::Android: return "Android (NDK/Java)";
        default:                    return "Generic C++ Platform";
    }
}

AppLifecycleState PlatformLifecycleAdapter::getCurrentState() const {
    return m_currentState.load();
}

void PlatformLifecycleAdapter::setLifecycleCallback(LifecycleCallback callback) {
    std::lock_guard<std::mutex> lock(m_callbackMutex);
    m_callback = std::move(callback);
}

void PlatformLifecycleAdapter::transitionTo(AppLifecycleState newState, const std::string& details) {
    AppLifecycleState prevState = m_currentState.exchange(newState);
    if (prevState == newState) {
        return; // 狀態未改變
    }

    int64_t backgroundElapsed = 0;
    auto now = std::chrono::system_clock::now();

    // 處理進入與離開背景的時間統計
    if (newState == AppLifecycleState::Background || newState == AppLifecycleState::Suspended) {
        m_backgroundStartTime = now;
    } else if (prevState == AppLifecycleState::Background || prevState == AppLifecycleState::Suspended) {
        backgroundElapsed = std::chrono::duration_cast<std::chrono::seconds>(now - m_backgroundStartTime).count();
        m_lastBackgroundDurationSec = backgroundElapsed;
    }

    LifecycleEvent event;
    event.previousState = prevState;
    event.currentState = newState;
    event.elapsedBackgroundSeconds = backgroundElapsed;
    event.details = details.empty() ? ("Transition to " + std::to_string(static_cast<int>(newState))) : details;

    std::lock_guard<std::mutex> lock(m_callbackMutex);
    if (m_callback) {
        m_callback(event);
    }
}

void PlatformLifecycleAdapter::notifySystemSleep() {
    transitionTo(AppLifecycleState::Suspended, "System sleep / screen locked event");
}

void PlatformLifecycleAdapter::notifySystemWake() {
    transitionTo(AppLifecycleState::Resumed, "System woke up / screen unlocked (Hot Resume)");
}

bool PlatformLifecycleAdapter::supportsForegroundService() const {
    return (m_platform == PlatformType::Android);
}

bool PlatformLifecycleAdapter::supportsSystemTray() const {
    return (m_platform == PlatformType::Windows);
}

bool PlatformLifecycleAdapter::supportsHotResume() const {
    return (m_platform == PlatformType::Android);
}

namespace {
#ifdef _WIN32
const wchar_t* kRunKeyPath = L"Software\\Microsoft\\Windows\\CurrentVersion\\Run";
const wchar_t* kRunValueName = L"EFD_FatigueMonitor";

// 舊版同時建立「啟動」資料夾捷徑與登錄檔，開機會啟動兩次；現在只用登錄檔，捷徑一律清除
std::wstring legacyStartupShortcutPath() {
    wchar_t appDataPath[MAX_PATH];
    if (GetEnvironmentVariableW(L"APPDATA", appDataPath, MAX_PATH) > 0) {
        return std::wstring(appDataPath) + L"\\Microsoft\\Windows\\Start Menu\\Programs\\Startup\\EFD_FatigueMonitor.lnk";
    }
    return L"";
}
#endif
} // anonymous namespace

bool PlatformLifecycleAdapter::isAutoStartEnabled() const {
#ifdef _WIN32
    HKEY hKey;
    if (RegOpenKeyExW(HKEY_CURRENT_USER, kRunKeyPath, 0, KEY_READ, &hKey) != ERROR_SUCCESS) {
        return false;
    }
    DWORD type = 0;
    LONG result = RegQueryValueExW(hKey, kRunValueName, nullptr, &type, nullptr, nullptr);
    RegCloseKey(hKey);
    return (result == ERROR_SUCCESS);
#else
    // Android 不支援由 App 設定開機自動啟動 (改由開機通知提醒)
    return false;
#endif
}

bool PlatformLifecycleAdapter::setAutoStartEnabled(bool enable) {
#ifdef _WIN32
    std::wstring lnkPath = legacyStartupShortcutPath();
    if (!lnkPath.empty()) {
        DeleteFileW(lnkPath.c_str());
    }

    HKEY hKey;
    if (RegOpenKeyExW(HKEY_CURRENT_USER, kRunKeyPath, 0, KEY_SET_VALUE, &hKey) != ERROR_SUCCESS) {
        return false;
    }
    LONG result = ERROR_SUCCESS;
    if (enable) {
        wchar_t exePath[MAX_PATH];
        DWORD len = GetModuleFileNameW(nullptr, exePath, MAX_PATH);
        if (len == 0 || len >= MAX_PATH) {
            RegCloseKey(hKey);
            return false;
        }
        // main_gui 啟動時會把工作目錄切回執行檔所在目錄，因此不需另外指定 WorkingDirectory
        std::wstring quoted = L"\"" + std::wstring(exePath) + L"\" --background";
        result = RegSetValueExW(hKey, kRunValueName, 0, REG_SZ,
                                reinterpret_cast<const BYTE*>(quoted.c_str()),
                                static_cast<DWORD>((quoted.length() + 1) * sizeof(wchar_t)));
    } else {
        result = RegDeleteValueW(hKey, kRunValueName);
        if (result == ERROR_FILE_NOT_FOUND) result = ERROR_SUCCESS;
    }
    RegCloseKey(hKey);
    return result == ERROR_SUCCESS;
#else
    (void)enable;
    return false;
#endif
}

bool PlatformLifecycleAdapter::refreshAutoStartPath() {
#ifdef _WIN32
    HKEY hKey;
    if (RegOpenKeyExW(HKEY_CURRENT_USER, kRunKeyPath, 0, KEY_READ, &hKey) != ERROR_SUCCESS) {
        return false;
    }
    wchar_t current[1024] = {};
    DWORD size = sizeof(current) - sizeof(wchar_t);
    DWORD type = 0;
    LONG result = RegQueryValueExW(hKey, kRunValueName, nullptr, &type,
                                   reinterpret_cast<BYTE*>(current), &size);
    RegCloseKey(hKey);
    if (result != ERROR_SUCCESS) {
        return false; // 未啟用開機自動啟動
    }

    wchar_t exePath[MAX_PATH];
    DWORD len = GetModuleFileNameW(nullptr, exePath, MAX_PATH);
    if (len == 0 || len >= MAX_PATH) {
        return false;
    }
    const std::wstring expected = L"\"" + std::wstring(exePath) + L"\" --background";
    if (_wcsicmp(current, expected.c_str()) == 0) {
        return false;
    }
    return setAutoStartEnabled(true);
#else
    return false;
#endif
}

#ifdef _WIN32
namespace {
const wchar_t* kDailyTaskName = L"EFD_DailyLaunch";
const wchar_t* kEfdRegKey = L"Software\\EFD";
const wchar_t* kAutoStartDefaultValue = L"AutoStartDefaultApplied";

std::wstring xmlEscape(const std::wstring& s) {
    std::wstring out;
    for (wchar_t c : s) {
        switch (c) {
        case L'&': out += L"&amp;"; break;
        case L'<': out += L"&lt;"; break;
        case L'>': out += L"&gt;"; break;
        case L'"': out += L"&quot;"; break;
        default: out += c; break;
        }
    }
    return out;
}

// 以隱藏視窗執行 schtasks.exe，等待結束並回傳是否成功 (結束代碼 0)
bool runSchtasks(const std::wstring& args) {
    wchar_t sysDir[MAX_PATH] = {};
    GetSystemDirectoryW(sysDir, MAX_PATH);
    std::wstring cmd = L"\"" + std::wstring(sysDir) + L"\\schtasks.exe\" " + args;
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION pi{};
    if (!CreateProcessW(nullptr, cmd.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
        return false;
    }
    DWORD exitCode = 1;
    if (WaitForSingleObject(pi.hProcess, 15000) == WAIT_OBJECT_0) {
        GetExitCodeProcess(pi.hProcess, &exitCode);
    }
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return exitCode == 0;
}
} // anonymous namespace
#endif

bool PlatformLifecycleAdapter::setDailyLaunchTaskEnabled(bool enable) {
#ifdef _WIN32
    if (!enable) {
        runSchtasks(L"/Delete /F /TN \"" + std::wstring(kDailyTaskName) + L"\"");
        return true;   // 本來就不存在也算完成
    }
    wchar_t exePath[MAX_PATH];
    DWORD len = GetModuleFileNameW(nullptr, exePath, MAX_PATH);
    if (len == 0 || len >= MAX_PATH) return false;
    std::wstring exe(exePath);
    std::wstring dir = exe.substr(0, exe.find_last_of(L"\\/"));

    // 以 XML 建立：schtasks 指令列預設「使用電池時不啟動」且 72 小時後強制結束，筆電受試者會失效
    std::wstring xml =
        L"<?xml version=\"1.0\" encoding=\"UTF-16\"?>\r\n"
        L"<Task version=\"1.2\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\">\r\n"
        L"  <RegistrationInfo><Description>EFD 研究期間每日 21:00 確認背景偵測與後測問卷提醒</Description></RegistrationInfo>\r\n"
        L"  <Triggers><CalendarTrigger><StartBoundary>2026-01-01T21:00:00</StartBoundary>"
        L"<ScheduleByDay><DaysInterval>1</DaysInterval></ScheduleByDay></CalendarTrigger></Triggers>\r\n"
        L"  <Principals><Principal id=\"Author\"><LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals>\r\n"
        L"  <Settings>\r\n"
        L"    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>\r\n"
        L"    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>\r\n"
        L"    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>\r\n"
        L"    <StartWhenAvailable>true</StartWhenAvailable>\r\n"
        L"    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>\r\n"
        L"    <Enabled>true</Enabled>\r\n"
        L"  </Settings>\r\n"
        L"  <Actions Context=\"Author\"><Exec><Command>" + xmlEscape(exe) + L"</Command><Arguments>--background</Arguments>"
        L"<WorkingDirectory>" + xmlEscape(dir) + L"</WorkingDirectory></Exec></Actions>\r\n"
        L"</Task>\r\n";

    wchar_t tempDir[MAX_PATH] = {};
    GetTempPathW(MAX_PATH, tempDir);
    std::wstring xmlPath = std::wstring(tempDir) + L"efd_daily_task.xml";
    HANDLE h = CreateFileW(xmlPath.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_TEMPORARY, nullptr);
    if (h == INVALID_HANDLE_VALUE) return false;
    DWORD written = 0;
    const wchar_t bom = 0xFEFF;   // UTF-16 LE
    WriteFile(h, &bom, sizeof(bom), &written, nullptr);
    WriteFile(h, xml.data(), static_cast<DWORD>(xml.size() * sizeof(wchar_t)), &written, nullptr);
    CloseHandle(h);

    bool ok = runSchtasks(L"/Create /F /TN \"" + std::wstring(kDailyTaskName) + L"\" /XML \"" + xmlPath + L"\"");
    DeleteFileW(xmlPath.c_str());
    return ok;
#else
    (void)enable;
    return false;
#endif
}

bool PlatformLifecycleAdapter::applyDefaultAutoStartOnce() {
#ifdef _WIN32
    HKEY hKey;
    if (RegCreateKeyExW(HKEY_CURRENT_USER, kEfdRegKey, 0, nullptr, 0, KEY_READ | KEY_SET_VALUE, nullptr, &hKey, nullptr) != ERROR_SUCCESS) {
        return false;
    }
    DWORD applied = 0;
    DWORD size = sizeof(applied);
    bool already = RegQueryValueExW(hKey, kAutoStartDefaultValue, nullptr, nullptr,
                                    reinterpret_cast<BYTE*>(&applied), &size) == ERROR_SUCCESS && applied != 0;
    bool changed = false;
    if (!already) {
        changed = isAutoStartEnabled() ? false : setAutoStartEnabled(true);
        applied = 1;
        RegSetValueExW(hKey, kAutoStartDefaultValue, 0, REG_DWORD, reinterpret_cast<const BYTE*>(&applied), sizeof(applied));
    }
    RegCloseKey(hKey);
    return changed;
#else
    return false;
#endif
}

std::string PlatformLifecycleAdapter::getStatusSummary() const {
    std::ostringstream oss;
    oss << "[" << getPlatformName() << "] State: ";
    switch (m_currentState.load()) {
        case AppLifecycleState::Active:      oss << "Active (Foreground 60FPS)"; break;
        case AppLifecycleState::Background:  oss << "Background Service"; break;
        case AppLifecycleState::Suspended:   oss << "Suspended (Sleep)"; break;
        case AppLifecycleState::Resumed:     oss << "Resumed (Hot-Resume)"; break;
        case AppLifecycleState::Terminating: oss << "Terminating"; break;
    }
    if (m_lastBackgroundDurationSec > 0) {
        oss << " | Last Background: " << m_lastBackgroundDurationSec << "s";
    }
    return oss.str();
}

} // namespace efd

