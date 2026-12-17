/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

#include <jni.h>
#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "cphon/c_api.h"
#include "phon/client.hpp"
#include "phon/crash_report.hpp"
#include "phon/device_registry.hpp"
#include "phon/phon_gatt.hpp"
#include "phon/peq_studio.hpp"
#include "phon/protocol.hpp"
#include "phon/rcsp_ota.hpp"
#include "phon/transport.hpp"
#include "phon/ufw.hpp"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <iomanip>
#include <locale>
#include <memory>
#include <mutex>
#include <optional>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

class ScopedJniEnv {
public:
    explicit ScopedJniEnv(JavaVM* vm) : vm_(vm) {
        if (vm_ == nullptr) return;
        void* raw_env = nullptr;
        const jint status = vm_->GetEnv(&raw_env, JNI_VERSION_1_6);
        if (status == JNI_OK) {
            env_ = static_cast<JNIEnv*>(raw_env);
        } else if (status == JNI_EDETACHED) {
#ifdef __ANDROID__
            if (vm_->AttachCurrentThread(&env_, nullptr) == JNI_OK) {
                attached_ = true;
            }
#else
            if (vm_->AttachCurrentThread(&raw_env, nullptr) == JNI_OK) {
                env_ = static_cast<JNIEnv*>(raw_env);
                attached_ = true;
            }
#endif
        }
    }

    ~ScopedJniEnv() {
        if (attached_ && vm_ != nullptr) {
            vm_->DetachCurrentThread();
        }
    }

    ScopedJniEnv(const ScopedJniEnv&) = delete;
    ScopedJniEnv& operator=(const ScopedJniEnv&) = delete;

    [[nodiscard]] JNIEnv* get() const noexcept { return env_; }

private:
    JavaVM* vm_ = nullptr;
    JNIEnv* env_ = nullptr;
    bool attached_ = false;
};

std::string sanitize_single_line(std::string_view input) {
    std::string out;
    out.reserve(input.size());
    for (char c : input) {
        if (c == '\n' || c == '\r' || c == '|') {
            out.push_back(' ');
        } else {
            out.push_back(c);
        }
    }
    return out;
}

std::string escape_kv_multiline(std::string_view input) {
    std::string out;
    out.reserve(input.size() + 16u);
    for (char c : input) {
        if (c == '\\') {
            out += "\\\\";
        } else if (c == '\n') {
            out += "\\n";
        } else if (c == '\r') {
            out += "\\r";
        } else {
            out.push_back(c);
        }
    }
    return out;
}

/* Convert arbitrary UTF-8 (incl. 4-byte emoji) to UTF-16 so ART CheckJNI NewStringUTF never aborts. */
jstring new_jstring_utf8(JNIEnv* env, std::string_view utf8) {
    if (env == nullptr) return nullptr;
    std::u16string u16;
    u16.reserve(utf8.size());
    size_t i = 0;
    const size_t n = utf8.size();
    while (i < n) {
        const uint8_t b0 = static_cast<uint8_t>(utf8[i]);
        uint32_t cp = 0xFFFDu;
        size_t adv = 1u;
        if (b0 < 0x80u) {
            cp = b0;
        } else if ((b0 & 0xE0u) == 0xC0u && i + 1u < n) {
            const uint8_t b1 = static_cast<uint8_t>(utf8[i + 1u]);
            if ((b1 & 0xC0u) == 0x80u) {
                const uint32_t v = ((b0 & 0x1Fu) << 6u) | (b1 & 0x3Fu);
                if (v >= 0x80u) { cp = v; adv = 2u; }
            }
        } else if ((b0 & 0xF0u) == 0xE0u && i + 2u < n) {
            const uint8_t b1 = static_cast<uint8_t>(utf8[i + 1u]);
            const uint8_t b2 = static_cast<uint8_t>(utf8[i + 2u]);
            if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u) {
                const uint32_t v = ((b0 & 0x0Fu) << 12u) | ((b1 & 0x3Fu) << 6u) | (b2 & 0x3Fu);
                if (v >= 0x800u && !(v >= 0xD800u && v <= 0xDFFFu)) { cp = v; adv = 3u; }
            }
        } else if ((b0 & 0xF8u) == 0xF0u && i + 3u < n) {
            const uint8_t b1 = static_cast<uint8_t>(utf8[i + 1u]);
            const uint8_t b2 = static_cast<uint8_t>(utf8[i + 2u]);
            const uint8_t b3 = static_cast<uint8_t>(utf8[i + 3u]);
            if ((b1 & 0xC0u) == 0x80u && (b2 & 0xC0u) == 0x80u && (b3 & 0xC0u) == 0x80u) {
                const uint32_t v = ((b0 & 0x07u) << 18u) | ((b1 & 0x3Fu) << 12u) |
                                   ((b2 & 0x3Fu) << 6u) | (b3 & 0x3Fu);
                if (v >= 0x10000u && v <= 0x10FFFFu) { cp = v; adv = 4u; }
            }
        }
        i += adv;
        if (cp <= 0xFFFFu) {
            u16.push_back(static_cast<char16_t>(cp));
        } else {
            const uint32_t u = cp - 0x10000u;
            u16.push_back(static_cast<char16_t>(0xD800u + (u >> 10u)));
            u16.push_back(static_cast<char16_t>(0xDC00u + (u & 0x3FFu)));
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(u16.data()),
                          static_cast<jsize>(u16.size()));
}

bool is_hex_ascii(char c) noexcept {
    return (c >= '0' && c <= '9') ||
           (c >= 'a' && c <= 'f') ||
           (c >= 'A' && c <= 'F');
}

std::string sanitize_zero_pii_log(std::string_view input) {
    std::string out = sanitize_single_line(input);
    for (size_t i = 0; i + 17u <= out.size(); ++i) {
        const char sep = out[i + 2u];
        if (sep != ':' && sep != '-') continue;
        bool match = true;
        for (size_t b = 0; b < 6u; ++b) {
            const size_t base = i + b * 3u;
            if (!is_hex_ascii(out[base]) || !is_hex_ascii(out[base + 1u])) {
                match = false;
                break;
            }
            if (b < 5u && out[base + 2u] != sep) {
                match = false;
                break;
            }
        }
        if (match) {
            out.replace(i, 17u, "XX:XX:XX:XX:XX:XX");
            i += 16u;
        }
    }
    return out;
}

void jni_ota_log_error(std::string_view raw_msg) {
    const std::string clean = sanitize_zero_pii_log(raw_msg);
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_ERROR, "OpenHaylouOta", "%s", clean.c_str());
#else
    (void)clean;
#endif
}

std::string jstring_to_utf8(JNIEnv* env, jstring str) {
    if (str == nullptr) return {};
    const char* chars = env->GetStringUTFChars(str, nullptr);
    if (chars == nullptr) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(str, chars);
    return result;
}

std::vector<uint8_t> jbytearray_to_vec(JNIEnv* env, jbyteArray arr) {
    if (arr == nullptr) return {};
    const jsize len = env->GetArrayLength(arr);
    if (len <= 0) return {};
    std::vector<uint8_t> out(static_cast<size_t>(len));
    env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(out.data()));
    return out;
}

std::string format_hex16(uint16_t val) {
    char buf[16];
    std::snprintf(buf, sizeof(buf), "0x%04x", static_cast<unsigned>(val));
    return std::string(buf);
}

const char* form_factor_token(const phon::DeviceProfile& prof) noexcept {
    switch (prof.form_factor) {
        case phon::DeviceFormFactor::OverEarHeadphone:
            return "headset";
        case phon::DeviceFormFactor::TwsInEar:
            return "tws";
        case phon::DeviceFormFactor::OpenEarBoneConduction:
        case phon::DeviceFormFactor::OpenEarHookOrClip:
            return "open_back";
    }
    return (prof.group == phon::DeviceGroup::Tws) ? "tws" : "headset";
}

int map_ota_phase_to_ui_code(phon::OtaPhase phase) {
    switch (phase) {
        case phon::OtaPhase::Idle:
            return 0;
        case phon::OtaPhase::ValidatingUfw:
        case phon::OtaPhase::PrimingSppSlot:
            return 1;
        case phon::OtaPhase::Authenticating:
            return 2;
        case phon::OtaPhase::QueryingTargetInfo:
        case phon::OtaPhase::ReadingFileOffset:
            return 3;
        case phon::OtaPhase::InquiringCanUpdate:
        case phon::OtaPhase::EnteringUpdateMode:
            return 4;
        case phon::OtaPhase::TransferringBlocks:
            return 5;
        case phon::OtaPhase::VerifyingOnDevice:
            return 6;
        case phon::OtaPhase::Rebooting:
            return 7;
        case phon::OtaPhase::Succeeded:
            return 8;
        case phon::OtaPhase::Failed:
        case phon::OtaPhase::Cancelled:
            return 10;
    }
    return 0;
}

const char* ota_phase_diagnostic_name(phon::OtaPhase phase) noexcept {
    switch (phase) {
        case phon::OtaPhase::Idle:
            return "Idle";
        case phon::OtaPhase::ValidatingUfw:
            return "ValidatingUfw";
        case phon::OtaPhase::PrimingSppSlot:
            return "PrimingSppSlot";
        case phon::OtaPhase::Authenticating:
            return "Authenticating";
        case phon::OtaPhase::QueryingTargetInfo:
            return "QueryingTargetInfo";
        case phon::OtaPhase::ReadingFileOffset:
            return "ReadingFileOffset";
        case phon::OtaPhase::InquiringCanUpdate:
            return "InquiringCanUpdate";
        case phon::OtaPhase::EnteringUpdateMode:
            return "EnteringUpdateMode";
        case phon::OtaPhase::TransferringBlocks:
            return "TransferringBlocks";
        case phon::OtaPhase::VerifyingOnDevice:
            return "VerifyingImage";
        case phon::OtaPhase::Rebooting:
            return "Rebooting";
        case phon::OtaPhase::Succeeded:
            return "Succeeded";
        case phon::OtaPhase::Failed:
            return "Failed";
        case phon::OtaPhase::Cancelled:
            return "Cancelled";
    }
    return "Unknown";
}

std::string serialize_cpp_state_kv(const phon::DeviceState& st) {
    std::ostringstream ss;
    ss << "connected=" << (st.connection == phon::ConnectionState::Connected ? 1 : 0) << "\n";
    ss << "pid=" << st.pid << "\n";
    ss << "bt_name=" << sanitize_single_line(st.bluetooth_name) << "\n";
    ss << "hw_version=" << sanitize_single_line(st.hardware_version) << "\n";
    ss << "fw_version=" << sanitize_single_line(st.firmware_version) << "\n";
    ss << "proto_version=0." << static_cast<unsigned>(st.comm_protocol_version) << "\n";

    if (st.battery.single_percent.has_value()) {
        ss << "battery_headset=" << static_cast<unsigned>(*st.battery.single_percent) << "\n";
    }
    if (st.battery.left_percent.has_value()) {
        ss << "battery_left=" << static_cast<unsigned>(*st.battery.left_percent) << "\n";
    }
    if (st.battery.right_percent.has_value()) {
        ss << "battery_right=" << static_cast<unsigned>(*st.battery.right_percent) << "\n";
    }
    if (st.battery.case_percent.has_value()) {
        ss << "battery_case=" << static_cast<unsigned>(*st.battery.case_percent) << "\n";
    }
    ss << "charging_left=" << (st.battery.left_charging ? 1 : 0) << "\n";
    ss << "charging_right=" << (st.battery.right_charging ? 1 : 0) << "\n";
    ss << "charging_case=" << (st.battery.case_charging ? 1 : 0) << "\n";

    ss << "anc_mode=" << static_cast<unsigned>(st.anc_mode) << "\n";
    ss << "anc_depth=" << static_cast<unsigned>(st.anc_depth) << "\n";
    ss << "wind_reduction=" << (st.wind_noise_reduction ? 1 : 0) << "\n";
    ss << "eq_preset=" << static_cast<unsigned>(st.eq_preset) << "\n";
    ss << "sound_market_slot=" << static_cast<unsigned>(st.sound_market_preset) << "\n";

    ss << "custom_eq=";
    for (size_t i = 0; i < st.custom_eq.bands.size(); ++i) {
        if (i > 0) ss << ",";
        const float g = st.custom_eq.bands[i].gain_db;
        const int rounded = static_cast<int>(g >= 0.0f ? (g + 0.5f) : (g - 0.5f));
        ss << rounded;
    }
    ss << "\n";

    ss << "ldac=" << (st.ldac_enabled ? 1 : 0) << "\n";
    ss << "game_mode=" << (st.game_mode_enabled ? 1 : 0) << "\n";
    ss << "spatial_mode=" << static_cast<unsigned>(st.spatial_mode) << "\n";
    ss << "spatial_scene=" << static_cast<unsigned>(st.spatial_scene) << "\n";
    ss << "multipoint=" << (st.multipoint_enabled ? 1 : 0) << "\n";

    const size_t peer_n = std::min<size_t>(st.connected_peers.size(), 2u);
    ss << "peer_count=" << peer_n << "\n";
    for (size_t i = 0; i < peer_n; ++i) {
        ss << "peer." << i << ".name=" << sanitize_single_line(st.connected_peers[i].name) << "\n";
    }

    ss << "wear_detection=" << (st.wear_detection_enabled ? 1 : 0) << "\n";
    ss << "auto_off_min=" << st.auto_off_minutes << "\n";
    ss << "ringing=" << ((st.find_my_ringing_left || st.find_my_ringing_right) ? 1 : 0) << "\n";
    ss << "touch_sleep_mode=" << (st.touch_sleep_mode_enabled ? 1 : 0) << "\n";

    const size_t gest_n = std::min<size_t>(st.gestures.size(), 8u);
    for (size_t i = 0; i < gest_n; ++i) {
        const auto& g = st.gestures[i];
        ss << "gesture." << (g.right_side ? 1 : 0) << "."
           << static_cast<unsigned>(g.trigger) << "="
           << static_cast<unsigned>(g.action) << "\n";
    }

    return ss.str();
}

struct JniSessionContext {
    JavaVM* vm = nullptr;
    jobject callback_ref = nullptr;
    jmethodID mid_send_control = nullptr;
    jmethodID mid_send_rcsp = nullptr;
    jmethodID mid_state_updated = nullptr;
    jmethodID mid_ota_progress = nullptr;

    uint16_t pid = 0x22;
    phon::ModelId model_id = phon::ModelId::S40;
    bool simulated = false;
    std::atomic<bool> closed{false};
    std::atomic<bool> initial_sync_done{false};
    std::array<std::atomic<bool>, 5> ch_connected{false, false, false, false, false};

    std::shared_ptr<phon::SimulatedS40Transport> sim_transport;
    std::shared_ptr<phon::CallbackTransport> cb_transport;
    std::unique_ptr<phon::OpenHaylouClient> client;
    bool is_phon = false;
    std::unique_ptr<phon::PhonGattClient> phon_client;
    std::mutex phon_state_mutex;
    phon::PhonDeviceState phon_state{};
    phon::PhonCueConfig phon_cues{};
    phon::PhonSmartAncConfig phon_smart_anc_cfg{};
    phon::PhonSmartAncTelemetry phon_smart_anc_telem{};
    phon::PhonFitCalibResult phon_fit_calib{};
    std::optional<phon::PhonCapabilities> phon_caps;
    std::atomic<bool> phon_factory_comp{true};
    std::array<int, PHON_EQ_BAND_COUNT> phon_custom_gains{};
    int phon_eq_preset = 0;

    jmethodID mid_send_phon_gatt = nullptr;
    jmethodID mid_send_phon_ota = nullptr;
    jmethodID mid_req_phon_cached_read = nullptr;

    std::atomic<uint32_t> ota_rx_chunks{0};
    std::atomic<uint32_t> ota_e5_count{0};
    std::atomic<uint32_t> ota_last_e5_off{0};
    std::atomic<uint32_t> ota_last_e5_len{0};
    std::atomic<bool> ota_logged_first_e5_tx{false};
    std::atomic<int> ota_last_logged_key{-1};

    void reset_ota_counters() noexcept {
        ota_rx_chunks.store(0u, std::memory_order_relaxed);
        ota_e5_count.store(0u, std::memory_order_relaxed);
        ota_last_e5_off.store(0u, std::memory_order_relaxed);
        ota_last_e5_len.store(0u, std::memory_order_relaxed);
        ota_logged_first_e5_tx.store(false, std::memory_order_relaxed);
        ota_last_logged_key.store(-1, std::memory_order_relaxed);
    }

    void inspect_rcsp_tx_frame(std::span<const uint8_t> data) {
        if (data.size() >= 10u &&
            data[0] == 0xFEu && data[1] == 0xDCu && data[2] == 0xBAu &&
            (data[3] & 0x80u) == 0u && data[4] == 0xE5u) {
            if (!ota_logged_first_e5_tx.exchange(true, std::memory_order_relaxed)) {
                jni_ota_log_error(
                    "jni_rcsp_tx_e5_first frame_len=" + std::to_string(data.size())
                );
            }
        }
    }

