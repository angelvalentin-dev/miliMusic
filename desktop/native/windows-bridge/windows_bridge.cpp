#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif

#include <windows.h>
#include <unknwn.h>
#include <mmdeviceapi.h>
#include <functiondiscoverykeys_devpkey.h>
#include <endpointvolume.h>
#include <propsys.h>
#include <sapi.h>
#include <wlanapi.h>
#include <userconsentverifierinterop.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Security.Credentials.UI.h>

#include <atomic>
#include <cwctype>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

namespace {

using DeviceChangeCallback = void(__stdcall*)();

// PKEY_AudioEndpoint_FormFactor oficial de mmdeviceapi.h (evita LNK2019 por orden de INITGUID).
constexpr PROPERTYKEY kPkeyAudioEndpointFormFactor = {
    { 0x1da5d803, 0xd492, 0x4edd, { 0x8c, 0x23, 0xe0, 0xc0, 0xff, 0xee, 0x7f, 0x0e } },
    0
};

std::mutex g_mutex;
IMMDeviceEnumerator* g_enumerator = nullptr;
DeviceChangeCallback g_deviceCallback = nullptr;
ISpVoice* g_voice = nullptr;
bool g_comReady = false;

// Clasifica el tipo de salida de audio según FormFactor y nombre del dispositivo.
std::wstring ClassifyDeviceType(EndpointFormFactor ff, const std::wstring& name) {
    std::wstring lower = name;
    for (auto& ch : lower) ch = static_cast<wchar_t>(std::towlower(ch));
    if (lower.find(L"bluetooth") != std::wstring::npos ||
        lower.find(L"airpods") != std::wstring::npos ||
        lower.find(L"buds") != std::wstring::npos ||
        lower.find(L"wh-") != std::wstring::npos ||
        lower.find(L"wf-") != std::wstring::npos ||
        lower.find(L"hands-free") != std::wstring::npos) {
        return L"BLUETOOTH";
    }
    if (lower.find(L"usb") != std::wstring::npos ||
        lower.find(L"dac") != std::wstring::npos ||
        ff == Headphones || ff == Headset) {
        return L"WIRED_OR_USB";
    }
    if (ff == Speakers || ff == LineLevel || ff == DigitalAudioDisplayDevice) {
        return L"SPEAKER";
    }
    return L"OTHER";
}

// Implementación COM de IMMNotificationClient para detectar conexiones/desconexiones en vivo.
class DeviceNotificationClient final : public IMMNotificationClient {
    std::atomic<LONG> refCount_{1};

public:
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++refCount_); }
    ULONG STDMETHODCALLTYPE Release() override {
        LONG r = --refCount_;
        if (r == 0) delete this;
        return static_cast<ULONG>(r);
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, VOID** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(IMMNotificationClient)) {
            *ppv = static_cast<IMMNotificationClient*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }

    void Notify() {
        DeviceChangeCallback cb = nullptr;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            cb = g_deviceCallback;
        }
        if (cb) cb();
    }

    HRESULT STDMETHODCALLTYPE OnDeviceStateChanged(LPCWSTR, DWORD) override {
        Notify();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnDeviceAdded(LPCWSTR) override {
        Notify();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnDeviceRemoved(LPCWSTR) override {
        Notify();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnDefaultDeviceChanged(EDataFlow flow, ERole role, LPCWSTR) override {
        if (flow == eRender && (role == eMultimedia || role == eConsole)) Notify();
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE OnPropertyValueChanged(LPCWSTR, const PROPERTYKEY) override {
        return S_OK;
    }
};

DeviceNotificationClient* g_notifClient = nullptr;

void EnsureCom() {
    if (!g_comReady) {
        HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        if (SUCCEEDED(hr) || hr == RPC_E_CHANGED_MODE) {
            g_comReady = true;
        }
    }
}

std::wstring SanitizeField(const std::wstring& s) {
    std::wstring out = s;
    for (auto& c : out) {
        if (c == L'\t' || c == L'\n' || c == L'\r') c = L' ';
    }
    return out;
}

}  // namespace

extern "C" {

// Registra notificaciones WASAPI en tiempo real de salidas de audio.
__declspec(dllexport) int __stdcall winbridge_init_audio_watcher(DeviceChangeCallback cb) {
    std::lock_guard<std::mutex> lock(g_mutex);
    EnsureCom();
    g_deviceCallback = cb;
    if (!g_enumerator) {
        HRESULT hr = CoCreateInstance(
            __uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
            __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(&g_enumerator));
        if (FAILED(hr) || !g_enumerator) return 0;
    }
    if (!g_notifClient) {
        g_notifClient = new DeviceNotificationClient();
        g_enumerator->RegisterEndpointNotificationCallback(g_notifClient);
    }
    return 1;
}

// Enumera dispositivos activos de salida de audio en formato TSV: id\tname\ttype\tisDefault\n
__declspec(dllexport) int __stdcall winbridge_list_audio_devices(wchar_t* buffer, int bufferChars) {
    if (!buffer || bufferChars <= 1) return 0;
    EnsureCom();

    IMMDeviceEnumerator* enumerator = nullptr;
    HRESULT hr = CoCreateInstance(
        __uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
        __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(&enumerator));
    if (FAILED(hr) || !enumerator) return 0;

    std::wstring defaultId;
    IMMDevice* defDev = nullptr;
    if (SUCCEEDED(enumerator->GetDefaultAudioEndpoint(eRender, eMultimedia, &defDev)) && defDev) {
        LPWSTR idStr = nullptr;
        if (SUCCEEDED(defDev->GetId(&idStr)) && idStr) {
            defaultId = idStr;
            CoTaskMemFree(idStr);
        }
        defDev->Release();
    }

    IMMDeviceCollection* collection = nullptr;
    std::wstringstream ss;
    if (SUCCEEDED(enumerator->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, &collection)) && collection) {
        UINT count = 0;
        collection->GetCount(&count);
        for (UINT i = 0; i < count; ++i) {
            IMMDevice* dev = nullptr;
            if (FAILED(collection->Item(i, &dev)) || !dev) continue;
            LPWSTR idStr = nullptr;
            std::wstring id;
            if (SUCCEEDED(dev->GetId(&idStr)) && idStr) {
                id = idStr;
                CoTaskMemFree(idStr);
            }
            IPropertyStore* props = nullptr;
            std::wstring name = L"Audio Output";
            EndpointFormFactor ff = UnknownFormFactor;
            if (SUCCEEDED(dev->OpenPropertyStore(STGM_READ, &props)) && props) {
                PROPVARIANT pvName;
                PropVariantInit(&pvName);
                if (SUCCEEDED(props->GetValue(PKEY_Device_FriendlyName, &pvName)) && pvName.vt == VT_LPWSTR && pvName.pwszVal) {
                    name = pvName.pwszVal;
                }
                PropVariantClear(&pvName);

                PROPVARIANT pvFf;
                PropVariantInit(&pvFf);
                if (SUCCEEDED(props->GetValue(kPkeyAudioEndpointFormFactor, &pvFf)) && pvFf.vt == VT_UI4) {
                    ff = static_cast<EndpointFormFactor>(pvFf.ulVal);
                }
                PropVariantClear(&pvFf);
                props->Release();
            }
            dev->Release();
            std::wstring type = ClassifyDeviceType(ff, name);
            bool isDef = (!defaultId.empty() && id == defaultId);
            ss << SanitizeField(id) << L"\t" << SanitizeField(name) << L"\t" << type << L"\t" << (isDef ? L"1" : L"0") << L"\n";
        }
        collection->Release();
    }
    enumerator->Release();

    std::wstring result = ss.str();
    int toCopy = static_cast<int>(result.size());
    if (toCopy >= bufferChars) toCopy = bufferChars - 1;
    wcsncpy_s(buffer, static_cast<size_t>(bufferChars), result.c_str(), static_cast<size_t>(toCopy));
    buffer[toCopy] = L'\0';
    return toCopy;
}

// Verifica si Windows Hello está disponible en el equipo.
__declspec(dllexport) int __stdcall winbridge_hello_available() {
    try {
        using namespace winrt::Windows::Security::Credentials::UI;
        auto status = UserConsentVerifier::CheckAvailabilityAsync().get();
        return status == UserConsentVerifierAvailability::Available ? 1 : 0;
    } catch (...) {
        return 0;
    }
}

// Solicita confirmación biométrica Windows Hello vinculada al HWND de la ventana principal.
__declspec(dllexport) int __stdcall winbridge_hello_verify(HWND hwnd, const wchar_t* message) {
    try {
        using namespace winrt::Windows::Foundation;
        using namespace winrt::Windows::Security::Credentials::UI;
        auto interop = winrt::get_activation_factory<UserConsentVerifier, IUserConsentVerifierInterop>();
        winrt::hstring msg = message ? winrt::hstring(message) : winrt::hstring(L"Confirmar identidad en miliMusic");
        IAsyncOperation<UserConsentVerificationResult> op{nullptr};
        HWND target = hwnd ? hwnd : GetForegroundWindow();
        winrt::check_hresult(interop->RequestVerificationForWindowAsync(
            target,
            static_cast<HSTRING>(winrt::get_abi(msg)),
            winrt::guid_of<IAsyncOperation<UserConsentVerificationResult>>(),
            winrt::put_abi(op)));
        auto res = op.get();
        return res == UserConsentVerificationResult::Verified ? 1 : 0;
    } catch (...) {
        return 0;
    }
}

// Habla texto de forma asíncrona con SAPI5 (ISpVoice) y ajuste de velocidad (-10..10).
__declspec(dllexport) int __stdcall winbridge_tts_speak(const wchar_t* text, int rate, int volume) {
    if (!text || !*text) return 0;
    std::lock_guard<std::mutex> lock(g_mutex);
    EnsureCom();
    if (!g_voice) {
        HRESULT hr = CoCreateInstance(
            __uuidof(SpVoice), nullptr, CLSCTX_ALL,
            __uuidof(ISpVoice), reinterpret_cast<void**>(&g_voice));
        if (FAILED(hr) || !g_voice) return 0;
    }
    long clampedRate = rate < -10 ? -10 : (rate > 10 ? 10 : rate);
    USHORT clampedVol = volume < 0 ? 0 : (volume > 100 ? 100 : static_cast<USHORT>(volume));
    g_voice->SetRate(clampedRate);
    g_voice->SetVolume(clampedVol);
    HRESULT hr = g_voice->Speak(text, SPF_ASYNC | SPF_PURGEBEFORESPEAK, nullptr);
    return SUCCEEDED(hr) ? 1 : 0;
}

// Detiene la locución SAPI5 actual.
__declspec(dllexport) void __stdcall winbridge_tts_stop() {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_voice) {
        g_voice->Speak(L"", SPF_ASYNC | SPF_PURGEBEFORESPEAK, nullptr);
    }
}

// Obtiene el nombre del proceso de la ventana activa en primer plano.
__declspec(dllexport) int __stdcall winbridge_foreground_process(wchar_t* buffer, int bufferChars) {
    if (!buffer || bufferChars <= 1) return 0;
    HWND fg = GetForegroundWindow();
    if (!fg) return 0;
    DWORD pid = 0;
    GetWindowThreadProcessId(fg, &pid);
    if (!pid) return 0;
    HANDLE hProc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
    if (!hProc) return 0;
    DWORD size = static_cast<DWORD>(bufferChars);
    BOOL ok = QueryFullProcessImageNameW(hProc, 0, buffer, &size);
    CloseHandle(hProc);
    if (!ok) return 0;
    std::wstring full(buffer, size);
    size_t pos = full.find_last_of(L"\\/");
    std::wstring exe = (pos != std::wstring::npos) ? full.substr(pos + 1) : full;
    int len = static_cast<int>(exe.size());
    if (len >= bufferChars) len = bufferChars - 1;
    wcsncpy_s(buffer, static_cast<size_t>(bufferChars), exe.c_str(), static_cast<size_t>(len));
    buffer[len] = L'\0';
    return len;
}

// Obtiene el SSID de la red Wi-Fi activa en Windows vía Native Wifi API (wlanapi).
__declspec(dllexport) int __stdcall winbridge_current_wifi_ssid(wchar_t* buffer, int bufferChars) {
    if (!buffer || bufferChars <= 1) return 0;
    HANDLE hClient = nullptr;
    DWORD negotiated = 0;
    if (WlanOpenHandle(2, nullptr, &negotiated, &hClient) != ERROR_SUCCESS || !hClient) return 0;
    PWLAN_INTERFACE_INFO_LIST ifaceList = nullptr;
    int copied = 0;
    if (WlanEnumInterfaces(hClient, nullptr, &ifaceList) == ERROR_SUCCESS && ifaceList) {
        for (DWORD i = 0; i < ifaceList->dwNumberOfItems; ++i) {
            if (ifaceList->InterfaceInfo[i].isState != wlan_interface_state_connected) continue;
            DWORD dataSize = 0;
            PWLAN_CONNECTION_ATTRIBUTES conn = nullptr;
            if (WlanQueryInterface(
                    hClient,
                    &ifaceList->InterfaceInfo[i].InterfaceGuid,
                    wlan_intf_opcode_current_connection,
                    nullptr,
                    &dataSize,
                    reinterpret_cast<PVOID*>(&conn),
                    nullptr) == ERROR_SUCCESS && conn) {
                const DOT11_SSID& ssid = conn->wlanAssociationAttributes.dot11Ssid;
                if (ssid.uSSIDLength > 0) {
                    int wlen = MultiByteToWideChar(
                        CP_UTF8, 0,
                        reinterpret_cast<const char*>(ssid.ucSSID),
                        static_cast<int>(ssid.uSSIDLength),
                        buffer, bufferChars - 1);
                    if (wlen > 0) {
                        buffer[wlen] = L'\0';
                        copied = wlen;
                    }
                }
                WlanFreeMemory(conn);
                if (copied > 0) break;
            }
        }
        WlanFreeMemory(ifaceList);
    }
    WlanCloseHandle(hClient, nullptr);
    return copied;
}

// Libera recursos COM/WASAPI/SAPI5 al cerrar la aplicación.
__declspec(dllexport) void __stdcall winbridge_shutdown() {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_enumerator && g_notifClient) {
        g_enumerator->UnregisterEndpointNotificationCallback(g_notifClient);
    }
    if (g_notifClient) {
        g_notifClient->Release();
        g_notifClient = nullptr;
    }
    if (g_enumerator) {
        g_enumerator->Release();
        g_enumerator = nullptr;
    }
    if (g_voice) {
        g_voice->Release();
        g_voice = nullptr;
    }
    g_deviceCallback = nullptr;
}

}  // extern "C"