    void inspect_rcsp_rx_chunk(std::span<const uint8_t> chunk) {
        if (chunk.empty()) return;
        const uint32_t chunk_idx = ota_rx_chunks.fetch_add(1u, std::memory_order_relaxed) + 1u;
        if (chunk_idx == 1u) {
            jni_ota_log_error(
                "jni_rcsp_rx_first len=" + std::to_string(chunk.size()) +
                " b0=" + std::to_string(static_cast<unsigned>(chunk[0]))
            );
        }
        for (size_t pos = 0; pos + 9u <= chunk.size(); ++pos) {
            if (chunk[pos] != 0xFEu || chunk[pos + 1u] != 0xDCu || chunk[pos + 2u] != 0xBAu) {
                continue;
            }
            const uint8_t flags = chunk[pos + 3u];
            const uint8_t op = chunk[pos + 4u];
            const uint16_t plen = static_cast<uint16_t>(
                (static_cast<uint16_t>(chunk[pos + 5u]) << 8u) | chunk[pos + 6u]
            );
            const bool is_cmd = (flags & 0x80u) != 0u;
            if (is_cmd && op == 0xE5u && pos + 14u <= chunk.size()) {
                const uint32_t off =
                    (static_cast<uint32_t>(chunk[pos + 8u]) << 24u) |
                    (static_cast<uint32_t>(chunk[pos + 9u]) << 16u) |
                    (static_cast<uint32_t>(chunk[pos + 10u]) << 8u) |
                    static_cast<uint32_t>(chunk[pos + 11u]);
                const uint16_t req_len = static_cast<uint16_t>(
                    (static_cast<uint16_t>(chunk[pos + 12u]) << 8u) | chunk[pos + 13u]
                );
                if (off == 0u && req_len == 0u) {
                    jni_ota_log_error(
                        "jni_rcsp_rx_e5_eof count=" + std::to_string(ota_e5_count.load()) +
                        " last_off=" + std::to_string(ota_last_e5_off.load()) +
                        " last_len=" + std::to_string(ota_last_e5_len.load())
                    );
                } else {
                    const uint32_t n = ota_e5_count.fetch_add(1u, std::memory_order_relaxed) + 1u;
                    ota_last_e5_off.store(off, std::memory_order_relaxed);
                    ota_last_e5_len.store(req_len, std::memory_order_relaxed);
                    if (n == 1u) {
                        jni_ota_log_error(
                            "jni_rcsp_rx_e5_first off=" + std::to_string(off) +
                            " req_len=" + std::to_string(req_len)
                        );
                    }
                }
            } else if (!is_cmd && op == 0xE6u && pos + 10u <= chunk.size()) {
                jni_ota_log_error(
                    "jni_rcsp_rx_e6 status=" + std::to_string(static_cast<unsigned>(chunk[pos + 7u])) +
                    " result=" + std::to_string(static_cast<unsigned>(chunk[pos + 9u]))
                );
            } else if (op == 0xD1u || op == 0xE1u || op == 0xE2u || op == 0xE3u || op == 0xE4u) {
                const unsigned b7 = static_cast<unsigned>(chunk[pos + 7u]);
                const unsigned b8 = (pos + 9u < chunk.size()) ? static_cast<unsigned>(chunk[pos + 8u]) : 0u;
                jni_ota_log_error(
                    "jni_rcsp_rx_ctrl op=" + std::to_string(static_cast<unsigned>(op)) +
                    " cmd=" + std::to_string(is_cmd ? 1 : 0) +
                    " plen=" + std::to_string(plen) +
                    " b7=" + std::to_string(b7) +
                    " b8=" + std::to_string(b8)
                );
            }
        }
    }

    void shutdown() {
        if (closed.exchange(true, std::memory_order_acq_rel)) {
            return;
        }
        if (cb_transport != nullptr) {
            cb_transport->deliver_state(phon::TransportChannel::JieliRcspSpp, false, "Session closed");
            cb_transport->deliver_state(phon::TransportChannel::PhonGatt, false, "Session closed");
        }
        if (phon_client != nullptr) {
            phon_client->set_snapshot_callback(nullptr);
            phon_client->disconnect();
        }
        if (client != nullptr) {
            client->set_state_changed_callback(nullptr);
            client->disconnect();
        }
    }

    ~JniSessionContext() {
        shutdown();
        phon_client.reset();
        client.reset();
        sim_transport.reset();
        cb_transport.reset();
        if (callback_ref != nullptr && vm != nullptr) {
            ScopedJniEnv env(vm);
            if (env.get() != nullptr) {
                env.get()->DeleteGlobalRef(callback_ref);
            }
            callback_ref = nullptr;
        }
    }

    void emit_void(jmethodID mid) {
        if (closed.load(std::memory_order_acquire)) return;
        if (callback_ref == nullptr || mid == nullptr) return;
        ScopedJniEnv env_guard(vm);
        JNIEnv* env = env_guard.get();
        if (env == nullptr) return;
        env->CallVoidMethod(callback_ref, mid);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }

    void emit_bytes(jmethodID mid, const uint8_t* data, size_t len) {
        if (closed.load(std::memory_order_acquire)) return;
        if (callback_ref == nullptr || mid == nullptr || data == nullptr || len == 0) return;
        ScopedJniEnv env_guard(vm);
        JNIEnv* env = env_guard.get();
        if (env == nullptr) return;

        jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
        if (arr == nullptr) return;
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
        env->CallVoidMethod(callback_ref, mid, arr);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        env->DeleteLocalRef(arr);
    }

    bool emit_bytes_bool(jmethodID mid, const uint8_t* data, size_t len) {
        if (closed.load(std::memory_order_acquire)) return false;
        if (callback_ref == nullptr || mid == nullptr || data == nullptr || len == 0) return false;
        ScopedJniEnv env_guard(vm);
        JNIEnv* env = env_guard.get();
        if (env == nullptr) return false;

        jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
        if (arr == nullptr) return false;
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
        const jboolean ok = env->CallBooleanMethod(callback_ref, mid, arr);
        bool succeeded = (ok == JNI_TRUE);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            succeeded = false;
        }
        env->DeleteLocalRef(arr);
        return succeeded;
    }

    void emit_kv_state(const std::string& kv) {
        if (closed.load(std::memory_order_acquire)) return;
        if (callback_ref == nullptr || mid_state_updated == nullptr) return;
        ScopedJniEnv env_guard(vm);
        JNIEnv* env = env_guard.get();
        if (env == nullptr) return;

        jstring jkv = new_jstring_utf8(env, kv);
        if (jkv == nullptr) return;
        env->CallVoidMethod(callback_ref, mid_state_updated, jkv);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        env->DeleteLocalRef(jkv);
    }

    void emit_state(const phon::DeviceState& st) {
        emit_kv_state(serialize_cpp_state_kv(st));
    }

    void emit_ota_progress(
        int ui_phase,
        int permille,
        jlong transferred,
        jlong total,
        std::string_view detail
    ) {
        if (closed.load(std::memory_order_acquire)) return;
        if (callback_ref == nullptr || mid_ota_progress == nullptr) return;
        ScopedJniEnv env_guard(vm);
        JNIEnv* env = env_guard.get();
        if (env == nullptr) return;

        const std::string clean = sanitize_single_line(detail);
        jstring jdetail = new_jstring_utf8(env, clean);
        if (jdetail == nullptr) return;
        env->CallVoidMethod(
            callback_ref,
            mid_ota_progress,
            static_cast<jint>(ui_phase),
            static_cast<jint>(permille),
            transferred,
            total,
            jdetail
        );
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        env->DeleteLocalRef(jdetail);
    }
};

// Thread-safe opaque handle registry: prevents raw-pointer UAF under concurrent JNI calls & teardown.
std::mutex g_sessions_mutex;
jlong g_next_session_id = 1;
std::unordered_map<jlong, std::shared_ptr<JniSessionContext>> g_sessions;

jlong register_session(std::shared_ptr<JniSessionContext> ctx) {
    std::lock_guard<std::mutex> lock(g_sessions_mutex);
    const jlong id = g_next_session_id++;
    g_sessions.emplace(id, std::move(ctx));
    return id;
}

std::shared_ptr<JniSessionContext> find_session(jlong id) {
    if (id <= 0) return nullptr;
    std::lock_guard<std::mutex> lock(g_sessions_mutex);
    auto it = g_sessions.find(id);
    if (it == g_sessions.end()) return nullptr;
    return it->second;
}

std::shared_ptr<JniSessionContext> take_session(jlong id) {
    if (id <= 0) return nullptr;
    std::lock_guard<std::mutex> lock(g_sessions_mutex);
    auto it = g_sessions.find(id);
    if (it == g_sessions.end()) return nullptr;
    auto ptr = std::move(it->second);
    g_sessions.erase(it);
    return ptr;
}

std::mutex g_phon_cap_cache_mutex;
std::unordered_map<std::string, phon::PhonCapabilities> g_phon_cap_cache;
std::atomic<bool> g_adapter_available{true};

int map_phon_anc_to_stock_wire(phon::PhonAncMode m) {
    switch (m) {
        case phon::PhonAncMode::On: return 1;
        case phon::PhonAncMode::Transparency: return 2;
        case phon::PhonAncMode::Adaptive: return 4;
        default: return 0;
    }
}

phon::PhonAncMode map_stock_wire_to_phon_anc(jint wire) {
    switch (wire) {
        case 1: return phon::PhonAncMode::On;
        case 2: return phon::PhonAncMode::Transparency;
        case 4: return phon::PhonAncMode::Adaptive;
        default: return phon::PhonAncMode::Off;
    }
}

int map_phon_depth_to_stock_wire(phon::PhonAncDepth d) {
    switch (d) {
        case phon::PhonAncDepth::Deep: return 0;     // High
        case phon::PhonAncDepth::Moderate: return 1; // Medium
        case phon::PhonAncDepth::Mild: return 2;     // Low
        default: return 0;
    }
}

phon::PhonAncDepth map_stock_wire_to_phon_depth(jint wire) {
    switch (wire) {
        case 1: return phon::PhonAncDepth::Moderate;
        case 2: return phon::PhonAncDepth::Mild;
        default: return phon::PhonAncDepth::Deep;
    }
}

std::string serialize_phon_capabilities_kv(const phon::PhonCapabilities& caps) {
    std::ostringstream ss;
    ss << "model_id=" << caps.model_id << "\n";
    ss << "hw_rev=" << static_cast<unsigned>(caps.hw_rev) << "\n";
    ss << "max_peq_bands=" << static_cast<unsigned>(caps.max_peq_bands) << "\n";
    ss << "factory_peq_bands=" << static_cast<unsigned>(caps.factory_peq_bands) << "\n";
    ss << "anc_depth_levels=" << static_cast<unsigned>(caps.anc_depth_levels) << "\n";
    ss << "supported_codecs_mask=" << static_cast<unsigned>(caps.supported_codecs_mask) << "\n";
    ss << "feature_flags=" << static_cast<unsigned long long>(caps.feature_flags.raw) << "\n";
    ss << "synthesized_fallback=" << (caps.synthesized_fallback ? 1 : 0) << "\n";
    return ss.str();
}

void drain_phon_smart_anc_events(JniSessionContext& ctx) {
    if (!ctx.phon_client) return;
    for (const auto& ev : ctx.phon_client->take_events()) {
        if (ev.id == phon::PhonEventIds::SmartAncState) {
            if (auto dec = phon::decode_smart_anc_telemetry(ev.payload); dec.ok()) {
                std::lock_guard<std::mutex> lk(ctx.phon_state_mutex);
                ctx.phon_smart_anc_telem = *dec.value;
            }
        }
    }
}

bool has_smart_anc_v2_caps(const std::optional<phon::PhonCapabilities>& caps) noexcept {
    if (!caps) return false;
    constexpr uint64_t kMask =
        phon::PhonFeatureFlags::QuietRoomAnc |
        phon::PhonFeatureFlags::HoodMode |
        phon::PhonFeatureFlags::FitSealCalib |
        phon::PhonFeatureFlags::AntiShockDrc |
        phon::PhonFeatureFlags::HumNotchTracker |
        phon::PhonFeatureFlags::SpeakToChat |
        phon::PhonFeatureFlags::TransparencyProfiles;
    return (caps->feature_flags.raw & kMask) != 0ULL;
}

std::string serialize_phon_state_kv_from_snapshot(
    JniSessionContext& ctx,
    const phon::PhonSessionSnapshot& of_snap
) {
    std::lock_guard<std::mutex> lk(ctx.phon_state_mutex);
    const auto& st = of_snap.has_device_state ? of_snap.device_state : ctx.phon_state;
    const auto& cues = of_snap.has_cue_config ? of_snap.cue_config : ctx.phon_cues;
    const auto& sa = of_snap.has_smart_anc_config ? of_snap.smart_anc_config : ctx.phon_smart_anc_cfg;
    const auto& telem = of_snap.has_smart_anc_telemetry ? of_snap.smart_anc_telemetry : ctx.phon_smart_anc_telem;
    const auto& fit = ctx.phon_fit_calib;
    std::ostringstream ss;
    ss.imbue(std::locale::classic());
    ss << "phon_state_rev=" << of_snap.state_revision << "\n";
    ss << "phon_pending=" << of_snap.pending_mutations << "\n";
    ss << "phon_rolled_back=" << (of_snap.last_mutation_rolled_back ? 1 : 0) << "\n";
    std::string active_name;
    if (of_snap.has_device_name && !of_snap.device_name.empty()) {
        active_name = sanitize_single_line(of_snap.device_name);
    } else if (of_snap.has_build_info && !of_snap.build_info.model_name.empty()) {
        active_name = sanitize_single_line(of_snap.build_info.model_name);
    } else if (ctx.simulated && ctx.model_id == phon::ModelId::S40) {
        active_name = "Phon-S40";
    } else {
        active_name = "Phon Device";
    }
    ss << "bt_name=" << active_name << "\n";
    ss << "fw_version="
       << static_cast<unsigned>(st.firmware_version[0]) << "."
       << static_cast<unsigned>(st.firmware_version[1]) << "."
       << static_cast<unsigned>(st.firmware_version[2]) << "\n";
    ss << "battery_headset=" << static_cast<unsigned>(st.battery_percent) << "\n";
    ss << "charging_left=" << ((st.charging_flags & 0x01u) != 0u ? 1 : 0) << "\n";
    ss << "phon_full_latched=" << ((st.charging_flags & 0x04u) != 0u ? 1 : 0) << "\n";
    ss << "anc_mode=" << map_phon_anc_to_stock_wire(st.anc_mode) << "\n";
    ss << "anc_depth=" << map_phon_depth_to_stock_wire(st.anc_depth) << "\n";
    ss << "wind_reduction=" << (st.wind_noise_cancel ? 1 : 0) << "\n";
    ss << "eq_preset=" << ctx.phon_eq_preset << "\n";
    ss << "custom_eq=";
    for (size_t i = 0; i < PHON_EQ_BAND_COUNT; ++i) {
        if (i > 0) ss << ",";
        ss << ctx.phon_custom_gains[i];
    }
    ss << "\n";
    ss << "ldac=" << (st.audio_mode == phon::PhonAudioMode::ClassicLdac ? 1 : 0) << "\n";
    ss << "spatial_mode=2\nspatial_scene=0\ngame_mode=0\n";
    const int mp_en = of_snap.has_multipoint_state ? (of_snap.multipoint_state.enabled ? 1 : 0) : 0;
    ss << "multipoint=" << mp_en << "\n";
    std::vector<std::string> connected_names;
    if (of_snap.has_multipoint_state) {
        for (const auto& h : of_snap.multipoint_state.hosts) {
            if ((h.flags & 0x01u) != 0u) {
                std::string safe = sanitize_single_line(h.name);
                connected_names.push_back(safe.empty() ? "Connected device" : safe);
            }
        }
    }
    if (connected_names.empty()) {
        connected_names.push_back("This phone");
    }
    ss << "peer_count=" << connected_names.size() << "\n";
    for (size_t i = 0; i < connected_names.size(); ++i) {
        ss << "peer." << i << ".name=" << connected_names[i] << "\n";
    }
    const int ringing = (of_snap.has_find_my_state && of_snap.find_my_state.siren_active) ? 3 : 0;
    const int wear_det = of_snap.has_peripheral_config
        ? (((of_snap.peripheral_config.imu_flags & phon::PhonImuFlags::WearDetectEnabled) != 0u) ? 1 : 0)
        : 1;
    const unsigned auto_off = of_snap.has_peripheral_config
        ? static_cast<unsigned>(of_snap.peripheral_config.auto_off_minutes)
        : 30u;
    ss << "ringing=" << ringing << "\n";
    ss << "wear_detection=" << wear_det << "\n";
    ss << "auto_off_min=" << auto_off << "\n";
    ss << "firmware_flavor=phon\n";
    ss << "phon_audio_mode=" << static_cast<unsigned>(st.audio_mode) << "\n";
    ss << "phon_codec=" << static_cast<unsigned>(st.codec) << "\n";
    ss << "phon_sample_rate_hz=" << static_cast<unsigned long>(st.sample_rate_hz) << "\n";
    ss << "phon_vbus_present=" << ((st.charging_flags & 0x02u) != 0u ? 1 : 0) << "\n";
    const uint8_t resolved_active_bank = (of_snap.has_build_info &&
        (of_snap.build_info.active_bank == 1u || of_snap.build_info.active_bank == 2u))
        ? of_snap.build_info.active_bank
        : st.active_bank;
    ss << "phon_active_bank=" << static_cast<unsigned>(resolved_active_bank) << "\n";
    ss << "phon_has_build_info=" << (of_snap.has_build_info ? 1 : 0) << "\n";
    const uint16_t resolved_model_id = ctx.phon_caps
        ? ctx.phon_caps->model_id
        : static_cast<uint16_t>(ctx.model_id);
    ss << "phon_model_id=" << resolved_model_id << "\n";
    if (of_snap.has_build_info) {
        const auto& bi = of_snap.build_info;
        ss << "phon_build_major=" << static_cast<unsigned>(bi.major) << "\n";
        ss << "phon_build_minor=" << static_cast<unsigned>(bi.minor) << "\n";
        ss << "phon_build_patch=" << static_cast<unsigned>(bi.patch) << "\n";
        ss << "phon_build_is_release=" << (bi.is_release ? 1 : 0) << "\n";
        ss << "phon_build_is_dirty=" << (bi.is_dirty ? 1 : 0) << "\n";
        ss << "phon_bank1_valid=" << (bi.bank1_valid ? 1 : 0) << "\n";
        ss << "phon_bank2_valid=" << (bi.bank2_valid ? 1 : 0) << "\n";
        ss << "phon_bank1_seq=" << static_cast<unsigned>(bi.bank1_seq) << "\n";
        ss << "phon_bank2_seq=" << static_cast<unsigned>(bi.bank2_seq) << "\n";
        ss << "phon_build_str=" << sanitize_single_line(bi.version_string) << "\n";
        ss << "phon_model_name=" << sanitize_single_line(bi.model_name) << "\n";
    }
    ss << "phon_battery_mv=" << static_cast<unsigned>(st.battery_mv) << "\n";
    ss << "phon_auracast_state=" << static_cast<unsigned>(st.auracast_state) << "\n";
    ss << "phon_broadcast_id=" << static_cast<unsigned long>(st.broadcast_id) << "\n";
    ss << "phon_cues_enabled=" << (cues.enabled ? 1 : 0) << "\n";
    ss << "phon_cues_volume=" << static_cast<unsigned>(cues.volume_percent) << "\n";
    ss << "phon_cues_mask=" << static_cast<unsigned long>(cues.enabled_mask) << "\n";
    const bool factory_comp = of_snap.has_peq_studio_state
        ? ((of_snap.peq_studio_state.flags & phon::PhonPeqStudioFlags::FactoryCompEnabled) != 0u)
        : ctx.phon_factory_comp.load(std::memory_order_acquire);
    ss << "phon_factory_comp=" << (factory_comp ? 1 : 0) << "\n";
    ss << "sa_quiet_mode=" << static_cast<unsigned>(sa.quiet_room_mode) << "\n";
    ss << "sa_manual_ff_q14=" << static_cast<unsigned>(sa.manual_ff_q14) << "\n";
    ss << "sa_manual_fb_q14=" << static_cast<unsigned>(sa.manual_fb_q14) << "\n";
    ss << "sa_quiet_min_fb_pct=" << static_cast<unsigned>(sa.quiet_min_fb_pct) << "\n";
    ss << "sa_wind_mode=" << static_cast<unsigned>(sa.wind_mode) << "\n";
    ss << "sa_wind_sens=" << static_cast<unsigned>(sa.wind_sens) << "\n";
    ss << "sa_hood_mode=" << static_cast<unsigned>(sa.hood_mode) << "\n";
    ss << "sa_hood_sens=" << static_cast<unsigned>(sa.hood_sens) << "\n";
    ss << "sa_anti_shock_en=" << (sa.anti_shock_en ? 1 : 0) << "\n";
    ss << "sa_anti_shock_sens=" << static_cast<unsigned>(sa.anti_shock_sens) << "\n";
    ss << "sa_hum_en=" << (sa.hum_en ? 1 : 0) << "\n";
    ss << "sa_hum_interval_ms=" << static_cast<unsigned>(sa.hum_interval_ms) << "\n";
    ss << "sa_hum_max_boost_db_x10=" << static_cast<unsigned>(sa.hum_max_boost_db_x10) << "\n";
    ss << "sa_hum_q_x10=" << static_cast<unsigned>(sa.hum_q_x10) << "\n";
    ss << "sa_trans_profile=" << static_cast<unsigned>(sa.trans_profile) << "\n";
    ss << "sa_trans_gain_q14=" << static_cast<unsigned>(sa.trans_gain_q14) << "\n";
    ss << "sa_speak_en=" << (sa.speak_to_chat_en ? 1 : 0) << "\n";
    ss << "sa_speak_sens=" << static_cast<unsigned>(sa.speak_sens) << "\n";
    ss << "sa_speak_hold_s=" << static_cast<unsigned>(sa.speak_hold_s) << "\n";
    ss << "sa_speak_duck_pct=" << static_cast<unsigned>(sa.speak_duck_pct) << "\n";
    ss << "st_eff_ff_q14=" << static_cast<unsigned>(telem.eff_ff_q14) << "\n";
    ss << "st_eff_fb_q14=" << static_cast<unsigned>(telem.eff_fb_q14) << "\n";
    ss << "st_ambient_lf_db=" << static_cast<int>(telem.ambient_lf_db) << "\n";
    ss << "st_ambient_hf_db=" << static_cast<int>(telem.ambient_hf_db) << "\n";
    ss << "st_wind_level_pct=" << static_cast<unsigned>(telem.wind_level_pct) << "\n";
    ss << "st_hood_level_pct=" << static_cast<unsigned>(telem.hood_level_pct) << "\n";
    ss << "st_hum_freq_hz=" << static_cast<unsigned>(telem.hum_freq_hz) << "\n";
    ss << "st_hum_prom_db_x10=" << static_cast<unsigned>(telem.hum_prominence_db_x10) << "\n";
    ss << "st_state_flags=" << static_cast<unsigned>(telem.state_flags) << "\n";
    ss << "st_dma_frames=" << static_cast<unsigned long>(telem.dma_frames) << "\n";
    ss << "fit_state=" << static_cast<unsigned>(fit.fit_state) << "\n";
    ss << "fit_flags=" << static_cast<unsigned>(fit.flags) << "\n";
    ss << "fit_max_boost_db_x10=" << static_cast<unsigned>(fit.max_boost_db_x10) << "\n";
    ss << "fit_seal_l_pct=" << static_cast<unsigned>(fit.seal_score_l_pct) << "\n";
    ss << "fit_seal_r_pct=" << static_cast<unsigned>(fit.seal_score_r_pct) << "\n";
    ss << "fit_leak_l_db_x10=" << static_cast<int>(fit.leak_l_db_x10) << "\n";
    ss << "fit_leak_r_db_x10=" << static_cast<int>(fit.leak_r_db_x10) << "\n";
    ss << "fit_comp_l_db_x10=" << static_cast<unsigned>(fit.applied_comp_l_db_x10) << "\n";
    ss << "fit_comp_r_db_x10=" << static_cast<unsigned>(fit.applied_comp_r_db_x10) << "\n";
    ss << "peq_has=" << (of_snap.has_peq_studio_state ? 1 : 0) << "\n";
    if (of_snap.has_peq_studio_state) {
        const auto& ps = of_snap.peq_studio_state;
        const uint8_t synced_flags = factory_comp
            ? static_cast<uint8_t>(ps.flags | phon::PhonPeqStudioFlags::FactoryCompEnabled)
            : static_cast<uint8_t>(ps.flags & ~phon::PhonPeqStudioFlags::FactoryCompEnabled);
        ss << "peq_flags=" << static_cast<unsigned>(synced_flags) << "\n";
        ss << "peq_solo_mode=" << static_cast<unsigned>(ps.solo_mode) << "\n";
        ss << "peq_solo_slot=" << static_cast<unsigned>(ps.solo_slot) << "\n";
        ss << "peq_active_bands=" << static_cast<unsigned>(ps.active_band_count) << "\n";
        ss << "peq_preamp_l=" << ps.preamp_left_db << "\n";
        ss << "peq_preamp_r=" << ps.preamp_right_db << "\n";
        ss << "peq_sr_hz=" << static_cast<unsigned long>(ps.sample_rate_hz) << "\n";
        ss << "peq_bands_hydrated=1\n";
        ss << "peq_bands=";
        {
            std::ostringstream bs;
            bs.imbue(std::locale::classic());
            bs << std::fixed << std::setprecision(4);
            for (size_t i = 0; i < ps.bands.size(); ++i) {
                const auto& b = ps.bands[i];
                if (i > 0u) bs << ";";
                const unsigned layer_tag = (b.layer >= 1u && b.layer <= 3u) ? b.layer : 1u;
                bs << static_cast<unsigned>(b.index) << ":"
                   << static_cast<unsigned>(b.channel_mask) << ":"
                   << (b.enabled ? 1u : 0u) << ":"
                   << layer_tag << ":"
                   << static_cast<unsigned>(b.type) << ":"
                   << b.frequency_hz << ":"
                   << b.q << ":"
                   << b.gain_db;
            }
            ss << bs.str() << "\n";
        }
    }
    ss << "psycho_has=" << (of_snap.has_psychoacoustics ? 1 : 0) << "\n";
    if (of_snap.has_psychoacoustics) {
        const auto& py = of_snap.psychoacoustics;
        const int loud_pct = static_cast<int>(std::clamp(std::lround(py.loudness.strength * 100.0f), 0L, 100L));
        const int ms_width_pct = py.spatial.mid_side_enabled
            ? static_cast<int>(std::clamp(std::lround(py.spatial.stereo_width * 100.0f), 50L, 150L))
            : 100;
        const int tube_drive_pct = static_cast<int>(std::clamp(std::lround(py.harmonics.tube_drive * 100.0f), 0L, 100L));
        const int pbass_blend_pct = static_cast<int>(std::clamp(std::lround(py.harmonics.psycho_bass_blend * 100.0f), 0L, 100L));
        ss << "psycho_loud_en=" << (py.loudness.enabled ? 1 : 0) << "\n";
        ss << "psycho_ref_spl=" << static_cast<unsigned>(py.loudness.reference_spl_db) << "\n";
        ss << "psycho_loud_pct=" << loud_pct << "\n";
        ss << "psycho_bs2b=" << static_cast<unsigned>(py.spatial.bs2b_preset) << "\n";
        ss << "psycho_ms_width_pct=" << ms_width_pct << "\n";
        ss << "psycho_tube_en=" << (py.harmonics.tube_warmth_enabled ? 1 : 0) << "\n";
        ss << "psycho_tube_drive_pct=" << tube_drive_pct << "\n";
        ss << "psycho_pbass_en=" << (py.harmonics.psycho_bass_enabled ? 1 : 0) << "\n";
        ss << "psycho_pbass_blend_pct=" << pbass_blend_pct << "\n";
        ss << "psycho_pbass_cutoff_hz=" << static_cast<unsigned>(py.harmonics.psycho_bass_cutoff_hz) << "\n";
    }
    ss << "conv_has=" << (of_snap.has_convolver_status ? 1 : 0) << "\n";
    if (of_snap.has_convolver_status) {
        const auto& cv = of_snap.convolver_status;
        ss << "conv_en=" << (cv.enabled ? 1 : 0) << "\n";
        ss << "conv_ch=" << static_cast<unsigned>(cv.channels) << "\n";
        ss << "conv_wet_pct=" << static_cast<unsigned>(cv.wet_pct) << "\n";
        ss << "conv_gain_db_x10=" << static_cast<int>(cv.gain_db_x10) << "\n";
        ss << "conv_loaded_taps=" << static_cast<unsigned>(cv.loaded_taps) << "\n";
        ss << "conv_max_taps=" << static_cast<unsigned>(cv.max_taps) << "\n";
        ss << "conv_sr_hz=" << static_cast<unsigned long>(cv.sample_rate_hz) << "\n";
    }
    ss << "periph_has=" << (of_snap.has_peripheral_config ? 1 : 0) << "\n";
    if (of_snap.has_peripheral_config) {
        const auto& pc = of_snap.peripheral_config;
        ss << "periph_idle_to_standby_sec=" << static_cast<unsigned>(pc.idle_to_standby_sec) << "\n";
        ss << "periph_layflat_to_deep_sec=" << static_cast<unsigned>(pc.layflat_to_deep_sec) << "\n";
        ss << "periph_wom_threshold_mg=" << static_cast<unsigned>(pc.wom_threshold_mg) << "\n";
        ss << "periph_gestures_mask=" << static_cast<unsigned>(pc.gestures_mask) << "\n";
        ss << "periph_touch_flags=" << static_cast<unsigned>(pc.touch_flags) << "\n";
        ss << "periph_palm_hold_ms_x10=" << static_cast<unsigned>(pc.palm_hold_ms_x10) << "\n";
        ss << "periph_palm_duck_pct=" << static_cast<unsigned>(pc.palm_duck_pct) << "\n";
        ss << "periph_led_mode=" << static_cast<unsigned>(pc.led_mode) << "\n";
        ss << "periph_led_brightness_pct=" << static_cast<unsigned>(pc.led_brightness_pct) << "\n";
        ss << "periph_led_color_mask=" << static_cast<unsigned>(pc.led_color_mask) << "\n";
        ss << "periph_imu_flags=" << static_cast<unsigned>(pc.imu_flags) << "\n";
        ss << "periph_auto_off_minutes=" << static_cast<unsigned>(pc.auto_off_minutes) << "\n";
    }
    ss << "mp_has=" << (of_snap.has_multipoint_state ? 1 : 0) << "\n";
    if (of_snap.has_multipoint_state) {
        const auto& mp = of_snap.multipoint_state;
        ss << "mp_enabled=" << (mp.enabled ? 1 : 0) << "\n";
        ss << "mp_policy=" << static_cast<int>(mp.policy) << "\n";
        ss << "mp_active_slot=" << static_cast<int>(mp.active_slot) << "\n";
        ss << "mp_host_count=" << mp.hosts.size() << "\n";
        for (size_t i = 0; i < mp.hosts.size(); ++i) {
            const auto& h = mp.hosts[i];
            std::string safe_name = h.name;
            for (char& ch : safe_name) {
                if (ch == '\n' || ch == '\r' || ch == '|') ch = ' ';
            }
            ss << "mp_host_" << i << "="
               << static_cast<int>(h.flags) << "|"
               << static_cast<int>(h.rssi_dbm) << "|"
               << safe_name << "\n";
        }
    }
    ss << "pair_has=" << (of_snap.has_pairing_proto_config ? 1 : 0) << "\n";
    if (of_snap.has_pairing_proto_config) {
        const auto& pp = of_snap.pairing_proto_config;
        char mid[8];
        std::snprintf(mid, sizeof(mid), "%02X%02X%02X",
                      pp.fast_pair_model_id[0], pp.fast_pair_model_id[1], pp.fast_pair_model_id[2]);
        std::string safe_sp = sanitize_single_line(pp.swift_pair_name);
        ss << "pair_fp_en=" << (pp.fast_pair_enabled ? 1 : 0) << "\n";
        ss << "pair_sp_en=" << (pp.swift_pair_enabled ? 1 : 0) << "\n";
        ss << "pair_fp_key=" << (pp.fast_pair_key_loaded ? 1 : 0) << "\n";
        ss << "pair_fp_disc=" << (pp.fast_pair_discoverable_only ? 1 : 0) << "\n";
        ss << "pair_fp_mid=" << mid << "\n";
        ss << "pair_fp_tx=" << static_cast<int>(pp.fast_pair_tx_power_dbm) << "\n";
        ss << "pair_sp_int=" << static_cast<unsigned>(pp.swift_pair_interval_ms) << "\n";
        ss << "pair_sp_name=" << safe_sp << "\n";
    }
    ss << "fm_has=" << (of_snap.has_find_my_state ? 1 : 0) << "\n";
    if (of_snap.has_find_my_state) {
        const auto& fm = of_snap.find_my_state;
        ss << "fm_siren=" << (fm.siren_active ? 1 : 0) << "\n";
        ss << "fm_siren_vol=" << static_cast<unsigned>(fm.siren_volume_pct) << "\n";
        ss << "fm_siren_rem=" << static_cast<unsigned>(fm.siren_remaining_s) << "\n";
        ss << "fm_apple_en=" << (fm.apple_haystack_enabled ? 1 : 0) << "\n";
        ss << "fm_google_en=" << (fm.google_fmdn_enabled ? 1 : 0) << "\n";
        ss << "fm_wake_en=" << (fm.periodic_wake_enabled ? 1 : 0) << "\n";
        ss << "fm_apple_key=" << (fm.apple_key_loaded ? 1 : 0) << "\n";
        ss << "fm_google_key=" << (fm.google_key_loaded ? 1 : 0) << "\n";
        ss << "fm_wake_s=" << static_cast<unsigned>(fm.wake_interval_s) << "\n";
        ss << "fm_burst_s=" << static_cast<unsigned>(fm.burst_duration_s) << "\n";
        ss << "fm_tx_dbm=" << static_cast<int>(fm.beacon_tx_power_dbm) << "\n";
        ss << "fm_rot_min=" << static_cast<unsigned>(fm.key_rotation_min) << "\n";
    }
    return ss.str();
}

std::string serialize_phon_state_kv(JniSessionContext& ctx) {
    drain_phon_smart_anc_events(ctx);
    const auto of_snap = (ctx.phon_client != nullptr)
        ? ctx.phon_client->snapshot()
        : phon::PhonSessionSnapshot{};
    return serialize_phon_state_kv_from_snapshot(ctx, of_snap);
}

std::array<int, PHON_EQ_BAND_COUNT> phon_preset_gains_db(
    jint wire_preset,
    const std::array<int, PHON_EQ_BAND_COUNT>& custom_gains
) noexcept {
    switch (wire_preset) {
        case 0x06: // Subwoofer / Bass boost
            return {6, 5, 3, 1, 0, 0, 0, 1, 1, 1};
        case 0x02: // Rock
            return {4, 3, 1, -1, -2, 0, 2, 3, 4, 3};
        case 0x07: // Soft
            return {1, 1, 0, 0, -1, -1, -2, -2, -1, 0};
        case 0x03: // Classical
            return {3, 2, 0, 0, 0, 0, 1, 2, 3, 4};
        case 0x01: // Vocal
            return {-2, -1, 0, 1, 3, 4, 3, 1, 0, -1};
        case 0x04: // Pop
            return {2, 3, 2, 0, -1, 1, 2, 2, 2, 1};
        case 0xF0: // Custom
            return custom_gains;
        default:   // Default / Balanced
            return {0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    }
}

std::array<int, PHON_EQ_BAND_COUNT> phon_sound_market_gains_db(jint slot_id) noexcept {
    switch (slot_id) {
        case 7: // VocalClarity
            return {-2, -1, 0, 1, 3, 4, 3, 2, 1, 0};
        case 8: // CinemaSub
            return {6, 5, 3, 1, -1, 0, 1, 2, 2, 1};
        case 9: // AcousticAir
            return {1, 1, 0, 0, 0, 1, 2, 3, 4, 4};
        default: // 6: StudioMonitor
            return {0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    }
}

jint apply_phon_ten_band_curve(
    JniSessionContext& ctx,
    const std::array<int, PHON_EQ_BAND_COUNT>& gains,
    jint eq_preset_code,
    bool update_custom_gains
) {
    const auto base = phon::CustomEqConfig::neutral_s40();
    std::vector<phon::PhonPeqBand> bands;
    bands.reserve(PHON_EQ_BAND_COUNT);
    int max_pos_gain = 0;
    for (size_t i = 0; i < PHON_EQ_BAND_COUNT; ++i) {
        const int clamped = std::clamp<int>(gains[i], -12, 12);
        if (clamped > max_pos_gain) max_pos_gain = clamped;
        bands.push_back(phon::PhonPeqBand{
            static_cast<uint8_t>(i),
            3,
            clamped != 0,
            phon::PhonFilterType::Peaking,
            static_cast<float>(base.bands[i].frequency_hz),
            1.41f,
            static_cast<float>(clamped)
        });
    }
    const float preamp_db = (max_pos_gain > 0) ? -static_cast<float>(max_pos_gain) : 0.0f;
    bool fast_delta = true;
    {
        std::lock_guard<std::mutex> lk(ctx.phon_state_mutex);
        if (ctx.phon_caps.has_value()) {
            fast_delta = ctx.phon_caps->has_feature(phon::PhonFeatureFlags::PeqStudioFastDelta);
        }
    }
    if (fast_delta) {
        phon::PhonPeqDeltaRequest req{};
        // AutoPreamp is computed authoritatively on firmware; omit ApplyPreamp so manual preamp isn't double-counted.
        req.flags = static_cast<uint8_t>(
            phon::PhonPeqStudioFlags::ReplaceAll |
            phon::PhonPeqStudioFlags::AutoPreamp
        );
        req.preamp_left_db = 0.0f;
        req.preamp_right_db = 0.0f;
        for (const auto& b : bands) {
            if (b.enabled) req.bands.push_back(b);
        }
        for (size_t idx = 0; idx < req.bands.size(); ++idx) {
            req.bands[idx].index = static_cast<uint8_t>(idx);
        }
        const auto r = ctx.phon_client->apply_peq_studio_delta(req);
        if (!r.ok()) return static_cast<jint>(r.error.code);
    } else {
        if (auto pr = ctx.phon_client->set_peq_preamp(preamp_db, preamp_db); !pr.ok()) {
            return static_cast<jint>(pr.error.code);
        }
        if (auto br = ctx.phon_client->set_peq_bands(bands); !br.ok()) {
            return static_cast<jint>(br.error.code);
        }
        if (auto cr = ctx.phon_client->commit_peq(); !cr.ok()) {
            return static_cast<jint>(cr.error.code);
        }
    }
    {
        std::lock_guard<std::mutex> lk(ctx.phon_state_mutex);
        ctx.phon_eq_preset = eq_preset_code;
        if (update_custom_gains) {
            for (size_t i = 0; i < PHON_EQ_BAND_COUNT; ++i) {
                ctx.phon_custom_gains[i] = std::clamp<int>(gains[i], -12, 12);
            }
        }
    }
    return PHON_OK;
}

std::vector<uint8_t> synthesize_simulated_preset_wav(uint8_t preset_id) {
    const uint16_t taps = (preset_id == 1u) ? 384u : 256u;
    constexpr uint16_t kChannels = 2u;
    constexpr uint32_t kRateHz = 48000u;
    const uint32_t data_bytes = static_cast<uint32_t>(taps) * kChannels * 2u;
    std::vector<uint8_t> wav;
    wav.reserve(44u + data_bytes);
    auto wr16 = [&](uint16_t v) {
        wav.push_back(static_cast<uint8_t>(v & 0xFFu));
        wav.push_back(static_cast<uint8_t>((v >> 8u) & 0xFFu));
    };
    auto wr32 = [&](uint32_t v) {
        wav.push_back(static_cast<uint8_t>(v & 0xFFu));
        wav.push_back(static_cast<uint8_t>((v >> 8u) & 0xFFu));
        wav.push_back(static_cast<uint8_t>((v >> 16u) & 0xFFu));
        wav.push_back(static_cast<uint8_t>((v >> 24u) & 0xFFu));
    };
    wav.insert(wav.end(), {'R', 'I', 'F', 'F'});
    wr32(36u + data_bytes);
    wav.insert(wav.end(), {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
    wr32(16u);
    wr16(1u); // PCM
    wr16(kChannels);
    wr32(kRateHz);
    wr32(kRateHz * kChannels * 2u);
    wr16(kChannels * 2u);
    wr16(16u);
    wav.insert(wav.end(), {'d', 'a', 't', 'a'});
    wr32(data_bytes);
    for (uint16_t i = 0; i < taps; ++i) {
        int16_t l = 0;
        int16_t r = 0;
        if (i == 0u) {
            l = 24000;
            r = 24000;
        } else if (i == 28u) {
            l = 3200;
            r = -2800;
        } else if (i == 61u && preset_id == 1u) {
            l = -2100;
            r = 2400;
        }
        wr16(static_cast<uint16_t>(l));
        wr16(static_cast<uint16_t>(r));
    }
    return wav;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeCoreVersion(JNIEnv* env, jclass) {
    return env->NewStringUTF(phon_version_string());
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeListSupportedModels(JNIEnv* env, jclass) {
    const auto profiles = phon::DeviceRegistry::release_catalog_profiles();
    std::ostringstream ss;
    for (const auto& p : profiles) {
        ss << p.pid << "|"
           << sanitize_single_line(p.project_name) << "|"
           << sanitize_single_line(p.display_name) << "|"
           << form_factor_token(p) << "|"
           << (p.in_release_catalog ? 1 : 0) << "\n";
    }
    const std::string out = ss.str();
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeInferPidFromName(
    JNIEnv* env,
    jclass,
    jstring jname
) {
    const std::string name = jstring_to_utf8(env, jname);
    if (const auto* profile = phon::DeviceRegistry::identify_device(std::nullopt, name)) {
        return static_cast<jint>(profile->pid);
    }
    return -1;
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeParseBleAdvertisement(
    JNIEnv* env,
    jclass,
    jbyteArray jpayload,
    jstring jlocal_name
) {
    const std::vector<uint8_t> payload = jbytearray_to_vec(env, jpayload);
    const std::string local_name = jstring_to_utf8(env, jlocal_name);
    if (!payload.empty()) {
        const auto parsed = phon::DeviceRegistry::parse_ble_manufacturer_data(payload, local_name);
        if (parsed.ok() && parsed.value.has_value()) {
            return static_cast<jint>(parsed.value->pid);
        }
    }
    if (!local_name.empty()) {
        if (const auto* profile = phon::DeviceRegistry::identify_device(std::nullopt, local_name)) {
            return static_cast<jint>(profile->pid);
        }
    }
    return -1;
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeGetModelCapabilities(
    JNIEnv* env,
    jclass,
    jint pid
) {
    const phon::DeviceProfile* found = phon::DeviceRegistry::find_by_pid(static_cast<uint16_t>(pid));
    if (found == nullptr) {
        found = phon::DeviceRegistry::find_by_model(phon::ModelId::S40);
    }
    if (found == nullptr) {
        return env->NewStringUTF("");
    }
    const auto& cap = found->capabilities;
    std::ostringstream ss;
    ss << "pid=" << found->pid << "\n";
    ss << "model_code=" << sanitize_single_line(found->project_name) << "\n";
    ss << "marketing_name=" << sanitize_single_line(found->display_name) << "\n";
    ss << "form_factor=" << form_factor_token(*found) << "\n";
    ss << "primary_uuid=" << sanitize_single_line(found->primary_rfcomm_uuid) << "\n";
    ss << "fallback_uuid=" << sanitize_single_line(found->fallback_rfcomm_uuid) << "\n";
    ss << "in_release=" << (found->in_release_catalog ? 1 : 0) << "\n";
    ss << "supports_anc=" << (cap.supports_anc ? 1 : 0) << "\n";
    ss << "supports_transparency=" << (cap.supports_transparency ? 1 : 0) << "\n";
    ss << "supports_anc_depth=" << (cap.supports_anc_depth ? 1 : 0) << "\n";
    ss << "supports_adaptive_anc=" << (cap.supports_adaptive_anc ? 1 : 0) << "\n";
    ss << "supports_wind_reduction=" << (cap.supports_wind_noise_reduction ? 1 : 0) << "\n";
    ss << "supports_builtin_eq=" << (cap.supports_eq_presets ? 1 : 0) << "\n";
    ss << "supports_custom_eq=" << (cap.supports_custom_eq_10band ? 1 : 0) << "\n";
    ss << "supports_sound_market=" << (cap.supports_sound_market ? 1 : 0) << "\n";
    ss << "supports_ldac=" << (cap.supports_ldac ? 1 : 0) << "\n";
    ss << "supports_spatial_audio=" << (cap.supports_spatial_audio ? 1 : 0) << "\n";
    ss << "supports_game_mode=" << (cap.supports_game_mode ? 1 : 0) << "\n";
    ss << "supports_multipoint=" << (cap.supports_multipoint ? 1 : 0) << "\n";
    ss << "supports_touch_gestures=" << (cap.supports_touch_gestures ? 1 : 0) << "\n";
    ss << "supports_touch_sleep_mode=" << (cap.supports_touch_sleep_mode ? 1 : 0) << "\n";
    ss << "supports_find_ring=" << (cap.supports_find_device ? 1 : 0) << "\n";
    ss << "supports_rename=" << (cap.supports_bluetooth_rename ? 1 : 0) << "\n";
    ss << "supports_auto_off=" << (cap.supports_auto_off_timer ? 1 : 0) << "\n";
    ss << "supports_wear_detection=" << (cap.supports_wear_detection ? 1 : 0) << "\n";
    ss << "supports_rcsp_ota=" << (cap.supports_jieli_ufw_ota ? 1 : 0) << "\n";
    ss << "has_dual_battery=" << (cap.supports_tws_battery ? 1 : 0) << "\n";
    ss << "has_case_battery=" << (cap.supports_tws_battery ? 1 : 0) << "\n";
    ss << "supported_eq_presets=";
    for (size_t i = 0; i < found->supported_eq_presets.size(); ++i) {
        if (i > 0u) ss << ",";
        ss << static_cast<unsigned>(found->supported_eq_presets[i]);
    }
    ss << "\n";

    const std::string out = ss.str();
    return new_jstring_utf8(env, out);
}

JNIEXPORT jlong JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeCreateSession(
    JNIEnv* env,
    jclass,
    jint pid,
    jboolean simulated_device,
    jobject callbacks
) {
    auto ctx = std::make_shared<JniSessionContext>();
    env->GetJavaVM(&ctx->vm);
    ctx->pid = static_cast<uint16_t>(pid);
    ctx->simulated = (simulated_device == JNI_TRUE);

    if (const auto* prof = phon::DeviceRegistry::find_by_pid(ctx->pid)) {
        ctx->model_id = prof->model_id;
    } else {
        ctx->model_id = phon::ModelId::S40;
    }

    if (callbacks != nullptr) {
        ctx->callback_ref = env->NewGlobalRef(callbacks);
        jclass cls = env->FindClass("org/openhaylou/android/core/OpenHaylouNativeCallbacks");
        if (cls == nullptr) {
            env->ExceptionClear();
            cls = env->GetObjectClass(callbacks);
        }
        if (cls != nullptr) {
            ctx->mid_send_control = env->GetMethodID(cls, "onSendControlBytes", "([B)V");
            if (env->ExceptionCheck()) { env->ExceptionClear(); ctx->mid_send_control = nullptr; }
            ctx->mid_send_rcsp = env->GetMethodID(cls, "onSendRcspBytes", "([B)V");
            if (env->ExceptionCheck()) { env->ExceptionClear(); ctx->mid_send_rcsp = nullptr; }
            ctx->mid_state_updated = env->GetMethodID(cls, "onStateUpdated", "(Ljava/lang/String;)V");
            if (env->ExceptionCheck()) { env->ExceptionClear(); ctx->mid_state_updated = nullptr; }
            ctx->mid_ota_progress = env->GetMethodID(cls, "onOtaProgress", "(IIJJLjava/lang/String;)V");
            if (env->ExceptionCheck()) { env->ExceptionClear(); ctx->mid_ota_progress = nullptr; }
            env->DeleteLocalRef(cls);
        }
    }

    std::weak_ptr<JniSessionContext> weak_ctx = ctx;

    if (ctx->simulated) {
        ctx->sim_transport = phon::SimulatedS40Transport::for_pid(ctx->pid);
        ctx->client = std::make_unique<phon::OpenHaylouClient>(ctx->sim_transport);
        ctx->client->set_state_changed_callback([weak_ctx](const phon::DeviceState& st) {
            if (auto locked = weak_ctx.lock()) {
                locked->emit_state(st);
            }
        });
        (void)ctx->client->connect(phon::kRedactedMacPlaceholder, ctx->model_id, false);
    } else {
        phon::CallbackTransport::Hooks hooks;
        hooks.name = "AndroidBluetoothRfcomm";
        hooks.connect_fn = [weak_ctx](phon::TransportChannel ch, std::string_view, std::string_view) {
            if (auto locked = weak_ctx.lock()) {
                const auto idx = static_cast<uint8_t>(ch);
                if (idx < 3u) locked->ch_connected[idx].store(true, std::memory_order_release);
                return phon::Result<void>::success();
            }
            return phon::Result<void>::failure(phon::ErrorCode::NotConnected, "Session closed");
        };
        hooks.disconnect_fn = [weak_ctx](phon::TransportChannel ch) {
            if (auto locked = weak_ctx.lock()) {
                const auto idx = static_cast<uint8_t>(ch);
                if (idx < 3u) locked->ch_connected[idx].store(false, std::memory_order_release);
            }
        };
        hooks.is_connected_fn = [weak_ctx](phon::TransportChannel ch) {
            if (auto locked = weak_ctx.lock()) {
                const auto idx = static_cast<uint8_t>(ch);
                return idx < 3u && locked->ch_connected[idx].load(std::memory_order_acquire);
            }
            return false;
        };
        hooks.prime_spp_fn = [](std::string_view) {
            return phon::Result<void>::success();
        };
        hooks.write_fn = [weak_ctx](phon::TransportChannel ch, std::span<const uint8_t> data) {
            auto locked = weak_ctx.lock();
            if (!locked) {
                return phon::Result<void>::failure(phon::ErrorCode::NotConnected, "Session closed");
            }
            if (ch == phon::TransportChannel::OpenHaylouControlRfcomm) {
                locked->emit_bytes(locked->mid_send_control, data.data(), data.size());
                return phon::Result<void>::success();
            }
            if (ch == phon::TransportChannel::JieliRcspSpp || ch == phon::TransportChannel::JieliRcspBle) {
                locked->inspect_rcsp_tx_frame(data);
                locked->emit_bytes(locked->mid_send_rcsp, data.data(), data.size());
                return phon::Result<void>::success();
            }
            return phon::Result<void>::failure(phon::ErrorCode::InvalidArgument, "Unknown channel");
        };

        ctx->cb_transport = std::make_shared<phon::CallbackTransport>(std::move(hooks));
        ctx->client = std::make_unique<phon::OpenHaylouClient>(ctx->cb_transport);
        if (!g_adapter_available.load(std::memory_order_acquire)) {
            ctx->client->set_adapter_available(false);
        }
        ctx->client->set_state_changed_callback([weak_ctx](const phon::DeviceState& st) {
            if (auto locked = weak_ctx.lock()) {
                locked->emit_state(st);
            }
        });
        (void)ctx->client->connect(phon::kRedactedMacPlaceholder, ctx->model_id, false);
    }

    return register_session(std::move(ctx));
}

JNIEXPORT void JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeDestroySession(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (auto ctx = take_session(handle)) {
        ctx->shutdown();
    }
}

JNIEXPORT void JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetAdapterAvailable(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean available
) {
    const bool avail = (available == JNI_TRUE);
    if (handle == 0) {
        g_adapter_available.store(avail, std::memory_order_release);
        std::vector<std::shared_ptr<JniSessionContext>> sessions;
        {
            std::lock_guard<std::mutex> lock(g_sessions_mutex);
            sessions.reserve(g_sessions.size());
            for (const auto& entry : g_sessions) {
                if (entry.second != nullptr && !entry.second->simulated) {
                    sessions.push_back(entry.second);
                }
            }
        }
        for (const auto& ctx : sessions) {
            if (ctx->client != nullptr) {
                ctx->client->set_adapter_available(avail);
            }
            if (ctx->phon_client != nullptr) {
                ctx->phon_client->set_adapter_available(avail);
            }
        }
        return;
    }
    if (auto ctx = find_session(handle)) {
        if (ctx->simulated) return;
        if (ctx->client != nullptr) {
            ctx->client->set_adapter_available(avail);
        }
        if (ctx->phon_client != nullptr) {
            ctx->phon_client->set_adapter_available(avail);
        }
    }
}

JNIEXPORT void JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSimulateHardwareAncButton(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx != nullptr && ctx->simulated && ctx->sim_transport != nullptr) {
        ctx->sim_transport->simulate_hardware_anc_button_cycle();
    }
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeFeedControlBytes(
    JNIEnv* env,
    jclass,
    jlong handle,
    jbyteArray jchunk
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->cb_transport == nullptr) return PHON_ERR_INVALID_ARG;
    const std::vector<uint8_t> bytes = jbytearray_to_vec(env, jchunk);
    if (!bytes.empty()) {
        ctx->cb_transport->deliver_rx(phon::TransportChannel::OpenHaylouControlRfcomm, bytes);
    }
    return PHON_OK;
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSyncInitialState(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        const auto hres = ctx->phon_client->hydrate_full_session(3000);
        if (!hres.ok()) return static_cast<jint>(hres.error.code);
        const auto& snap = *hres.value;
        std::optional<phon::PhonCapabilities> caps_copy;
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            if (snap.has_device_state) {
                ctx->phon_state = snap.device_state;
            }
            if (snap.has_cue_config) {
                ctx->phon_cues = snap.cue_config;
            }
            if (snap.has_smart_anc_config) {
                ctx->phon_smart_anc_cfg = snap.smart_anc_config;
                ctx->phon_state.wind_noise_cancel =
                    (snap.smart_anc_config.wind_mode != phon::PhonWindMode::Off);
            }
            if (snap.has_smart_anc_telemetry) {
                ctx->phon_smart_anc_telem = snap.smart_anc_telemetry;
            }
            caps_copy = ctx->phon_caps;
        }
        if (snap.has_peq_studio_state) {
            ctx->phon_factory_comp.store(
                (snap.peq_studio_state.flags & phon::PhonPeqStudioFlags::FactoryCompEnabled) != 0u,
                std::memory_order_release
            );
        }
        if (const auto real_caps = ctx->phon_client->cached_capabilities()) {
            if (!real_caps->synthesized_fallback) {
                std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
                ctx->phon_caps = *real_caps;
                caps_copy = *real_caps;
            }
        }
        if (has_smart_anc_v2_caps(caps_copy) &&
            caps_copy->has_feature(phon::PhonFeatureFlags::FitSealCalib)) {
            if (auto fc = ctx->phon_client->run_fit_calibration(
                    {phon::PhonFitCalibAction::GetStatus, true, 40, 0});
                fc.ok()) {
                std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
                ctx->phon_fit_calib = *fc.value;
            }
        }
        ctx->initial_sync_done.store(true, std::memory_order_release);
        return PHON_OK;
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->sync_full_state().error.code);
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeGetStateSnapshot(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) {
        return env->NewStringUTF("");
    }
    if (ctx->is_phon) {
        const std::string kv = serialize_phon_state_kv(*ctx);
        return new_jstring_utf8(env, kv);
    }
    if (ctx->client == nullptr) {
        return env->NewStringUTF("");
    }
    const std::string kv = serialize_cpp_state_kv(ctx->client->state());
    return new_jstring_utf8(env, kv);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetAncMode(
    JNIEnv*,
    jclass,
    jlong handle,
    jint wire_mode
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        phon::PhonAncDepth depth = phon::PhonAncDepth::Deep;
        bool wind = true;
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            depth = ctx->phon_state.anc_depth;
            wind = (ctx->phon_smart_anc_cfg.wind_mode != phon::PhonWindMode::Off);
        }
        const auto m = map_stock_wire_to_phon_anc(wire_mode);
        const auto res = ctx->phon_client->set_anc(m, depth, wind);
        if (res.ok()) {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_state.anc_mode = m;
            ctx->phon_state.wind_noise_cancel = wind;
        }
        return static_cast<jint>(res.error.code);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(
        ctx->client->set_anc_mode(static_cast<phon::AncMode>(wire_mode)).error.code
    );
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetAncDepth(
    JNIEnv*,
    jclass,
    jlong handle,
    jint wire_level
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        phon::PhonAncMode mode = phon::PhonAncMode::On;
        bool wind = true;
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            mode = ctx->phon_state.anc_mode;
            wind = (ctx->phon_smart_anc_cfg.wind_mode != phon::PhonWindMode::Off);
        }
        const auto d = map_stock_wire_to_phon_depth(wire_level);
        const auto res = ctx->phon_client->set_anc(mode, d, wind);
        if (res.ok()) {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_state.anc_depth = d;
            ctx->phon_state.wind_noise_cancel = wind;
        }
        return static_cast<jint>(res.error.code);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(
        ctx->client->set_anc_depth(static_cast<phon::AncDepthLevel>(wire_level)).error.code
    );
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetWindNoiseReduction(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        phon::PhonAncMode mode = phon::PhonAncMode::On;
        phon::PhonAncDepth depth = phon::PhonAncDepth::Deep;
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            mode = ctx->phon_state.anc_mode;
            depth = ctx->phon_state.anc_depth;
        }
        const bool w = (enabled == JNI_TRUE);
        const auto res = ctx->phon_client->set_anc(mode, depth, w);
        if (res.ok()) {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_state.wind_noise_cancel = w;
            if (!w) {
                ctx->phon_smart_anc_cfg.wind_mode = phon::PhonWindMode::Off;
            } else if (ctx->phon_smart_anc_cfg.wind_mode == phon::PhonWindMode::Off) {
                ctx->phon_smart_anc_cfg.wind_mode = phon::PhonWindMode::Auto;
            }
        }
        return static_cast<jint>(res.error.code);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(
        ctx->client->set_wind_noise_reduction(enabled == JNI_TRUE).error.code
    );
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSelectBuiltInEqPreset(
    JNIEnv*,
    jclass,
    jlong handle,
    jint wire_preset
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        std::array<int, PHON_EQ_BAND_COUNT> custom_copy{};
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            custom_copy = ctx->phon_custom_gains;
        }
        const auto gains = phon_preset_gains_db(wire_preset, custom_copy);
        return apply_phon_ten_band_curve(*ctx, gains, wire_preset, false);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(
        ctx->client->set_eq_preset(static_cast<phon::EqPreset>(wire_preset)).error.code
    );
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeApplyCustomEq10Band(
    JNIEnv* env,
    jclass,
    jlong handle,
    jintArray jgains
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || jgains == nullptr) return PHON_ERR_INVALID_ARG;
    if (env->GetArrayLength(jgains) < PHON_EQ_BAND_COUNT) return PHON_ERR_INVALID_ARG;

    std::array<jint, PHON_EQ_BAND_COUNT> gains{};
    env->GetIntArrayRegion(jgains, 0, PHON_EQ_BAND_COUNT, gains.data());

    if (ctx->is_phon && ctx->phon_client != nullptr) {
        std::array<int, PHON_EQ_BAND_COUNT> clamped{};
        for (size_t i = 0; i < PHON_EQ_BAND_COUNT; ++i) {
            clamped[i] = std::clamp<int>(gains[i], -12, 12);
        }
        return apply_phon_ten_band_curve(*ctx, clamped, 0xF0, true);
    }

    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    phon::CustomEqConfig cfg = phon::CustomEqConfig::neutral_s40();
    cfg.name = "Custom";
    for (size_t i = 0; i < PHON_EQ_BAND_COUNT; ++i) {
        cfg.bands[i].gain_db = static_cast<float>(std::clamp<int>(gains[i], -12, 12));
    }
    return static_cast<jint>(ctx->client->set_custom_eq(cfg).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSelectSoundMarketPreset(
    JNIEnv*,
    jclass,
    jlong handle,
    jint slot_id
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        const auto gains = phon_sound_market_gains_db(slot_id);
        return apply_phon_ten_band_curve(*ctx, gains, 0xF0, true);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(
        ctx->client->set_sound_market_preset(static_cast<phon::SoundMarketPreset>(slot_id)).error.code
    );
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetLdacEnabled(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        const auto m = (enabled == JNI_TRUE)
            ? phon::PhonAudioMode::ClassicLdac
            : phon::PhonAudioMode::ClassicAacSbc;
        const auto res = ctx->phon_client->set_audio_mode(m);
        if (res.ok()) {
            if (const auto st = ctx->phon_client->get_device_state(800); st.ok()) {
                std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
                ctx->phon_state = *st.value;
            } else {
                std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
                ctx->phon_state.audio_mode = m;
            }
        }
        return static_cast<jint>(res.error.code);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    const auto res = ctx->client->set_ldac(enabled == JNI_TRUE);
    if (res.ok()) {
        (void)ctx->client->refresh_connected_peers();
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetSpatialAudioMode(
    JNIEnv*,
    jclass,
    jlong handle,
    jint wire_mode
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    const auto st = ctx->client->state();
    return static_cast<jint>(
        ctx->client->set_spatial_audio(static_cast<phon::SpatialAudioMode>(wire_mode), st.spatial_scene).error.code
    );
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetSpatialAudioScene(
    JNIEnv*,
    jclass,
    jlong handle,
    jint wire_scene
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    const auto st = ctx->client->state();
    const auto active_mode = (st.spatial_mode == phon::SpatialAudioMode::Off)
        ? phon::SpatialAudioMode::Static
        : st.spatial_mode;
    return static_cast<jint>(
        ctx->client->set_spatial_audio(active_mode, static_cast<phon::SpatialAudioScene>(wire_scene)).error.code
    );
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetGameMode(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->set_game_mode(enabled == JNI_TRUE).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetMultipointEnabled(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->set_multipoint(enabled == JNI_TRUE).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetTouchGesture(
    JNIEnv*,
    jclass,
    jlong handle,
    jint side,
    jint trigger,
    jint action
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    phon::TouchGestureMapping mapping{};
    mapping.right_side = (side != 0);
    mapping.trigger = static_cast<phon::TouchGestureTrigger>(trigger);
    mapping.action = static_cast<phon::TouchGestureAction>(action);
    return static_cast<jint>(ctx->client->set_touch_gesture(mapping).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetTouchSleepMode(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->set_touch_sleep_mode(enabled == JNI_TRUE).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetFindHeadsetRing(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean ringing
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->find_device(ringing == JNI_TRUE).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeRenameBluetooth(
    JNIEnv* env,
    jclass,
    jlong handle,
    jstring jname
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    const std::string name = jstring_to_utf8(env, jname);
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        return static_cast<jint>(ctx->phon_client->set_device_name(name).error.code);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->set_bluetooth_name(name).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetWearDetection(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        phon::PhonPeripheralConfig pc{};
        const auto cur_snap = ctx->phon_client->snapshot();
        if (cur_snap.has_peripheral_config) {
            pc = cur_snap.peripheral_config;
        }
        if (enabled == JNI_TRUE) {
            pc.imu_flags |= phon::PhonImuFlags::WearDetectEnabled;
        } else {
            pc.imu_flags = static_cast<uint8_t>(pc.imu_flags & ~phon::PhonImuFlags::WearDetectEnabled);
        }
        const auto res = ctx->phon_client->set_peripheral_config(pc);
        return static_cast<jint>(res.error.code);
    }
    if (ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->set_wear_detection(enabled == JNI_TRUE).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetAutoOffMinutes(
    JNIEnv*,
    jclass,
    jlong handle,
    jint minutes
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->set_auto_off_timer(static_cast<uint16_t>(minutes)).error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeFactoryReset(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr) return PHON_ERR_INVALID_ARG;
    return static_cast<jint>(ctx->client->factory_reset().error.code);
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeValidateUfwBuffer(
    JNIEnv* env,
    jclass,
    jstring,
    jbyteArray jbytes
) {
    const std::vector<uint8_t> bytes = jbytearray_to_vec(env, jbytes);
    const auto res = phon::UfwVerifier::verify_bytes(bytes);

    std::ostringstream ss;
    if (!res.ok() || !res.value.has_value()) {
        ss << "valid=0\n";
        ss << "file_size=" << bytes.size() << "\n";
        ss << "summary=" << sanitize_single_line(res.error.message.empty() ? "Invalid .ufw container" : res.error.message) << "\n";
        const std::string out = ss.str();
        return env->NewStringUTF(out.c_str());
    }

    const auto& rpt = *res.value;
    const bool b1_ok = !rpt.flash_banks.empty() &&
        rpt.flash_banks[0].h1000.header_crc_valid &&
        rpt.flash_banks[0].h1000.plaintext_crc_valid &&
        rpt.flash_banks[0].h1000.ciphertext_crc_valid;
    const bool b2_ok = (rpt.flash_banks.size() < 2) ? b1_ok : (
        rpt.flash_banks[1].h1000.header_crc_valid &&
        rpt.flash_banks[1].h1000.plaintext_crc_valid &&
        rpt.flash_banks[1].h1000.ciphertext_crc_valid
    );

    ss << "valid=" << (rpt.valid ? 1 : 0) << "\n";
    ss << "file_size=" << rpt.file_size << "\n";
    ss << "chip_name=" << sanitize_single_line(rpt.chip_name) << "\n";
    ss << "chip_key=" << format_hex16(rpt.derived_chip_key) << "\n";
    ss << "version=" << rpt.ufw_version << "\n";
    ss << "entry_count=" << rpt.entries.size() << "\n";
    ss << "header_crc_ok=" << (rpt.valid ? 1 : 0) << "\n";
    ss << "dir_crc_ok=" << (rpt.valid ? 1 : 0) << "\n";
    ss << "bank1_h1000_ok=" << (b1_ok ? 1 : 0) << "\n";
    ss << "bank2_h1000_ok=" << (b2_ok ? 1 : 0) << "\n";
    if (!rpt.flash_banks.empty()) {
        const auto& h = rpt.flash_banks[0].h1000;
        ss << "bank_el=" << h.bank_length << "\n";
        ss << "bank_eh=" << format_hex16(h.header_crc16) << "\n";
        ss << "bank_ed=" << format_hex16(h.plaintext_crc16) << "\n";
        ss << "bank_ecrc=" << format_hex16(h.ciphertext_crc16) << "\n";
    }
    ss << "preserves_ancif=" << (rpt.preserves_ancif ? 1 : 0) << "\n";
    ss << "summary=" << sanitize_single_line(rpt.summary) << "\n";

    const std::string out = ss.str();
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeStartRcspOta(
    JNIEnv* env,
    jclass,
    jlong handle,
    jbyteArray jufw,
    jboolean dry_run_only
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->client == nullptr || jufw == nullptr) return PHON_ERR_INVALID_ARG;

    const std::vector<uint8_t> ufw_bytes = jbytearray_to_vec(env, jufw);
    if (ufw_bytes.empty()) return PHON_ERR_INVALID_ARG;

    const auto st = ctx->client->state();
    const uint8_t battery = st.battery.single_percent.value_or(
        st.battery.left_percent.value_or(80u)
    );
    const size_t host_count = std::max<size_t>(1u, st.connected_peers.size());

    if (dry_run_only == JNI_TRUE) {
        phon::RcspOtaSession preflight;
        const auto ver = preflight.load_and_verify_ufw(ufw_bytes, battery, host_count);
        if (!ver.ok()) {
            const std::string err_detail =
                "step=ValidatingUfw code=" + std::to_string(static_cast<int>(ver.error.code)) +
                " status=" + std::to_string(static_cast<unsigned>(ver.error.device_status)) +
                " msg=" + ver.error.message;
            jni_ota_log_error("jni_ota_dryrun_fail " + err_detail);
            ctx->emit_ota_progress(10, 0, 0, static_cast<jlong>(ufw_bytes.size()), err_detail);
            return static_cast<jint>(ver.error.code);
        }
        ctx->emit_ota_progress(
            9,
            1000,
            0,
            static_cast<jlong>(ufw_bytes.size()),
            "step=DryRunPassed msg=Ready to update"
        );
        return PHON_OK;
    }

    ctx->reset_ota_counters();
    jni_ota_log_error(
        "jni_ota_start size=" + std::to_string(ufw_bytes.size()) +
        " sim=" + std::to_string(ctx->simulated ? 1 : 0) +
        " batt=" + std::to_string(static_cast<unsigned>(battery)) +
        " peers=" + std::to_string(host_count)
    );

    // Unified synchronous timed RCSP OTA execution on OpenHaylouClient (both simulated and real SPP)
    auto last_active_step = std::make_shared<std::atomic<int>>(
        static_cast<int>(phon::OtaPhase::Authenticating)
    );
    std::weak_ptr<JniSessionContext> weak_ctx = ctx;
    const auto r = ctx->client->run_rcsp_ota(
        ufw_bytes,
        [weak_ctx, last_active_step](const phon::OtaProgress& prog) {
            if (prog.phase != phon::OtaPhase::Failed && prog.phase != phon::OtaPhase::Cancelled) {
                last_active_step->store(static_cast<int>(prog.phase), std::memory_order_relaxed);
            }
            if (auto locked = weak_ctx.lock()) {
                const int ui_code = map_ota_phase_to_ui_code(prog.phase);
                const int permille = std::clamp(static_cast<int>(prog.percent * 10.0f + 0.5f), 0, 1000);
                const int bucket = (prog.phase == phon::OtaPhase::TransferringBlocks)
                    ? (permille / 100)
                    : 0;
                const int log_key = (static_cast<int>(prog.phase) << 8) | (bucket & 0xFF);
                if (locked->ota_last_logged_key.exchange(log_key, std::memory_order_relaxed) != log_key) {
                    jni_ota_log_error(
                        std::string("jni_ota_phase step=") + ota_phase_diagnostic_name(prog.phase) +
                        " permille=" + std::to_string(permille) +
                        " off=" + std::to_string(prog.bytes_transferred) +
                        "/" + std::to_string(prog.total_bytes) +
                        " msg=" + prog.message
                    );
                }
                const std::string diag =
                    std::string("step=") + ota_phase_diagnostic_name(prog.phase) +
                    " msg=" + prog.message;
                locked->emit_ota_progress(
                    ui_code,
                    permille,
                    static_cast<jlong>(prog.bytes_transferred),
                    static_cast<jlong>(prog.total_bytes),
                    diag
                );
            }
        },
        300000u
    );

    const auto failed_step = static_cast<phon::OtaPhase>(
        last_active_step->load(std::memory_order_relaxed)
    );
    jni_ota_log_error(
        std::string("jni_ota_end step=") + ota_phase_diagnostic_name(failed_step) +
        " rc=" + std::to_string(static_cast<int>(r.error.code)) +
        " status=" + std::to_string(static_cast<unsigned>(r.error.device_status)) +
        " e5_count=" + std::to_string(ctx->ota_e5_count.load()) +
        " last_e5_off=" + std::to_string(ctx->ota_last_e5_off.load()) +
        " last_e5_len=" + std::to_string(ctx->ota_last_e5_len.load()) +
        " msg=" + r.error.message
    );

    if (!r.ok()) {
        const std::string err_detail =
            std::string("step=") + ota_phase_diagnostic_name(failed_step) +
            " code=" + std::to_string(static_cast<int>(r.error.code)) +
            " status=" + std::to_string(static_cast<unsigned>(r.error.device_status)) +
            " e5=" + std::to_string(ctx->ota_e5_count.load()) +
            " msg=" + r.error.message;
        ctx->emit_ota_progress(10, 0, 0, static_cast<jlong>(ufw_bytes.size()), err_detail);
    }
    return static_cast<jint>(r.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeFeedRcspBytes(
    JNIEnv* env,
    jclass,
    jlong handle,
    jbyteArray jchunk
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->cb_transport == nullptr) return PHON_ERR_INVALID_ARG;
    const std::vector<uint8_t> chunk = jbytearray_to_vec(env, jchunk);
    if (!chunk.empty()) {
        ctx->inspect_rcsp_rx_chunk(chunk);
        ctx->cb_transport->deliver_rx(phon::TransportChannel::JieliRcspSpp, chunk);
    }
    return PHON_OK;
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeCancelRcspOta(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr) return PHON_ERR_INVALID_ARG;
    if (ctx->is_phon && ctx->phon_client != nullptr) {
        ctx->phon_client->cancel_ota();
        return PHON_OK;
    }
    if (ctx->cb_transport != nullptr) {
        ctx->cb_transport->deliver_state(
            phon::TransportChannel::JieliRcspSpp,
            false,
            "RCSP OTA stream closed or cancelled"
        );
    }
    return PHON_OK;
}

JNIEXPORT jboolean JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeIsPhonServiceUuid(
    JNIEnv* env,
    jclass,
    jstring juuid
) {
    if (juuid == nullptr) return JNI_FALSE;
    const std::string uuid = jstring_to_utf8(env, juuid);
    return phon::is_phon_service_uuid(uuid) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeParsePhonAdvertisement(
    JNIEnv* env,
    jclass,
    jbyteArray jpayload,
    jobjectArray juuids,
    jstring jname
) {
    std::vector<uint8_t> payload = (jpayload != nullptr) ? jbytearray_to_vec(env, jpayload) : std::vector<uint8_t>{};
    bool has_svc = false;
    if (juuids != nullptr) {
        const jsize n = env->GetArrayLength(juuids);
        for (jsize i = 0; i < n; ++i) {
            auto* jstr = static_cast<jstring>(env->GetObjectArrayElement(juuids, i));
            if (jstr != nullptr) {
                const std::string s = jstring_to_utf8(env, jstr);
                env->DeleteLocalRef(jstr);
                if (phon::is_phon_service_uuid(s)) {
                    has_svc = true;
                    break;
                }
            }
        }
    }
    const std::string local_name = (jname != nullptr) ? jstring_to_utf8(env, jname) : "";
    const auto res = phon::parse_phon_advertisement(payload, has_svc, local_name);
    if (!res.ok()) {
        return env->NewStringUTF("");
    }
    const auto& info = *res.value;
    auto contains_s40_ci = [](std::string_view hay) {
        for (size_t i = 0; i + 2 < hay.size(); ++i) {
            const char c0 = static_cast<char>(std::tolower(static_cast<unsigned char>(hay[i])));
            const char c1 = hay[i + 1];
            const char c2 = hay[i + 2];
            if (c0 == 's' && c1 == '4' && c2 == '0') {
                return true;
            }
        }
        return false;
    };
    const bool s40_named = contains_s40_ci(local_name);
    uint16_t resolved_model_id = info.model_id;
    uint16_t pid = 0;
    if (info.has_manufacturer_beacon) {
        if (info.model_id != 0u && info.matched_model.has_value()) {
            if (const auto* prof = phon::DeviceRegistry::find_by_model(*info.matched_model)) {
                pid = prof->pid;
            }
        }
    } else {
        // UUID-only advertisement without 0x464F beacon: only classify as S40 when name matches S40.
        if (s40_named) {
            resolved_model_id = static_cast<uint16_t>(phon::ModelId::S40);
            if (const auto* prof = phon::DeviceRegistry::find_by_model(phon::ModelId::S40)) {
                pid = prof->pid;
            } else {
                pid = 0x22;
            }
        } else {
            resolved_model_id = 0u;
            pid = 0u;
        }
    }
    std::ostringstream ss;
    ss << "matched=1\n";
    ss << "beacon_version=" << static_cast<unsigned>(info.beacon_version) << "\n";
    ss << "model_id=" << resolved_model_id << "\n";
    ss << "pid=" << pid << "\n";
    ss << "has_mfg_beacon=" << (info.has_manufacturer_beacon ? 1 : 0) << "\n";
    ss << "proto_version=" << static_cast<unsigned>(info.proto_version) << "\n";
    ss << "flags=" << static_cast<unsigned>(info.beacon_flags) << "\n";
    ss << "battery_pct=" << (info.battery_percent ? static_cast<int>(*info.battery_percent) : -1) << "\n";
    ss << "feature_hint_lo16=" << info.feature_hint_lo16 << "\n";
    ss << "connectable_ready=" << (info.is_connectable_ready() ? 1 : 0) << "\n";
    ss << "charging=" << (info.is_charging() ? 1 : 0) << "\n";
    ss << "ota_tentative=" << (info.is_ota_tentative_pending() ? 1 : 0) << "\n";
    return env->NewStringUTF(ss.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeDefaultPhonCapabilities(
    JNIEnv* env,
    jclass,
    jint model_id
) {
    const auto caps = phon::default_phon_capabilities(static_cast<phon::ModelId>(model_id));
    return env->NewStringUTF(serialize_phon_capabilities_kv(caps).c_str());
}

JNIEXPORT jlong JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeCreatePhonSession(
    JNIEnv* env,
    jclass,
    jint model_id,
    jboolean simulated_device,
    jobject callbacks
) {
    auto ctx = std::make_shared<JniSessionContext>();
    env->GetJavaVM(&ctx->vm);
    ctx->is_phon = true;
    ctx->model_id = static_cast<phon::ModelId>(model_id);
    if (model_id != 0) {
        if (const auto* prof = phon::DeviceRegistry::find_by_model(ctx->model_id)) {
            ctx->pid = prof->pid;
        } else {
            ctx->pid = 0;
        }
    } else {
        ctx->pid = 0;
    }
    ctx->simulated = (simulated_device == JNI_TRUE);

    if (callbacks != nullptr) {
        ctx->callback_ref = env->NewGlobalRef(callbacks);
        jclass cls = env->FindClass("org/openhaylou/android/core/OpenHaylouNativeCallbacks");
        if (cls == nullptr) {
            env->ExceptionClear();
            cls = env->GetObjectClass(callbacks);
        }
        ctx->mid_state_updated = env->GetMethodID(cls, "onStateUpdated", "(Ljava/lang/String;)V");
        ctx->mid_ota_progress = env->GetMethodID(cls, "onOtaProgress", "(IIJJLjava/lang/String;)V");
        ctx->mid_send_phon_gatt = env->GetMethodID(cls, "onSendPhonGattBytes", "([B)Z");
        if (env->ExceptionCheck()) env->ExceptionClear();
        ctx->mid_send_phon_ota = env->GetMethodID(cls, "onSendPhonOtaBytes", "([B)Z");
        if (env->ExceptionCheck()) env->ExceptionClear();
        ctx->mid_req_phon_cached_read = env->GetMethodID(cls, "onRequestPhonCachedRead", "()V");
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(cls);
    }

    std::weak_ptr<JniSessionContext> weak_ctx = ctx;
    if (ctx->simulated) {
        ctx->sim_transport = std::make_shared<phon::SimulatedS40Transport>(ctx->model_id);
        ctx->sim_transport->set_battery_levels(88, 88, 88, 95);
        ctx->phon_client = std::make_unique<phon::PhonGattClient>(ctx->sim_transport);
        (void)ctx->phon_client->connect("sim-phon-s40");
    } else {
        phon::CallbackTransport::Hooks hooks;
        hooks.name = "AndroidPhonBleGatt";
        hooks.connect_fn = [weak_ctx](phon::TransportChannel ch, std::string_view, std::string_view) {
            if (auto locked = weak_ctx.lock()) {
                const auto idx = static_cast<uint8_t>(ch);
                if (idx < 5u) locked->ch_connected[idx].store(true, std::memory_order_release);
                return phon::Result<void>::success();
            }
            return phon::Result<void>::failure(phon::ErrorCode::NotConnected, "Session closed");
        };
        hooks.disconnect_fn = [weak_ctx](phon::TransportChannel ch) {
            if (auto locked = weak_ctx.lock()) {
                const auto idx = static_cast<uint8_t>(ch);
                if (idx < 5u) locked->ch_connected[idx].store(false, std::memory_order_release);
            }
        };
        hooks.is_connected_fn = [weak_ctx](phon::TransportChannel ch) {
            if (auto locked = weak_ctx.lock()) {
                const auto idx = static_cast<uint8_t>(ch);
                return idx < 5u && locked->ch_connected[idx].load(std::memory_order_acquire);
            }
            return false;
        };
        hooks.write_fn = [weak_ctx](phon::TransportChannel ch, std::span<const uint8_t> data) {
            auto locked = weak_ctx.lock();
            if (!locked) {
                return phon::Result<void>::failure(phon::ErrorCode::NotConnected, "Session closed");
            }
            if (ch == phon::TransportChannel::PhonOta) {
                if (!locked->emit_bytes_bool(locked->mid_send_phon_ota, data.data(), data.size())) {
                    return phon::Result<void>::failure(phon::ErrorCode::TransportError, "Phon OTA GATT write failed");
                }
                return phon::Result<void>::success();
            }
            if (ch == phon::TransportChannel::PhonGatt) {
                if (!locked->emit_bytes_bool(locked->mid_send_phon_gatt, data.data(), data.size())) {
                    return phon::Result<void>::failure(phon::ErrorCode::TransportError, "Phon GATT command write failed");
                }
                return phon::Result<void>::success();
            }
            return phon::Result<void>::failure(phon::ErrorCode::InvalidArgument, "Invalid Phon channel");
        };

        ctx->cb_transport = std::make_shared<phon::CallbackTransport>(std::move(hooks));
        ctx->phon_client = std::make_unique<phon::PhonGattClient>(ctx->cb_transport);
        if (!g_adapter_available.load(std::memory_order_acquire)) {
            ctx->phon_client->set_adapter_available(false);
        }
        ctx->phon_client->set_cached_read_fallback([weak_ctx]() {
            if (auto locked = weak_ctx.lock()) {
                locked->emit_void(locked->mid_req_phon_cached_read);
            }
        }, 450);
        (void)ctx->phon_client->connect(phon::kRedactedMacPlaceholder);
    }

    if (ctx->phon_client != nullptr) {
        ctx->phon_client->set_snapshot_callback([weak_ctx](const phon::PhonSessionSnapshot& snap) {
            auto locked = weak_ctx.lock();
            if (!locked) return;
            if (!locked->initial_sync_done.load(std::memory_order_acquire)) return;
            drain_phon_smart_anc_events(*locked);
            {
                std::lock_guard<std::mutex> lk(locked->phon_state_mutex);
                if (snap.has_device_state) {
                    locked->phon_state = snap.device_state;
                }
                if (snap.has_cue_config) {
                    locked->phon_cues = snap.cue_config;
                }
                if (snap.has_smart_anc_config) {
                    locked->phon_smart_anc_cfg = snap.smart_anc_config;
                }
                if (snap.has_smart_anc_telemetry) {
                    locked->phon_smart_anc_telem = snap.smart_anc_telemetry;
                }
                if (snap.has_peq_studio_state) {
                    locked->phon_factory_comp.store(
                        (snap.peq_studio_state.flags & phon::PhonPeqStudioFlags::FactoryCompEnabled) != 0u,
                        std::memory_order_release
                    );
                }
            }
            locked->emit_kv_state(serialize_phon_state_kv_from_snapshot(*locked, snap));
        });
    }

    return register_session(std::move(ctx));
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeFeedPhonGattBytes(
    JNIEnv* env,
    jclass,
    jlong handle,
    jbyteArray jchunk
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || ctx->cb_transport == nullptr) return PHON_ERR_INVALID_ARG;
    const std::vector<uint8_t> chunk = jbytearray_to_vec(env, jchunk);
    if (!chunk.empty()) {
        ctx->cb_transport->deliver_rx(phon::TransportChannel::PhonGatt, chunk);
    }
    return PHON_OK;
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeNegotiatePhonCapabilities(
    JNIEnv* env,
    jclass,
    jlong handle,
    jint fallback_model_id,
    jstring jcache_key,
    jboolean force_refresh
) {
    auto ctx = find_session(handle);
    const std::string cache_key = (jcache_key != nullptr) ? jstring_to_utf8(env, jcache_key) : "";
    const auto fallback_model = static_cast<phon::ModelId>(fallback_model_id);
    if (force_refresh != JNI_TRUE && !cache_key.empty()) {
        std::lock_guard<std::mutex> lk(g_phon_cap_cache_mutex);
        auto it = g_phon_cap_cache.find(cache_key);
        if (it != g_phon_cap_cache.end() && !it->second.synthesized_fallback) {
            if (ctx != nullptr) {
                std::lock_guard<std::mutex> slk(ctx->phon_state_mutex);
                ctx->phon_caps = it->second;
            }
            return env->NewStringUTF(serialize_phon_capabilities_kv(it->second).c_str());
        }
    }
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF(serialize_phon_capabilities_kv(
            phon::default_phon_capabilities(fallback_model)).c_str());
    }
    const auto res = ctx->phon_client->get_capabilities(3000, fallback_model, force_refresh == JNI_TRUE);
    const phon::PhonCapabilities resolved = res.ok()
        ? *res.value
        : phon::default_phon_capabilities(fallback_model);
    {
        std::lock_guard<std::mutex> slk(ctx->phon_state_mutex);
        ctx->phon_caps = resolved;
    }
    if (!cache_key.empty() && res.ok() && !resolved.synthesized_fallback) {
        std::lock_guard<std::mutex> lk(g_phon_cap_cache_mutex);
        g_phon_cap_cache[cache_key] = resolved;
    }
    return env->NewStringUTF(serialize_phon_capabilities_kv(resolved).c_str());
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonAudioMode(
    JNIEnv*,
    jclass,
    jlong handle,
    jint mode
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    const auto m = static_cast<phon::PhonAudioMode>(std::clamp(mode, 0, 3));
    const auto res = ctx->phon_client->set_audio_mode(m);
    if (res.ok()) {
        if (const auto st = ctx->phon_client->get_device_state(800); st.ok()) {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_state = *st.value;
        } else {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_state.audio_mode = m;
        }
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonCueConfig(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled,
    jint volume_percent,
    jint enabled_mask
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    phon::PhonCueConfig cfg{};
    cfg.enabled = (enabled == JNI_TRUE);
    cfg.volume_percent = static_cast<uint8_t>(std::clamp(volume_percent, 0, 100));
    cfg.enabled_mask = static_cast<uint32_t>(enabled_mask);
    const auto res = ctx->phon_client->set_cue_config(cfg);
    if (res.ok()) {
        std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
        ctx->phon_cues = *res.value;
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonFactoryComp(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    const bool en = (enabled == JNI_TRUE);
    const auto res = ctx->phon_client->set_factory_compensation(en);
    if (res.ok()) {
        bool fast_delta = false;
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            fast_delta = !ctx->phon_caps.has_value() ||
                ctx->phon_caps->has_feature(phon::PhonFeatureFlags::PeqStudioFastDelta);
        }
        if (fast_delta) {
            (void)ctx->phon_client->get_peq_studio_state(1500);
        }
        ctx->phon_factory_comp.store(en, std::memory_order_release);
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonSmartAncConfig(
    JNIEnv*,
    jclass,
    jlong handle,
    jint quiet_room_mode,
    jint manual_ff_q14,
    jint manual_fb_q14,
    jint quiet_min_fb_pct,
    jint wind_mode,
    jint wind_sens,
    jint hood_mode,
    jint hood_sens,
    jboolean anti_shock_en,
    jint anti_shock_sens,
    jboolean hum_en,
    jint hum_interval_ms,
    jint hum_max_boost_db_x10,
    jint hum_q_x10,
    jint trans_profile,
    jint trans_gain_q14,
    jboolean speak_to_chat_en,
    jint speak_sens,
    jint speak_hold_s,
    jint speak_duck_pct
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    phon::PhonSmartAncConfig cfg{};
    cfg.quiet_room_mode = static_cast<phon::PhonQuietRoomMode>(std::clamp(quiet_room_mode, 0, 4));
    cfg.manual_ff_q14 = static_cast<uint16_t>(std::clamp(manual_ff_q14, 0, 16384));
    cfg.manual_fb_q14 = static_cast<uint16_t>(std::clamp(manual_fb_q14, 0, 16384));
    cfg.quiet_min_fb_pct = static_cast<uint8_t>(std::clamp(quiet_min_fb_pct, 10, 100));
    cfg.wind_mode = static_cast<phon::PhonWindMode>(std::clamp(wind_mode, 0, 2));
    cfg.wind_sens = static_cast<uint8_t>(std::clamp(wind_sens, 0, 100));
    cfg.hood_mode = static_cast<phon::PhonHoodMode>(std::clamp(hood_mode, 0, 2));
    cfg.hood_sens = static_cast<uint8_t>(std::clamp(hood_sens, 0, 100));
    cfg.anti_shock_en = (anti_shock_en == JNI_TRUE);
    cfg.anti_shock_sens = static_cast<uint8_t>(std::clamp(anti_shock_sens, 0, 100));
    cfg.hum_en = (hum_en == JNI_TRUE);
    cfg.hum_interval_ms = static_cast<uint16_t>(std::clamp(hum_interval_ms, 40, 2000));
    cfg.hum_max_boost_db_x10 = static_cast<uint8_t>(std::clamp(hum_max_boost_db_x10, 10, 60));
    cfg.hum_q_x10 = static_cast<uint8_t>(std::clamp(hum_q_x10, 20, 100));
    cfg.trans_profile = static_cast<phon::PhonTransProfile>(std::clamp(trans_profile, 0, 2));
    cfg.trans_gain_q14 = static_cast<uint16_t>(std::clamp(trans_gain_q14, 0, 24576));
    cfg.speak_to_chat_en = (speak_to_chat_en == JNI_TRUE);
    cfg.speak_sens = static_cast<uint8_t>(std::clamp(speak_sens, 0, 100));
    cfg.speak_hold_s = static_cast<uint8_t>(std::clamp(speak_hold_s, 2, 20));
    cfg.speak_duck_pct = static_cast<uint8_t>(std::clamp(speak_duck_pct, 0, 90));

    const auto res = ctx->phon_client->set_smart_anc_config(cfg);
    if (res.ok()) {
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_smart_anc_cfg = *res.value;
            ctx->phon_state.wind_noise_cancel = (res.value->wind_mode != phon::PhonWindMode::Off);
        }
        if (auto tm = ctx->phon_client->get_smart_anc_telemetry(); tm.ok()) {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_smart_anc_telem = *tm.value;
        }
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeRefreshPhonSmartAncTelemetry(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    const auto res = ctx->phon_client->get_smart_anc_telemetry();
    if (res.ok()) {
        std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
        ctx->phon_smart_anc_telem = *res.value;
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeRunPhonFitCalibration(
    JNIEnv*,
    jclass,
    jlong handle,
    jint action,
    jboolean comp_enabled,
    jint max_boost_db_x10
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    const phon::PhonFitCalibCommand cmd{
        static_cast<phon::PhonFitCalibAction>(std::clamp(action, 0, 4)),
        comp_enabled == JNI_TRUE,
        static_cast<uint8_t>(std::clamp(max_boost_db_x10, 10, 60)),
        0,
    };
    const auto res = ctx->phon_client->run_fit_calibration(cmd);
    if (res.ok()) {
        {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_fit_calib = *res.value;
        }
        if (auto tm = ctx->phon_client->get_smart_anc_telemetry(); tm.ok()) {
            std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
            ctx->phon_smart_anc_telem = *tm.value;
        }
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeAuracastScanAndGetSources(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("");
    }
    if (const auto scan_res = ctx->phon_client->auracast_scan_start(); scan_res.ok()) {
        std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
        ctx->phon_state.auracast_state = scan_res.value->state;
        ctx->phon_state.broadcast_id = scan_res.value->broadcast_id;
    }
    const auto res = ctx->phon_client->auracast_get_sources();
    if (!res.ok()) return env->NewStringUTF("");
    std::ostringstream ss;
    for (const auto& src : *res.value) {
        ss << src.broadcast_id << "|"
           << static_cast<int>(src.rssi_dbm) << "|"
           << (src.encrypted ? 1 : 0) << "|"
           << sanitize_single_line(src.broadcast_name) << "\n";
    }
    return env->NewStringUTF(ss.str().c_str());
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeAuracastJoin(
    JNIEnv* env,
    jclass,
    jlong handle,
    jlong broadcast_id,
    jbyteArray jcode
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    std::optional<std::array<uint8_t, 16>> code;
    if (jcode != nullptr) {
        const auto vec = jbytearray_to_vec(env, jcode);
        if (vec.size() > 16u) {
            return PHON_ERR_INVALID_ARG;
        }
        if (!vec.empty()) {
            std::array<uint8_t, 16> arr{};
            std::copy_n(vec.data(), vec.size(), arr.data());
            code = arr;
        }
    }
    const auto res = ctx->phon_client->auracast_join(static_cast<uint32_t>(broadcast_id), code);
    if (res.ok()) {
        std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
        ctx->phon_state.auracast_state = res.value->state;
        ctx->phon_state.broadcast_id = res.value->broadcast_id;
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeAuracastStop(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) return PHON_ERR_INVALID_ARG;
    const auto res = ctx->phon_client->auracast_stop();
    if (res.ok()) {
        std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
        ctx->phon_state.auracast_state = res.value->state;
        ctx->phon_state.broadcast_id = res.value->broadcast_id;
    }
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jstring JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeValidatePhonOtaBuffer(
    JNIEnv* env,
    jclass,
    jstring jfilename,
    jbyteArray jbytes
) {
    const std::string fname = jstring_to_utf8(env, jfilename);
    const std::vector<uint8_t> bytes = jbytearray_to_vec(env, jbytes);
    const auto res = phon::verify_phonota_bytes(bytes);
    std::ostringstream ss;
    ss << "filename=" << sanitize_single_line(fname) << "\n";
    ss << "file_size=" << bytes.size() << "\n";
    ss << "valid=" << (res.ok() ? 1 : 0) << "\n";
    ss << "chip_name=JL708N\n";
    if (res.ok()) {
        ss << "chip_key=" << format_hex16(res.value->chip_key) << "\n";
        ss << "version=Phon\n";
        ss << "entry_count=1\n";
        ss << "header_crc_ok=1\ndir_crc_ok=1\nbank1_h1000_ok=1\nbank2_h1000_ok=1\npreserves_ancif=1\n";
        ss << "summary=Verified Phon image\n";
    } else {
        ss << "chip_key=0x0000\nversion=unknown\nentry_count=0\n";
        ss << "header_crc_ok=0\ndir_crc_ok=0\nbank1_h1000_ok=0\nbank2_h1000_ok=0\npreserves_ancif=0\n";
        ss << "summary=" << sanitize_single_line(res.error.message) << "\n";
    }
    return env->NewStringUTF(ss.str().c_str());
}

JNIEXPORT jint JNICALL
Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeStartPhonOta(
    JNIEnv* env,
    jclass,
    jlong handle,
    jbyteArray jbytes,
    jint max_att_write_limit
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr || jbytes == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    const std::vector<uint8_t> bytes = jbytearray_to_vec(env, jbytes);
    if (bytes.empty()) return PHON_ERR_INVALID_ARG;

    phon::PhonOtaOptions opts{};
    opts.max_att_write_limit = static_cast<uint16_t>(std::clamp<int>(max_att_write_limit, 20, 512));
    opts.prefer_ota_stream_channel = !ctx->simulated;

    std::weak_ptr<JniSessionContext> weak_ctx = ctx;
    const auto res = ctx->phon_client->run_ota(
        bytes,
        [weak_ctx](const phon::PhonOtaProgress& op) {
            if (auto locked = weak_ctx.lock()) {
                int ui_code = 0;
                switch (op.phase) {
                    case phon::PhonOtaPhase::Idle: ui_code = 0; break;
                    case phon::PhonOtaPhase::VerifyingImage: ui_code = 3; break;
                    case phon::PhonOtaPhase::Beginning:
                    case phon::PhonOtaPhase::PreparingOnDevice: ui_code = 4; break;
                    case phon::PhonOtaPhase::Transferring: ui_code = 5; break;
                    case phon::PhonOtaPhase::Finalizing:
                    case phon::PhonOtaPhase::VerifyingOnDevice: ui_code = 6; break;
                    case phon::PhonOtaPhase::Succeeded: ui_code = 8; break;
                    case phon::PhonOtaPhase::Failed: ui_code = 10; break;
                }
                const int permille = std::clamp(static_cast<int>(op.percent * 10.0f + 0.5f), 0, 1000);
                locked->emit_ota_progress(
                    ui_code, permille,
                    static_cast<jlong>(op.bytes_transferred),
                    static_cast<jlong>(op.total_bytes),
                    op.message);
            }
        },
        opts);
    if (!res.ok()) {
        ctx->emit_ota_progress(10, 0, 0, static_cast<jlong>(bytes.size()), res.error.message);
        return static_cast<jint>(res.error.code);
    }
    if (auto st = ctx->phon_client->get_device_state(); st.ok()) {
        std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
        ctx->phon_state = *st.value;
    }
    return PHON_OK;
}

JNIEXPORT void JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeCachePhonQuickEq(
    JNIEnv* env,
    jclass,
    jlong handle,
    jint preset_wire_mode,
    jintArray jcustom_gains
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon) return;
    std::array<jint, PHON_EQ_BAND_COUNT> gains{};
    bool has_gains = false;
    if (jcustom_gains != nullptr && env->GetArrayLength(jcustom_gains) >= PHON_EQ_BAND_COUNT) {
        env->GetIntArrayRegion(jcustom_gains, 0, PHON_EQ_BAND_COUNT, gains.data());
        has_gains = true;
    }
    std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
    ctx->phon_eq_preset = preset_wire_mode;
    if (has_gains) {
        for (size_t i = 0; i < PHON_EQ_BAND_COUNT; ++i) {
            ctx->phon_custom_gains[i] = std::clamp<int>(gains[i], -12, 12);
        }
    }
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeApplyPhonProPeq(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloat preamp_db,
    jboolean global_bypass,
    jboolean auto_preamp,
    jint solo_mode,
    jint solo_slot,
    jintArray jtypes,
    jfloatArray jfreqs,
    jfloatArray jqs,
    jfloatArray jgains,
    jbooleanArray jenabled
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    const jsize count = (jtypes != nullptr) ? env->GetArrayLength(jtypes) : 0;
    if (count > 0 && (jfreqs == nullptr || jqs == nullptr || jgains == nullptr || jenabled == nullptr ||
                      env->GetArrayLength(jfreqs) != count ||
                      env->GetArrayLength(jqs) != count ||
                      env->GetArrayLength(jgains) != count ||
                      env->GetArrayLength(jenabled) != count)) {
        return PHON_ERR_INVALID_ARG;
    }

    std::vector<phon::PhonPeqBand> raw_bands;
    raw_bands.reserve(static_cast<size_t>(count));
    if (count > 0) {
        std::vector<jint> types(static_cast<size_t>(count));
        std::vector<jfloat> freqs(static_cast<size_t>(count));
        std::vector<jfloat> qs(static_cast<size_t>(count));
        std::vector<jfloat> gains(static_cast<size_t>(count));
        std::vector<jboolean> en(static_cast<size_t>(count));
        env->GetIntArrayRegion(jtypes, 0, count, types.data());
        env->GetFloatArrayRegion(jfreqs, 0, count, freqs.data());
        env->GetFloatArrayRegion(jqs, 0, count, qs.data());
        env->GetFloatArrayRegion(jgains, 0, count, gains.data());
        env->GetBooleanArrayRegion(jenabled, 0, count, en.data());
        for (jsize i = 0; i < count; ++i) {
            phon::PhonPeqBand b{};
            b.index = static_cast<uint8_t>(i);
            b.channel_mask = 3;
            b.enabled = (en[static_cast<size_t>(i)] != JNI_FALSE);
            const int raw_type = types[static_cast<size_t>(i)];
            const int wire_type = std::clamp<int>(raw_type & 0x0F, 0, 7);
            const int raw_layer = (raw_type >> 4) & 0x03;
            b.type = static_cast<phon::PhonFilterType>(wire_type);
            b.layer = static_cast<uint8_t>((raw_layer >= 1 && raw_layer <= 3) ? raw_layer : 1);
            b.frequency_hz = std::clamp<float>(freqs[static_cast<size_t>(i)], 20.0f, 20000.0f);
            b.q = std::clamp<float>(qs[static_cast<size_t>(i)], 0.1f, 24.0f);
            b.gain_db = std::clamp<float>(gains[static_cast<size_t>(i)], -15.0f, 15.0f);
            raw_bands.push_back(b);
        }
    }

    const bool factory_comp = ctx->phon_factory_comp.load(std::memory_order_acquire);
    const uint8_t hw_limit = factory_comp ? 54u : 64u;
    auto hw_bands = phon::fit_peq_bands_to_limit(raw_bands, hw_limit);
    for (size_t i = 0; i < hw_bands.size(); ++i) {
        hw_bands[i].index = static_cast<uint8_t>(i);
    }

    const float pre = (global_bypass != JNI_FALSE)
        ? 0.0f
        : std::clamp<float>(preamp_db, phon::kPeqMinPreampDb, phon::kPeqMaxPreampDb);
    bool fast_delta = true;
    {
        std::lock_guard<std::mutex> lk(ctx->phon_state_mutex);
        if (ctx->phon_caps.has_value()) {
            fast_delta = ctx->phon_caps->has_feature(phon::PhonFeatureFlags::PeqStudioFastDelta);
        }
    }
    if (fast_delta) {
        phon::PhonPeqDeltaRequest req{};
        uint8_t flags = static_cast<uint8_t>(phon::PhonPeqStudioFlags::ReplaceAll);
        if (global_bypass != JNI_FALSE) {
            flags |= phon::PhonPeqStudioFlags::GlobalBypass;
        }
        if (auto_preamp != JNI_FALSE) {
            // Firmware computes Auto-Preamp from active bands; omit ApplyPreamp so manual preamp is not double-counted.
            flags |= phon::PhonPeqStudioFlags::AutoPreamp;
            req.preamp_left_db = 0.0f;
            req.preamp_right_db = 0.0f;
        } else {
            flags |= phon::PhonPeqStudioFlags::ApplyPreamp;
            req.preamp_left_db = pre;
            req.preamp_right_db = pre;
        }
        req.flags = flags;
        const int clamped_solo_mode = std::clamp<int>(solo_mode, 0, 2);
        const int clamped_solo_slot = std::clamp<int>(solo_slot, 0, 63);
        if (clamped_solo_mode != 0 && static_cast<size_t>(clamped_solo_slot) < hw_bands.size()) {
            req.solo_mode = static_cast<phon::PhonPeqSoloMode>(clamped_solo_mode);
            req.solo_slot = static_cast<uint8_t>(clamped_solo_slot);
        } else {
            req.solo_mode = phon::PhonPeqSoloMode::Off;
            req.solo_slot = 0u;
        }
        req.bands = std::move(hw_bands);
        ctx->phon_client->submit_peq_delta_conflated(std::move(req));
        return PHON_OK;
    }

    // Legacy 0x10..0x12 fallback when PeqStudioFastDelta is unavailable
    std::vector<phon::PhonPeqBand> legacy_bands = hw_bands;
    if (global_bypass != JNI_FALSE) {
        for (auto& b : legacy_bands) { b.enabled = false; }
    } else if (solo_mode != 0 && solo_slot >= 0 && static_cast<size_t>(solo_slot) < legacy_bands.size()) {
        for (size_t i = 0; i < legacy_bands.size(); ++i) {
            if (static_cast<int>(i) != solo_slot) legacy_bands[i].enabled = false;
        }
    }
    std::vector<phon::PhonPeqBand> clear_bands;
    if (legacy_bands.size() < hw_limit) {
        clear_bands.reserve(static_cast<size_t>(hw_limit) - legacy_bands.size());
        for (size_t idx = legacy_bands.size(); idx < hw_limit; ++idx) {
            phon::PhonPeqBand off{};
            off.index = static_cast<uint8_t>(idx);
            off.channel_mask = 3;
            off.enabled = false;
            off.type = phon::PhonFilterType::Peaking;
            off.frequency_hz = 1000.0f;
            off.q = 1.0f;
            off.gain_db = 0.0f;
            clear_bands.push_back(off);
        }
    }
    if (auto pr = ctx->phon_client->set_peq_preamp(pre, pre); !pr.ok()) {
        return static_cast<jint>(pr.error.code);
    }
    auto send_chunks = [&](const std::vector<phon::PhonPeqBand>& list) -> jint {
        constexpr size_t kChunk = 8;
        for (size_t off = 0; off < list.size(); off += kChunk) {
            const size_t len = std::min(kChunk, list.size() - off);
            if (auto br = ctx->phon_client->set_peq_bands(
                    std::span<const phon::PhonPeqBand>(list.data() + off, len));
                !br.ok()) {
                return static_cast<jint>(br.error.code);
            }
        }
        return PHON_OK;
    };
    if (const jint rc = send_chunks(legacy_bands); rc != PHON_OK) {
        return rc;
    }
    if (!clear_bands.empty()) {
        if (const jint rc = send_chunks(clear_bands); rc != PHON_OK) {
            return rc;
        }
    }
    if (auto cr = ctx->phon_client->commit_peq(); !cr.ok()) {
        return static_cast<jint>(cr.error.code);
    }
    return PHON_OK;
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeReadPhonCrashDumpReport(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("");
    }
    auto res = ctx->phon_client->read_crash_dump(2000);
    if (!res.ok() || !res.value->present) {
        return env->NewStringUTF("");
    }
    const std::string report = phon::format_crash_dump_report(*res.value, false);
    return new_jstring_utf8(env, report);
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSwitchPhonBank(
    JNIEnv*,
    jclass,
    jlong handle,
    jint target_bank
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    const auto res = ctx->phon_client->switch_bank(static_cast<uint8_t>(target_bank));
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeRebootPhonMaskromDfu(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    const auto res = ctx->phon_client->reboot_maskrom_dfu();
    return static_cast<jint>(res.error.code);
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeReadPhonDeviceLogs(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return new_jstring_utf8(env, "ok=0\nerror=Not connected\n");
    }
    const auto res = ctx->phon_client->read_device_logs(4000);
    if (!res.ok()) {
        std::ostringstream ss;
        ss << "ok=0\nerror="
           << sanitize_single_line(res.error.message.empty() ? "Failed to read device logs" : res.error.message)
           << "\n";
        return new_jstring_utf8(env, ss.str());
    }
    std::ostringstream ss;
    ss << "ok=1\nlogs=" << escape_kv_multiline(*res.value) << "\n";
    return new_jstring_utf8(env, ss.str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeReadAllPhonCrashDumps(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return new_jstring_utf8(env, "ok=0\nerror=Not connected\n");
    }
    const auto res = ctx->phon_client->read_all_crash_dumps(4000);
    if (!res.ok()) {
        std::ostringstream ss;
        ss << "ok=0\nerror="
           << sanitize_single_line(res.error.message.empty() ? "Failed to read crash dumps" : res.error.message)
           << "\n";
        return new_jstring_utf8(env, ss.str());
    }
    const auto& slots = *res.value;
    std::ostringstream ss;
    ss.imbue(std::locale::classic());
    ss << "ok=1\ncount=" << slots.size() << "\n";
    for (size_t i = 0; i < slots.size(); ++i) {
        const auto& s = slots[i];
        ss << "slot." << i << ".index=" << static_cast<unsigned>(s.slot_index) << "\n";
        ss << "slot." << i << ".bank=" << static_cast<unsigned>(s.bank) << "\n";
        ss << "slot." << i << ".uptime_ms=" << static_cast<unsigned long>(s.uptime_ms) << "\n";
        ss << "slot." << i << ".crc16=" << format_hex16(s.crc16) << "\n";
        ss << "slot." << i << ".crc_valid=" << (s.crc_valid ? 1 : 0) << "\n";
        ss << "slot." << i << ".reason=" << sanitize_single_line(s.reason) << "\n";
        ss << "slot." << i << ".log_tail=" << escape_kv_multiline(s.log_tail) << "\n";
        ss << "slot." << i << ".formatted=" << escape_kv_multiline(s.formatted) << "\n";
    }
    return new_jstring_utf8(env, ss.str());
}

static jstring parse_autoeq_preset_jni(JNIEnv* env, jstring jtext, jint max_sections) {
    if (jtext == nullptr) {
        return env->NewStringUTF("");
    }
    const char* raw = env->GetStringUTFChars(jtext, nullptr);
    const std::string text = raw ? raw : "";
    if (raw != nullptr) {
        env->ReleaseStringUTFChars(jtext, raw);
    }
    const uint8_t lim = static_cast<uint8_t>(std::clamp<int>(max_sections, 1, 64));
    const auto parsed = phon::parse_autoeq_preset(text, lim);
    if (!parsed.ok()) {
        return env->NewStringUTF("");
    }
    const auto fitted = phon::fit_peq_bands_to_limit(parsed.value->bands, lim);
    std::ostringstream oss;
    oss << "name=" << parsed.value->name << "\n"
        << "preamp=" << parsed.value->preamp_db << "\n"
        << "count=" << fitted.size() << "\n";
    for (const auto& b : fitted) {
        oss << "band=" << static_cast<int>(b.type) << ","
            << b.frequency_hz << "," << b.q << "," << b.gain_db << "," << (b.enabled ? 1 : 0) << "\n";
    }
    return new_jstring_utf8(env, oss.str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeParseAutoEq(
    JNIEnv* env,
    jclass,
    jstring jtext,
    jint max_sections
) {
    return parse_autoeq_preset_jni(env, jtext, max_sections);
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeParseAutoEqPreset(
    JNIEnv* env,
    jclass,
    jstring jtext,
    jint max_bands
) {
    return parse_autoeq_preset_jni(env, jtext, max_bands);
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSavePhonProPeqToFlash(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    const auto res = ctx->phon_client->save_peq_studio_to_flash();
    return res.ok() ? PHON_OK : static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeRevertPhonProPeq(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    const auto res = ctx->phon_client->revert_peq_studio();
    return res.ok() ? PHON_OK : static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonPsychoacoustics(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean loud_en,
    jint ref_spl_db,
    jint loud_strength_pct,
    jint bs2b_preset,
    jint ms_width_pct,
    jboolean tube_en,
    jint tube_drive_pct,
    jboolean pbass_en,
    jint pbass_blend_pct,
    jint pbass_cutoff_hz
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    phon::PsychoacousticsConfig cfg = phon::default_psychoacoustics_config();
    cfg.loudness.enabled = (loud_en != JNI_FALSE);
    cfg.loudness.reference_spl_db = static_cast<uint8_t>(std::clamp<int>(ref_spl_db, 60, 95));
    cfg.loudness.listening_volume_pct = 0xFFu; // Follow live A2DP volume step on S40
    cfg.loudness.strength = static_cast<float>(std::clamp<int>(loud_strength_pct, 0, 100)) / 100.0f;
    cfg.loudness.auto_headroom = true;
    const auto preset_enum = static_cast<phon::Bs2bPreset>(std::clamp<int>(bs2b_preset, 0, 4));
    phon::apply_bs2b_preset(cfg.spatial, preset_enum);
    cfg.spatial.mid_side_enabled = (preset_enum != phon::Bs2bPreset::Off) || (ms_width_pct != 100);
    cfg.spatial.stereo_width = static_cast<float>(std::clamp<int>(ms_width_pct, 50, 150)) / 100.0f;
    cfg.spatial.clip_protect = true;
    cfg.harmonics.tube_warmth_enabled = (tube_en != JNI_FALSE);
    cfg.harmonics.tube_drive = static_cast<float>(std::clamp<int>(tube_drive_pct, 0, 100)) / 100.0f;
    cfg.harmonics.psycho_bass_enabled = (pbass_en != JNI_FALSE);
    cfg.harmonics.psycho_bass_blend = static_cast<float>(std::clamp<int>(pbass_blend_pct, 0, 100)) / 100.0f;
    cfg.harmonics.psycho_bass_cutoff_hz = static_cast<uint16_t>(std::clamp<int>(pbass_cutoff_hz, 40, 160));
    if (auto v = phon::validate_psychoacoustics_config(cfg); !v.ok()) {
        return static_cast<jint>(v.error.code);
    }
    ctx->phon_client->set_psychoacoustics_config_optimistic(cfg);
    return PHON_OK;
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonConvolverParams(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean enabled,
    jint wet_pct,
    jint gain_db_x10
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    int preset_id = -1;
    int clean_wet = wet_pct;
    if (wet_pct >= 1000 && wet_pct <= 3100) {
        preset_id = (wet_pct / 1000) - 1;
        clean_wet = wet_pct % 1000;
    }
    const bool en = (enabled != JNI_FALSE) || (preset_id >= 0);
    const uint8_t safe_wet = static_cast<uint8_t>(std::clamp<int>(clean_wet, 0, 100));
    const int8_t safe_gain = static_cast<int8_t>(std::clamp<int>(gain_db_x10, -120, 60));

    if (preset_id >= 0 && preset_id <= 2) {
        if (ctx->simulated) {
            const auto wav = synthesize_simulated_preset_wav(static_cast<uint8_t>(preset_id));
            (void)ctx->phon_client->upload_convolver_wav(wav, phon::kConvolverMaxTaps, 2000);
        } else {
            const auto pr = ctx->phon_client->load_convolver_builtin_preset(
                static_cast<uint8_t>(preset_id), 2000);
            if (!pr.ok()) {
                return static_cast<jint>(pr.error.code);
            }
        }
        const auto res = ctx->phon_client->set_convolver_params(true, safe_wet, safe_gain, 2500);
        return res.ok() ? PHON_OK : static_cast<jint>(res.error.code);
    }

    const auto snap = ctx->phon_client->snapshot();
    if (en && (!snap.has_convolver_status || snap.convolver_status.loaded_taps == 0u)) {
        if (ctx->simulated) {
            const auto wav = synthesize_simulated_preset_wav(0u);
            (void)ctx->phon_client->upload_convolver_wav(wav, phon::kConvolverMaxTaps, 2000);
        }
        const auto res = ctx->phon_client->set_convolver_params(true, safe_wet, safe_gain, 2500);
        return res.ok() ? PHON_OK : static_cast<jint>(res.error.code);
    }

    ctx->phon_client->set_convolver_params_optimistic(en, safe_wet, safe_gain);
    return PHON_OK;
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeUploadPhonConvolverWav(
    JNIEnv* env,
    jclass,
    jlong handle,
    jbyteArray jwav
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr || jwav == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const std::vector<uint8_t> bytes = jbytearray_to_vec(env, jwav);
    const auto res = ctx->phon_client->upload_convolver_wav(bytes, phon::kConvolverMaxTaps);
    if (!res.ok()) {
        std::ostringstream oss;
        oss << "ok=0\nerror=" << res.error.message << "\n";
        return env->NewStringUTF(oss.str().c_str());
    }
    const auto& st = *res.value;
    std::ostringstream oss;
    oss << "ok=1\n"
        << "enabled=" << (st.enabled ? 1 : 0) << "\n"
        << "channels=" << static_cast<int>(st.channels) << "\n"
        << "wet_pct=" << static_cast<int>(st.wet_pct) << "\n"
        << "gain_db_x10=" << static_cast<int>(st.gain_db_x10) << "\n"
        << "loaded_taps=" << st.loaded_taps << "\n"
        << "max_taps=" << st.max_taps << "\n"
        << "sr_hz=" << st.sample_rate_hz << "\n";
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeClearPhonConvolverIr(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    const auto res = ctx->phon_client->clear_convolver_ir();
    return res.ok() ? PHON_OK : static_cast<jint>(res.error.code);
}

JNIEXPORT jint JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonPeripherals(
    JNIEnv*,
    jclass,
    jlong handle,
    jboolean touch_en,
    jboolean palm_trans_en,
    jboolean tap_en,
    jboolean palm_duck_media,
    jint palm_hold_ms,
    jint palm_duck_pct,
    jint led_mode,
    jint led_brightness_pct,
    jboolean led_red_en,
    jboolean led_white_en,
    jboolean imu_wear_en,
    jboolean imu_wear_pause,
    jboolean imu_wear_anc,
    jboolean imu_head_shake_gate,
    jint auto_off_minutes
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return PHON_ERR_INVALID_ARG;
    }
    phon::PhonPeripheralConfig pc{};
    const auto cur_snap = ctx->phon_client->snapshot();
    if (cur_snap.has_peripheral_config) {
        pc = cur_snap.peripheral_config;
    }
    pc.touch_flags =
        ((touch_en != JNI_FALSE) ? phon::PhonTouchFlags::TouchEnabled : 0u) |
        ((palm_trans_en != JNI_FALSE) ? phon::PhonTouchFlags::PalmTransparency : 0u) |
        ((tap_en != JNI_FALSE) ? phon::PhonTouchFlags::TouchTapEnabled : 0u) |
        ((palm_duck_media != JNI_FALSE) ? phon::PhonTouchFlags::PalmDuckMedia : 0u);
    pc.palm_hold_ms_x10 = static_cast<uint8_t>(std::clamp<int>(palm_hold_ms / 10, 10, 200));
    pc.palm_duck_pct = static_cast<uint8_t>(std::clamp<int>(palm_duck_pct, 0, 100));
    pc.led_mode = static_cast<phon::PhonLedMode>(std::clamp<int>(led_mode, 0, 3));
    uint8_t safe_brightness = static_cast<uint8_t>(std::clamp<int>(led_brightness_pct, 0, 100));
    if (pc.led_mode != phon::PhonLedMode::OffSilent && safe_brightness == 0u) {
        safe_brightness = 100u;
    }
    pc.led_brightness_pct = safe_brightness;
    uint8_t color_mask =
        ((led_red_en != JNI_FALSE) ? phon::PhonLedColorMask::Red : 0u) |
        ((led_white_en != JNI_FALSE) ? phon::PhonLedColorMask::White : 0u);
    if (pc.led_mode != phon::PhonLedMode::OffSilent && color_mask == 0u) {
        color_mask = phon::PhonLedColorMask::Red | phon::PhonLedColorMask::White;
    }
    pc.led_color_mask = color_mask;
    pc.imu_flags =
        ((imu_wear_en != JNI_FALSE) ? phon::PhonImuFlags::WearDetectEnabled : 0u) |
        ((imu_wear_pause != JNI_FALSE) ? phon::PhonImuFlags::WearAutoPause : 0u) |
        ((imu_wear_anc != JNI_FALSE) ? phon::PhonImuFlags::WearAutoAnc : 0u) |
        ((imu_head_shake_gate != JNI_FALSE) ? phon::PhonImuFlags::HeadShakeSpeakGate : 0u);
    pc.auto_off_minutes = static_cast<uint8_t>(std::clamp<int>(auto_off_minutes, 0, 240));
    ctx->phon_client->set_peripheral_config_optimistic(pc);
    return PHON_OK;
}

} // extern "C"

namespace {

std::string serialize_multipoint_kv(const phon::PhonMultipointState& st) {
    std::ostringstream oss;
    oss << "ok=1\n"
        << "enabled=" << (st.enabled ? 1 : 0) << "\n"
        << "policy=" << static_cast<int>(st.policy) << "\n"
        << "active_slot=" << static_cast<int>(st.active_slot) << "\n"
        << "host_count=" << st.hosts.size() << "\n";
    for (size_t i = 0; i < st.hosts.size(); ++i) {
        const auto& h = st.hosts[i];
        std::string safe_name = h.name;
        for (char& ch : safe_name) {
            if (ch == '\n' || ch == '\r' || ch == '|') ch = ' ';
        }
        oss << "host_" << i << "="
            << static_cast<int>(h.flags) << "|"
            << static_cast<int>(h.rssi_dbm) << "|"
            << safe_name << "\n";
    }
    return oss.str();
}

std::string serialize_pairing_proto_kv(const phon::PhonPairingProtoConfig& cfg) {
    char mid[8];
    std::snprintf(mid, sizeof(mid), "%02X%02X%02X",
                  cfg.fast_pair_model_id[0], cfg.fast_pair_model_id[1], cfg.fast_pair_model_id[2]);
    std::string safe_name = cfg.swift_pair_name;
    for (char& ch : safe_name) {
        if (ch == '\n' || ch == '\r') ch = ' ';
    }
    std::ostringstream oss;
    oss << "ok=1\n"
        << "fp_en=" << (cfg.fast_pair_enabled ? 1 : 0) << "\n"
        << "sp_en=" << (cfg.swift_pair_enabled ? 1 : 0) << "\n"
        << "fp_key=" << (cfg.fast_pair_key_loaded ? 1 : 0) << "\n"
        << "fp_disc=" << (cfg.fast_pair_discoverable_only ? 1 : 0) << "\n"
        << "fp_mid=" << mid << "\n"
        << "fp_tx=" << static_cast<int>(cfg.fast_pair_tx_power_dbm) << "\n"
        << "sp_int=" << cfg.swift_pair_interval_ms << "\n"
        << "sp_name=" << safe_name << "\n";
    return oss.str();
}

std::string serialize_find_my_kv(const phon::PhonFindMyState& st) {
    std::ostringstream oss;
    oss << "ok=1\n"
        << "siren=" << (st.siren_active ? 1 : 0) << "\n"
        << "siren_vol=" << static_cast<int>(st.siren_volume_pct) << "\n"
        << "siren_rem=" << st.siren_remaining_s << "\n"
        << "apple_en=" << (st.apple_haystack_enabled ? 1 : 0) << "\n"
        << "google_en=" << (st.google_fmdn_enabled ? 1 : 0) << "\n"
        << "wake_en=" << (st.periodic_wake_enabled ? 1 : 0) << "\n"
        << "apple_key=" << (st.apple_key_loaded ? 1 : 0) << "\n"
        << "google_key=" << (st.google_key_loaded ? 1 : 0) << "\n"
        << "wake_s=" << st.wake_interval_s << "\n"
        << "burst_s=" << static_cast<int>(st.burst_duration_s) << "\n"
        << "tx_dbm=" << static_cast<int>(st.beacon_tx_power_dbm) << "\n"
        << "rot_min=" << static_cast<int>(st.key_rotation_min) << "\n";
    return oss.str();
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeGetPhonMultipointState(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto res = ctx->phon_client->get_multipoint_state(2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return new_jstring_utf8(env, serialize_multipoint_kv(*res.value));
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonMultipointConfig(
    JNIEnv* env,
    jclass,
    jlong handle,
    jboolean enabled,
    jint policy
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto pol = static_cast<phon::PhonMultipointPolicy>(std::clamp<int>(policy, 0, 2));
    const auto res = ctx->phon_client->set_multipoint_config(enabled != JNI_FALSE, pol, 2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return new_jstring_utf8(env, serialize_multipoint_kv(*res.value));
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSwitchPhonMultipointActive(
    JNIEnv* env,
    jclass,
    jlong handle,
    jint slot_index
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto res = ctx->phon_client->switch_multipoint_active_host(
        static_cast<uint8_t>(std::clamp<int>(slot_index, 0, 1)), 2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return new_jstring_utf8(env, serialize_multipoint_kv(*res.value));
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeDisconnectPhonMultipointHost(
    JNIEnv* env,
    jclass,
    jlong handle,
    jint slot_index
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto res = ctx->phon_client->disconnect_multipoint_host(
        static_cast<uint8_t>(std::clamp<int>(slot_index, 0, 1)), 2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return new_jstring_utf8(env, serialize_multipoint_kv(*res.value));
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeGetPhonPairingProto(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto res = ctx->phon_client->get_pairing_proto_config(2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return env->NewStringUTF(serialize_pairing_proto_kv(*res.value).c_str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonPairingProto(
    JNIEnv* env,
    jclass,
    jlong handle,
    jboolean fp_en,
    jboolean sp_en,
    jboolean fp_disc_only,
    jint fp_mid0,
    jint fp_mid1,
    jint fp_mid2,
    jint fp_tx_dbm,
    jint sp_interval_ms,
    jstring jsp_name
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    phon::PhonPairingProtoConfig cfg{};
    cfg.fast_pair_enabled = (fp_en != JNI_FALSE);
    cfg.swift_pair_enabled = (sp_en != JNI_FALSE);
    cfg.fast_pair_discoverable_only = (fp_disc_only != JNI_FALSE);
    cfg.fast_pair_model_id = {
        static_cast<uint8_t>(fp_mid0 & 0xFF),
        static_cast<uint8_t>(fp_mid1 & 0xFF),
        static_cast<uint8_t>(fp_mid2 & 0xFF),
    };
    cfg.fast_pair_tx_power_dbm = static_cast<int8_t>(std::clamp<int>(fp_tx_dbm, -100, 20));
    cfg.swift_pair_interval_ms = static_cast<uint16_t>(std::clamp<int>(sp_interval_ms, 100, 2000));
    cfg.swift_pair_icon = phon::PhonSwiftPairIcon::Headphones;
    if (jsp_name != nullptr) {
        const char* raw = env->GetStringUTFChars(jsp_name, nullptr);
        if (raw != nullptr) {
            cfg.swift_pair_name = std::string(raw).substr(0, 32);
            env->ReleaseStringUTFChars(jsp_name, raw);
        }
    }
    const auto res = ctx->phon_client->set_pairing_proto_config(cfg, 2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return env->NewStringUTF(serialize_pairing_proto_kv(*res.value).c_str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonFastPairKey(
    JNIEnv* env,
    jclass,
    jlong handle,
    jbyteArray jkey32
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    std::array<uint8_t, 32> key{};
    if (jkey32 != nullptr) {
        const auto vec = jbytearray_to_vec(env, jkey32);
        if (vec.size() == 32u) {
            std::copy_n(vec.begin(), 32u, key.begin());
        } else if (!vec.empty()) {
            return env->NewStringUTF("ok=0\n");
        }
    }
    const auto res = ctx->phon_client->set_fast_pair_anti_spoofing_key(key, 2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return env->NewStringUTF(serialize_pairing_proto_kv(*res.value).c_str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeGetPhonFindMyState(
    JNIEnv* env,
    jclass,
    jlong handle
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto res = ctx->phon_client->get_find_my_state(2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return env->NewStringUTF(serialize_find_my_kv(*res.value).c_str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonFindMySiren(
    JNIEnv* env,
    jclass,
    jlong handle,
    jboolean active,
    jint volume_pct,
    jint timeout_s
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto res = ctx->phon_client->set_find_my_siren(
        active != JNI_FALSE,
        static_cast<uint8_t>(std::clamp<int>(volume_pct, 10, 100)),
        static_cast<uint8_t>(std::clamp<int>(timeout_s, 0, 255)),
        2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return env->NewStringUTF(serialize_find_my_kv(*res.value).c_str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonFindMyBeaconConfig(
    JNIEnv* env,
    jclass,
    jlong handle,
    jboolean apple_en,
    jboolean google_en,
    jboolean periodic_wake_en,
    jint wake_interval_s,
    jint burst_duration_s,
    jint tx_power_dbm,
    jint key_rotation_min
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    phon::PhonFindMyBeaconConfig cfg{};
    cfg.apple_haystack_enabled = (apple_en != JNI_FALSE);
    cfg.google_fmdn_enabled = (google_en != JNI_FALSE);
    cfg.periodic_wake_enabled = (periodic_wake_en != JNI_FALSE);
    cfg.wake_interval_s = static_cast<uint16_t>(std::clamp<int>(wake_interval_s, 30, 3600));
    cfg.burst_duration_s = static_cast<uint8_t>(std::clamp<int>(burst_duration_s, 1, 15));
    cfg.beacon_tx_power_dbm = static_cast<int8_t>(std::clamp<int>(tx_power_dbm, -40, 8));
    cfg.key_rotation_min = static_cast<uint8_t>(key_rotation_min == 0 ? 0 : std::clamp<int>(key_rotation_min, 15, 240));
    const auto res = ctx->phon_client->set_find_my_beacon_config(cfg, 2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return env->NewStringUTF(serialize_find_my_kv(*res.value).c_str());
}

JNIEXPORT jstring JNICALL Java_org_openhaylou_android_core_OpenHaylouNativeBridge_nativeSetPhonFindMyBeaconKey(
    JNIEnv* env,
    jclass,
    jlong handle,
    jint network,
    jbyteArray jkey
) {
    auto ctx = find_session(handle);
    if (ctx == nullptr || !ctx->is_phon || ctx->phon_client == nullptr) {
        return env->NewStringUTF("ok=0\n");
    }
    const auto net = (network == 1)
        ? phon::PhonFindMyNetwork::GoogleFmdn
        : phon::PhonFindMyNetwork::AppleHaystack;
    std::vector<uint8_t> key_vec;
    if (jkey != nullptr) {
        key_vec = jbytearray_to_vec(env, jkey);
    }
    const auto res = ctx->phon_client->set_find_my_beacon_key(net, key_vec, 2500);
    if (!res.ok()) {
        return env->NewStringUTF("ok=0\n");
    }
    return env->NewStringUTF(serialize_find_my_kv(*res.value).c_str());
}

} // extern "C"
