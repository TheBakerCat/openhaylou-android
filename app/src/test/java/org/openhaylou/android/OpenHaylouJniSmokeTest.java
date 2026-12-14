/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android;

import org.openhaylou.android.core.OpenHaylouNativeBridge;
import org.openhaylou.android.core.OpenHaylouNativeCallbacks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * End-to-end JVM + JNI + C++ `libphon` universal multi-device & concurrency smoke test.
 */
public final class OpenHaylouJniSmokeTest {

    private static final byte[] DEFAULT_JIELI_LINK_KEY = new byte[] {
        0x06, 0x77, 0x5F, (byte) 0x87, (byte) 0x91, (byte) 0x8D, (byte) 0xD4, 0x23,
        0x00, 0x5D, (byte) 0xF1, (byte) 0xD8, (byte) 0xCF, 0x0C, 0x14, 0x2B
    };

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("JNI smoke check failed: " + msg);
        }
    }

    private static final int[] EXP45 = new int[256];
    private static final int[] LOG45 = new int[256];

    static {
        int val = 1;
        for (int i = 0; i < 256; i++) {
            int byteVal = val & 0xFF;
            EXP45[i] = byteVal;
            val = (val * 45) % 257;
        }
        for (int i = 0; i < 256; i++) {
            LOG45[EXP45[i]] = i;
        }
    }

    private static int[][] saferKeyExpand(byte[] key16) {
        int[][] k = new int[17][16];
        int[] ring = new int[17];
        int parity = 0;
        for (int i = 0; i < 16; i++) {
            int b = key16[i] & 0xFF;
            k[0][i] = b;
            ring[i] = b;
            parity ^= b;
        }
        ring[16] = parity;
        for (int p = 2; p <= 17; p++) {
            for (int j = 0; j < 17; j++) {
                ring[j] = ((ring[j] << 3) | (ring[j] >>> 5)) & 0xFF;
            }
            for (int i = 0; i < 16; i++) {
                int bias = EXP45[EXP45[(17 * p + i + 1) & 0xFF]];
                k[p - 1][i] = (ring[(p - 1 + i) % 17] + bias) & 0xFF;
            }
        }
        return k;
    }

    private static byte[] saferBlock(byte[] in16, int[][] k, int mode) {
        final int mask = 0x9999;
        int[] x = new int[16];
        for (int i = 0; i < 16; i++) {
            x[i] = in16[i] & 0xFF;
        }
        final int[] perm = new int[] { 8, 11, 12, 15, 2, 1, 6, 5, 10, 9, 14, 13, 0, 7, 4, 3 };
        for (int r = 0; r < 8; r++) {
            if (mode != 0 && r == 2) {
                for (int i = 0; i < 16; i++) {
                    int inB = in16[i] & 0xFF;
                    x[i] = (((1 << i) & mask) != 0) ? (x[i] ^ inB) : ((x[i] + inB) & 0xFF);
                }
            }
            for (int i = 0; i < 16; i++) {
                x[i] = (((1 << i) & mask) != 0) ? (x[i] ^ k[2 * r][i]) : ((x[i] + k[2 * r][i]) & 0xFF);
            }
            for (int i = 0; i < 16; i++) {
                x[i] = (((1 << i) & mask) != 0) ? EXP45[x[i]] : LOG45[x[i]];
            }
            for (int i = 0; i < 16; i++) {
                x[i] = (((1 << i) & mask) != 0) ? ((x[i] + k[2 * r + 1][i]) & 0xFF) : (x[i] ^ k[2 * r + 1][i]);
            }
            for (int layer = 0; layer < 4; layer++) {
                for (int j = 0; j < 16; j += 2) {
                    int a = (2 * x[j] + x[j + 1]) & 0xFF;
                    int b = (x[j] + x[j + 1]) & 0xFF;
                    x[j] = a;
                    x[j + 1] = b;
                }
                if (layer < 3) {
                    int[] next = new int[16];
                    for (int i = 0; i < 16; i++) {
                        next[i] = x[perm[i]];
                    }
                    x = next;
                }
            }
        }
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            int v = (((1 << i) & mask) != 0) ? (x[i] ^ k[16][i]) : ((x[i] + k[16][i]) & 0xFF);
            out[i] = (byte) v;
        }
        return out;
    }

    private static byte[] computeJieliE1Test(byte[] salt6, byte[] challenge16) {
        byte[] state = saferBlock(challenge16, saferKeyExpand(DEFAULT_JIELI_LINK_KEY), 0);
        for (int i = 0; i < 16; i++) {
            int mixed = (((challenge16[i] & 0xFF) ^ (state[i] & 0xFF)) + (salt6[i % 6] & 0xFF)) & 0xFF;
            state[i] = (byte) mixed;
        }
        byte[] k = DEFAULT_JIELI_LINK_KEY;
        byte[] k2 = new byte[] {
            (byte) ((k[0] & 0xFF) - 0x17),
            (byte) ((k[1] & 0xFF) ^ 0xE5),
            (byte) ((k[2] & 0xFF) - 0x21),
            (byte) ((k[3] & 0xFF) ^ 0xC1),
            (byte) ((k[4] & 0xFF) - 0x4D),
            (byte) ((k[5] & 0xFF) ^ 0xA7),
            (byte) ((k[6] & 0xFF) - 0x6B),
            (byte) ((k[7] & 0xFF) ^ 0x83),
            (byte) ((k[8] & 0xFF) ^ 0xE9),
            (byte) ((k[9] & 0xFF) - 0x1B),
            (byte) ((k[10] & 0xFF) ^ 0xDF),
            (byte) ((k[11] & 0xFF) - 0x3F),
            (byte) ((k[12] & 0xFF) ^ 0xB3),
            (byte) ((k[13] & 0xFF) - 0x59),
            (byte) ((k[14] & 0xFF) ^ 0x95),
            (byte) ((k[15] & 0xFF) - 0x7D)
        };
        return saferBlock(state, saferKeyExpand(k2), 1);
    }

    private static byte[] hexToBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        // 0. Lock in STATIC_CONFIRMED Bluetooth E1 SAFER+-128 (Ar / Ar') ground-truth vectors from libjl_ota_auth.so
        check(
            Arrays.equals(
                saferBlock(hexToBytes("0102030405060708090a0b0c0d0e0f10"), saferKeyExpand(new byte[16]), 0),
                hexToBytes("5fa154967adf18c705db26617b83f59f")
            ),
            "SAFER+-128 Ar ground-truth vector"
        );
        check(
            Arrays.equals(
                computeJieliE1Test(hexToBytes("112233332211"), hexToBytes("000102030405060708090a0b0c0d0e0f")),
                hexToBytes("e5807e887bde07630b4d0e715b3e8991")
            ),
            "E1test SAFER+-128 vector #1"
        );
        check(
            Arrays.equals(
                computeJieliE1Test(hexToBytes("112233332211"), hexToBytes("102132435465768798a9bacbdcedfe0f")),
                hexToBytes("8debfddf97926ed3be2202cd98e2f373")
            ),
            "E1test SAFER+-128 vector #2"
        );

        final String version = OpenHaylouNativeBridge.nativeCoreVersion();
        check(version != null && !version.isBlank(), "nativeCoreVersion non-empty");

        // 1. Universal Haylou catalog & multi-model capabilities verification
        final String catalog = OpenHaylouNativeBridge.nativeListSupportedModels();
        check(catalog != null && catalog.lines().count() >= 20, "universal Haylou catalog >= 20 models");
        check(catalog.contains("|Haylou S40|headset|"), "catalog contains Haylou S40 headset");
        check(catalog.contains("|tws|"), "catalog contains TWS earbuds");
        check(catalog.contains("|open_back|"), "catalog contains Open-Ear models");

        check(OpenHaylouNativeBridge.nativeInferPidFromName("Haylou S40") == 0x22, "infer S40 PID");
        check(OpenHaylouNativeBridge.nativeInferPidFromName("HAYLOU Flowbuds N55") == 0x25, "infer Flowbuds N55 PID");
        check(OpenHaylouNativeBridge.nativeInferPidFromName("Haylou W1 ANC") == 0x12, "infer W1 ANC PID");
        check(OpenHaylouNativeBridge.nativeInferPidFromName("Haylou Purfree Lite") == 0x13, "infer Purfree Lite PID");

        String n55Caps = OpenHaylouNativeBridge.nativeGetModelCapabilities(0x25);
        check(n55Caps.contains("form_factor=tws"), "Flowbuds N55 is TWS");
        check(n55Caps.contains("fallback_uuid=df21fe2c-2515-4fdb-8886-f12c4d67927c"), "T021 Google fallback UUID");
        check(n55Caps.contains("has_dual_battery=1"), "Flowbuds N55 dual battery");

        String bc04Caps = OpenHaylouNativeBridge.nativeGetModelCapabilities(0x13);
        check(bc04Caps.contains("form_factor=open_back"), "Purfree Lite is open_back");

        byte[] blePayload = new byte[24];
        blePayload[1] = 0x01;
        blePayload[2] = 0x22;
        check(OpenHaylouNativeBridge.nativeParseBleAdvertisement(blePayload, "CustomLabel") == 0x22, "BLE 0x534C parse");

        // 2. Multi-model live simulation across Over-Ear (S40), TWS (Flowbuds N55 & Mori Pro), and Open-Ear (PurFree Lite)
        int[] multiPids = new int[] { 0x22, 0x25, 0x16, 0x13, 0x10 };
        for (int pid : multiPids) {
            long modelSession = OpenHaylouNativeBridge.nativeCreateSession(pid, true, null);
            check(modelSession > 0L, "created simulated session for pid " + pid);
            try {
                check(OpenHaylouNativeBridge.nativeSyncInitialState(modelSession) == 0, "sync pid " + pid);
                String modelSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(modelSession);
                check(modelSnap.contains("connected=1"), "connected=1 for pid " + pid);
                if (pid == 0x25 || pid == 0x16) {
                    check(modelSnap.contains("battery_left="), "TWS left battery reported for pid " + pid);
                    check(modelSnap.contains("battery_right="), "TWS right battery reported for pid " + pid);
                } else {
                    check(modelSnap.contains("battery_headset="), "single battery reported for pid " + pid);
                }
            } finally {
                OpenHaylouNativeBridge.nativeDestroySession(modelSession);
            }
        }

        // 3. Full S40 feature round-trip + .ufw verification + simulated RCSP OTA
        final Path ufwPath = (args.length > 0)
            ? Path.of(args[0])
            : Path.of("firmware/S40/v1.0.3.0/update_s40_1030.ufw");
        final byte[] ufwBytes = Files.exists(ufwPath) ? Files.readAllBytes(ufwPath) : null;

        final AtomicInteger stateCallbackCount = new AtomicInteger(0);
        final AtomicInteger otaFinalPhase = new AtomicInteger(0);
        final AtomicReference<String> lastStateKv = new AtomicReference<>("");

        final OpenHaylouNativeCallbacks callbacks = new OpenHaylouNativeCallbacks() {
            @Override
            public void onSendControlBytes(byte[] packet) {}

            @Override
            public void onSendRcspBytes(byte[] packet) {}

            @Override
            public void onStateUpdated(String stateKeyValueLines) {
                stateCallbackCount.incrementAndGet();
                lastStateKv.set(stateKeyValueLines);
            }

            @Override
            public void onOtaProgress(
                int phaseCode,
                int progressPermille,
                long transferredBytes,
                long totalBytes,
                String detail
            ) {
                otaFinalPhase.set(phaseCode);
            }
        };

        final long session = OpenHaylouNativeBridge.nativeCreateSession(0x22, true, callbacks);
        check(session > 0L, "nativeCreateSession S40 returned positive handle");

        try {
            check(OpenHaylouNativeBridge.nativeSyncInitialState(session) == 0, "nativeSyncInitialState");
            check(OpenHaylouNativeBridge.nativeSetAncMode(session, 0x01) == 0, "set ANC On");
            check(OpenHaylouNativeBridge.nativeSetAncDepth(session, 0x02) == 0, "set ANC Low");
            check(OpenHaylouNativeBridge.nativeSetWindNoiseReduction(session, true) == 0, "set Wind true");

            int beforeCount = stateCallbackCount.get();
            OpenHaylouNativeBridge.nativeSimulateHardwareAncButton(session);
            check(stateCallbackCount.get() > beforeCount, "unsolicited 0x0E callback fired");

            int[] customBands = new int[] { -4, -3, -2, 0, 1, 2, 1, -2, 0, 2 };
            check(OpenHaylouNativeBridge.nativeApplyCustomEq10Band(session, customBands) == 0, "apply 10-band EQ");
            String snap = OpenHaylouNativeBridge.nativeGetStateSnapshot(session);
            check(snap.contains("eq_preset=240"), "eq_preset=240");
            check(snap.contains("custom_eq=-4,-3,-2,0,1,2,1,-2,0,2"), "custom_eq round-trip");

            check(OpenHaylouNativeBridge.nativeSelectBuiltInEqPreset(session, 0x06) == 0, "set Subwoofer EQ");
            check(OpenHaylouNativeBridge.nativeSelectSoundMarketPreset(session, 7) == 0, "set Sound Market 7");
            check(OpenHaylouNativeBridge.nativeSetMultipointEnabled(session, true) == 0, "enable Multipoint");
            check(OpenHaylouNativeBridge.nativeSetGameMode(session, true) == 0, "enable Game mode");
            check(OpenHaylouNativeBridge.nativeSetSpatialAudioMode(session, 0x00) == 0, "enable Dynamic Spatial");
            check(OpenHaylouNativeBridge.nativeSetSpatialAudioScene(session, 0x01) == 0, "set Cinema scene");
            check(OpenHaylouNativeBridge.nativeSetLdacEnabled(session, true) == 0, "enable LDAC");
            check(OpenHaylouNativeBridge.nativeSetTouchGesture(session, 1, 1, 0x01) == 0, "set gesture");
            check(OpenHaylouNativeBridge.nativeRenameBluetooth(session, "My S40") == 0, "rename BT");
            check(OpenHaylouNativeBridge.nativeSetFindHeadsetRing(session, true) == 0, "start ring");
            check(OpenHaylouNativeBridge.nativeSetFindHeadsetRing(session, false) == 0, "stop ring");

            if (ufwBytes != null) {
                String ufwReport = OpenHaylouNativeBridge.nativeValidateUfwBuffer("update_s40_1030.ufw", ufwBytes);
                check(ufwReport.contains("valid=1"), "ufw valid=1");
                check(ufwReport.contains("bank1_h1000_ok=1"), "bank1_h1000_ok=1");
                check(ufwReport.contains("bank2_h1000_ok=1"), "bank2_h1000_ok=1");

                check(OpenHaylouNativeBridge.nativeStartRcspOta(session, ufwBytes, true) == 0, "OTA dry-run");
                check(otaFinalPhase.get() == 9, "OTA dry-run phase == 9");

                check(OpenHaylouNativeBridge.nativeStartRcspOta(session, ufwBytes, false) == 0, "Simulated RCSP OTA");
                check(otaFinalPhase.get() == 8, "Simulated RCSP OTA phase == 8");
            }
        } finally {
            OpenHaylouNativeBridge.nativeDestroySession(session);
        }

        // Verify stale handle calls after destroy safely return error instead of UAF
        check(OpenHaylouNativeBridge.nativeSetAncMode(session, 0x01) != 0, "stale handle safely rejected");

        // 4. Multi-threaded JNI concurrency hammer test (8 worker threads hammering commands + snapshots + destroy)
        final long sharedHandle = OpenHaylouNativeBridge.nativeCreateSession(0x25, true, callbacks);
        final ExecutorService hammerPool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int tid = t;
                tasks.add(() -> {
                    for (int iter = 0; iter < 25; iter++) {
                        OpenHaylouNativeBridge.nativeSetGameMode(sharedHandle, (iter % 2) == 0);
                        OpenHaylouNativeBridge.nativeSetAncMode(sharedHandle, (tid + iter) % 3);
                        String s = OpenHaylouNativeBridge.nativeGetStateSnapshot(sharedHandle);
                        check(s != null, "concurrent snapshot non-null");
                    }
                    return null;
                });
            }
            for (Future<Void> f : hammerPool.invokeAll(tasks)) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            OpenHaylouNativeBridge.nativeDestroySession(sharedHandle);
            hammerPool.shutdown();
            hammerPool.awaitTermination(3, TimeUnit.SECONDS);
        }

        // 5. Real Android BluetoothSocket callback transport + STATIC_CONFIRMED JieLi E1test salt (11 22 33 33 22 11)
        final ExecutorService btIoPool = Executors.newSingleThreadExecutor();
        final AtomicLong hwHandleRef = new AtomicLong(0L);
        final AtomicInteger outboundPacketCount = new AtomicInteger(0);
        final AtomicInteger hwOtaPhase = new AtomicInteger(0);
        final AtomicBoolean receivedSeparateResetFrame = new AtomicBoolean(false);
        final AtomicInteger authChallengeCount = new AtomicInteger(0);
        final AtomicBoolean receivedPassFromApp = new AtomicBoolean(false);
        final AtomicBoolean verifiedAppEncB = new AtomicBoolean(false);
        final AtomicBoolean receivedGetTargetInfo03 = new AtomicBoolean(false);

        final byte[] jieliAuthSalt = new byte[] { 0x11, 0x22, 0x33, 0x33, 0x22, 0x11 };
        final byte[] deviceRandB = new byte[] {
            0x01, 0x12, 0x23, 0x34, 0x45, 0x56, 0x67, 0x78,
            (byte) 0x89, (byte) 0x9A, (byte) 0xAB, (byte) 0xBC, (byte) 0xCD, (byte) 0xDE, (byte) 0xEF, (byte) 0xF0
        };

        final OpenHaylouNativeCallbacks hwCallbacks = new OpenHaylouNativeCallbacks() {
            @Override
            public void onSendControlBytes(byte[] packet) {
                outboundPacketCount.incrementAndGet();
                if (packet.length >= 11
                    && (packet[0] & 0xFF) == 0xAA
                    && (packet[1] & 0xFF) == 0xBB
                    && (packet[2] & 0xFF) == 0xCC) {
                    final byte opcode = packet[4];
                    final byte seq = packet[7];
                    final byte[] reply = new byte[] {
                        (byte) 0xAA, (byte) 0xBB, (byte) 0xCC,
                        0x00, opcode, 0x00, 0x02, 0x00, seq,
                        (byte) 0xDD, (byte) 0xEE, (byte) 0xFF
                    };
                    btIoPool.submit(() -> {
                        long h = hwHandleRef.get();
                        if (h > 0L) {
                            OpenHaylouNativeBridge.nativeFeedControlBytes(h, reply);
                        }
                    });
                }
            }

            @Override
            public void onSendRcspBytes(byte[] packet) {
                long h = hwHandleRef.get();
                if (h <= 0L || packet == null || packet.length == 0) return;

                try {
                    if (packet.length == 10
                        && (packet[0] & 0xFF) == 0xFE
                        && (packet[1] & 0xFF) == 0xDC
                        && (packet[2] & 0xFF) == 0xBA
                        && (packet[4] & 0xFF) == 0x06) {
                        receivedSeparateResetFrame.set(true);
                        return;
                    }

                    if (packet.length == 17 && packet[0] == 0x00) {
                        // Drop first challenge to prove JNI + OpenHaylouClient::run_rcsp_ota 3000ms retry works
                        if (authChallengeCount.incrementAndGet() == 1) {
                            return;
                        }
                        byte[] randA = Arrays.copyOfRange(packet, 1, 17);
                        byte[] encA = computeJieliE1Test(jieliAuthSalt, randA);
                        byte[] step2 = new byte[17];
                        step2[0] = 0x01;
                        System.arraycopy(encA, 0, step2, 1, 16);
                        btIoPool.submit(() -> OpenHaylouNativeBridge.nativeFeedRcspBytes(h, step2));
                        return;
                    }

                    if (packet.length == 5
                        && packet[0] == 0x02
                        && packet[1] == 'p' && packet[2] == 'a' && packet[3] == 's' && packet[4] == 's') {
                        receivedPassFromApp.set(true);
                        byte[] step4 = new byte[17];
                        step4[0] = 0x00;
                        System.arraycopy(deviceRandB, 0, step4, 1, 16);
                        btIoPool.submit(() -> OpenHaylouNativeBridge.nativeFeedRcspBytes(h, step4));
                        return;
                    }

                    if (packet.length == 17 && packet[0] == 0x01) {
                        byte[] encB = Arrays.copyOfRange(packet, 1, 17);
                        byte[] expectedEncB = computeJieliE1Test(jieliAuthSalt, deviceRandB);
                        if (Arrays.equals(encB, expectedEncB)) {
                            verifiedAppEncB.set(true);
                            byte[] pass = new byte[] { 0x02, 'p', 'a', 's', 's' };
                            btIoPool.submit(() -> OpenHaylouNativeBridge.nativeFeedRcspBytes(h, pass));
                        }
                        return;
                    }

                    if (packet.length >= 9
                        && (packet[0] & 0xFF) == 0xFE
                        && (packet[1] & 0xFF) == 0xDC
                        && (packet[2] & 0xFF) == 0xBA
                        && (packet[4] & 0xFF) == 0x03) {
                        receivedGetTargetInfo03.set(true);
                        // Simulate SPP drop/cancel right after 0x03 to verify run_rcsp_ota wakes immediately
                        btIoPool.submit(() -> OpenHaylouNativeBridge.nativeCancelRcspOta(h));
                    }
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }

            @Override
            public void onStateUpdated(String stateKeyValueLines) {}

            @Override
            public void onOtaProgress(
                int phaseCode,
                int progressPermille,
                long transferredBytes,
                long totalBytes,
                String detail
            ) {
                hwOtaPhase.set(phaseCode);
            }
        };

        final long hwSession = OpenHaylouNativeBridge.nativeCreateSession(0x22, false, hwCallbacks);
        hwHandleRef.set(hwSession);
        try {
            check(OpenHaylouNativeBridge.nativeSetAncMode(hwSession, 0x02) == 0, "hardware callback set Transparency");
            check(outboundPacketCount.get() >= 1, "hardware callback emitted RFCOMM packet");

            if (ufwBytes != null) {
                int otaRc = OpenHaylouNativeBridge.nativeStartRcspOta(hwSession, ufwBytes, false);
                check(otaRc != 0, "cancelled/dropped SPP returns non-zero cleanly without hanging");
                check(receivedSeparateResetFrame.get(), "emitted separate 10-byte kAuthResetFrame");
                check(authChallengeCount.get() >= 2, "retried [0x00, rand_A] after 3000ms unanswered challenge");
                check(receivedPassFromApp.get(), "app verified 11 22 33 33 22 11 E1test enc_A");
                check(verifiedAppEncB.get(), "app computed 11 22 33 33 22 11 E1test enc_B");
                check(receivedGetTargetInfo03.get(), "app emitted RCSP 0x03 GetTargetInfo");
                check(hwOtaPhase.get() == 10, "OTA phase transitioned cleanly to Failed (10) on SPP drop");
            }
        } finally {
            hwHandleRef.set(0L);
            btIoPool.shutdown();
            btIoPool.awaitTermination(2, TimeUnit.SECONDS);
            OpenHaylouNativeBridge.nativeDestroySession(hwSession);
        }

        // 6. Phon BLE Beacon, Capability Negotiation/Caching, Extended Controls, Auracast & PHONOTA checks
        check(OpenHaylouNativeBridge.nativeIsPhonServiceUuid("50484F4E-5334-3000-0001-000000000000"), "Phon service UUID recognized");
        byte[] ofBeacon = new byte[] {
            0x01, 0x12, 0x00, 0x01, 0x05, 76, (byte) 0x9B, 0x2F, 0x00
        };
        String parsedOf = OpenHaylouNativeBridge.nativeParsePhonAdvertisement(
            ofBeacon, new String[] { "50484F4E-5334-3000-0001-000000000000" }, "Haylou S40 (Phon)"
        );
        check(parsedOf.contains("matched=1"), "OF v1 beacon matched");
        check(parsedOf.contains("model_id=18"), "OF v1 beacon model_id=18");
        check(parsedOf.contains("battery_pct=76"), "OF v1 beacon battery=76");

        String parsedCompat = OpenHaylouNativeBridge.nativeParsePhonAdvertisement(
            null, new String[] { "50484F4E-5334-3000-0001-000000000000" }, "S40"
        );
        check(parsedCompat.contains("matched=1") && parsedCompat.contains("model_id=18"), "UUID-only fallback synthesized S40");

        final long phonSession = OpenHaylouNativeBridge.nativeCreatePhonSession(18, true, callbacks);
        check(phonSession > 0L, "nativeCreatePhonSession returned positive handle");
        try {
            String capsKv = OpenHaylouNativeBridge.nativeNegotiatePhonCapabilities(phonSession, 18, "jni-phon-s40", false);
            check(capsKv.contains("max_peq_bands=64"), "Phon caps max_peq_bands=64");
            check(capsKv.contains("synthesized_fallback=0"), "Phon caps negotiated live");

            check(OpenHaylouNativeBridge.nativeSyncInitialState(phonSession) == 0, "Phon syncInitialState");
            check(OpenHaylouNativeBridge.nativeSetAncMode(phonSession, 0x04) == 0, "Phon set Adaptive ANC");
            check(OpenHaylouNativeBridge.nativeSetPhonAudioMode(phonSession, 2) == 0, "Phon set LE Audio Unicast");
            check(OpenHaylouNativeBridge.nativeSetPhonCueConfig(phonSession, true, 65, 0xFFFF) == 0, "Phon set Cue config");
            check(OpenHaylouNativeBridge.nativeSetPhonFactoryComp(phonSession, false) == 0, "Phon set Factory Comp false");

            String auraSources = OpenHaylouNativeBridge.nativeAuracastScanAndGetSources(phonSession);
            check(!auraSources.isEmpty(), "Phon Auracast scan returned simulated source");
            long firstBid = Long.parseLong(auraSources.split("\\|")[0].trim());
            check(OpenHaylouNativeBridge.nativeAuracastJoin(phonSession, firstBid, null) == 0, "Phon Auracast join");
            check(OpenHaylouNativeBridge.nativeAuracastStop(phonSession) == 0, "Phon Auracast stop");

            String phonSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(phonSnap.contains("firmware_flavor=phon"), "Phon snapshot flavor");
            check(phonSnap.contains("phon_audio_mode=2"), "Phon snapshot audio mode");
            check(phonSnap.contains("phon_cues_volume=65"), "Phon snapshot cues volume");
            check(phonSnap.contains("phon_factory_comp=0"), "Phon snapshot factory comp");

            // Smart ANC v2 config, Fit/Seal calibration & telemetry via JNI
            check(OpenHaylouNativeBridge.nativeSetPhonSmartAncConfig(
                phonSession,
                3 /* QuietRoom */, 12000, 9000, 30,
                2 /* ManualCut */, 75,
                2 /* Hood On */, 65,
                true, 70,
                true, 200, 45, 65,
                1 /* VoiceBoost */, 18000,
                true, 55, 8, 75
            ) == 0, "Phon set Smart ANC config");
            check(OpenHaylouNativeBridge.nativeRunPhonFitCalibration(phonSession, 1 /* CaptureRef */, true, 40) == 0,
                  "Phon Fit CaptureRef");
            check(OpenHaylouNativeBridge.nativeRunPhonFitCalibration(phonSession, 2 /* RunCheck */, true, 40) == 0,
                  "Phon Fit RunCheck");
            check(OpenHaylouNativeBridge.nativeRefreshPhonSmartAncTelemetry(phonSession) == 0,
                  "Phon refresh Smart ANC telemetry");
            String smartSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(smartSnap.contains("sa_quiet_mode=3"), "Smart ANC quiet mode=3");
            check(smartSnap.contains("st_hum_freq_hz=120"), "Smart ANC hum_freq_hz=120");
            check(smartSnap.contains("fit_state=3"), "Fit state Ready (3)");
            check(smartSnap.contains("fit_seal_l_pct=91"), "Fit seal L 91%");

            String badPhonOta = OpenHaylouNativeBridge.nativeValidatePhonOtaBuffer("bad.phonota", new byte[] { 1, 2, 3, 4 });
            check(badPhonOta.contains("valid=0"), "Invalid .phonota rejected cleanly");

            // Wave 1 Pro PEQ Studio + AutoEQ + Crash Dump JNI checks
            int[] peqTypes = new int[] { 1 /* LowShelf */, 0 /* Peaking */, 2 /* HighShelf */ };
            float[] peqFreqs = new float[] { 105f, 2400f, 9500f };
            float[] peqQs = new float[] { 0.71f, 1.8f, 0.75f };
            float[] peqGains = new float[] { 3.2f, -2.0f, 1.4f };
            boolean[] peqEnabled = new boolean[] { true, true, true };
            check(OpenHaylouNativeBridge.nativeApplyPhonProPeq(
                phonSession, -3.2f, false, true, 0, 0, peqTypes, peqFreqs, peqQs, peqGains, peqEnabled) == 0,
                "Phon Pro PEQ multi-type apply");
            // Global Bypass & Solo keep all bands intact and pass explicit 0x14 flags/fields
            check(OpenHaylouNativeBridge.nativeApplyPhonProPeq(
                phonSession, 0f, true, true, 0, 0, peqTypes, peqFreqs, peqQs, peqGains, peqEnabled) == 0,
                "Phon Pro PEQ global bypass with explicit flag");
            check(OpenHaylouNativeBridge.nativeApplyPhonProPeq(
                phonSession, -1.5f, false, false, 2 /* Isolate */, 1,
                peqTypes, peqFreqs, peqQs, peqGains, peqEnabled) == 0,
                "Phon Pro PEQ solo band with explicit soloMode/soloSlot");
            OpenHaylouNativeBridge.nativeCachePhonQuickEq(
                phonSession, 0x02, new int[] { 4, 3, 1, -1, -2, 0, 2, 3, 4, 3 });
            String cachedEqSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(cachedEqSnap.contains("eq_preset=2"), "Quick EQ cache preserves eq_preset");
            check(cachedEqSnap.contains("custom_eq=4,3,1,-1,-2,0,2,3,4,3"), "Quick EQ cache preserves custom_eq");

            String parsedAutoEq = OpenHaylouNativeBridge.nativeParseAutoEq(
                "Preamp: -4.1 dB\nFilter 1: ON LSC Fc 105 Hz Gain 3.8 dB Q 0.71\nFilter 2: ON PK Fc 2900 Hz Gain 2.4 dB Q 1.50\n",
                54);
            check(parsedAutoEq.contains("count=2"), "AutoEQ JNI parser returns 2 bands");
            String parsedPreset = OpenHaylouNativeBridge.nativeParseAutoEqPreset(
                "Preamp: -5.0 dB\n"
                    + "Filter 1: OFF None\n"
                    + "Filter 2: ON LSC Fc 105 Hz Gain 4.0 dB\n"
                    + "Filter 3: ON PK Fc 2100 Hz Gain 3.0 dB Q 4.50\n"
                    + "Filter 4: ON HSC Fc 9500 Hz Gain 1.5 dB Q 0.71\n",
                2);
            check(parsedPreset.contains("count=2"), "AutoEQ JNI preset fitter caps to maxBands=2 and skips OFF None");
            String crashReport = OpenHaylouNativeBridge.nativeReadPhonCrashDumpReport(phonSession);
            check(crashReport != null, "Crash dump JNI query succeeds safely");

            // Wave 2 JNI checks: 0x14 Fast Delta (conflated + >30-band chunked + Save/Revert),
            // 0x15 Live Psychoacoustics, 0x16 48 kHz Convolver WAV upload/clear, 0x20 Peripherals
            for (int step = 0; step < 30; step++) {
                float f = 150f + step * 35f;
                check(OpenHaylouNativeBridge.nativeApplyPhonProPeq(
                    phonSession, -2.5f, false, true, 0, 0,
                    new int[] { 0, 1 }, new float[] { f, 90f },
                    new float[] { 1.4f, 0.71f }, new float[] { 2.5f, 1.5f },
                    new boolean[] { true, true }) == 0,
                    "Wave 2 rapid conflated PEQ delta " + step);
            }
            int[] manyTypes = new int[40];
            float[] manyFreqs = new float[40];
            float[] manyQs = new float[40];
            float[] manyGains = new float[40];
            boolean[] manyEn = new boolean[40];
            for (int i = 0; i < 40; i++) {
                manyTypes[i] = 0;
                manyFreqs[i] = 40f + i * 250f;
                manyQs[i] = 2.0f;
                manyGains[i] = (i % 2 == 0) ? 0.5f : -0.5f;
                manyEn[i] = true;
            }
            check(OpenHaylouNativeBridge.nativeApplyPhonProPeq(
                phonSession, -1.0f, false, true, 0, 0, manyTypes, manyFreqs, manyQs, manyGains, manyEn) == 0,
                "Wave 2 >30-band chunked 0x14 PEQ apply");
            check(OpenHaylouNativeBridge.nativeSavePhonProPeqToFlash(phonSession) == 0,
                "Wave 2 0x14 Save to Flash");
            check(OpenHaylouNativeBridge.nativeRevertPhonProPeq(phonSession) == 0,
                "Wave 2 0x14 Revert from Flash");

            check(OpenHaylouNativeBridge.nativeSetPhonPsychoacoustics(
                phonSession, true, 82, 60, 2 /* CMoy */, 115, true, 35, true, 40, 95) == 0,
                "Wave 2 0x15 Live Psychoacoustics");

            byte[] testWav = makeTestWav48kStereo(128);
            String convRes = OpenHaylouNativeBridge.nativeUploadPhonConvolverWav(phonSession, testWav);
            check(convRes.contains("ok=1") && convRes.contains("loaded_taps=128"),
                "Wave 2 0x16 Convolver 128-tap 48k WAV upload");
            check(OpenHaylouNativeBridge.nativeSetPhonConvolverParams(phonSession, true, 75, -10) == 0,
                "Wave 2 0x16 Convolver params update");
            check(OpenHaylouNativeBridge.nativeClearPhonConvolverIr(phonSession) == 0,
                "Wave 2 0x16 Convolver clear IR");

            check(OpenHaylouNativeBridge.nativeSetPhonPeripherals(
                phonSession,
                true, true, true, true, 250, 75,
                0 /* OFF_SILENT */, 40, false, false,
                true, true, true, true, 30) == 0,
                "Wave 2 0x20 Peripherals (Palm, LED Silent, IMU, Auto-Sleep)");

            // Wave 3 JNI checks: D1 Multipoint (0x25), D2 Fast/Swift Pair (0x26), D3 Find-My Siren & Beacons (0x27)
            String mpGet = OpenHaylouNativeBridge.nativeGetPhonMultipointState(phonSession);
            check(mpGet.contains("ok=1") && mpGet.contains("host_count=2"), "Wave 3 0x25 Multipoint get state");
            String mpCfg = OpenHaylouNativeBridge.nativeSetPhonMultipointConfig(phonSession, true, 1 /* LastActiveWins */);
            check(mpCfg.contains("ok=1") && mpCfg.contains("policy=1"), "Wave 3 0x25 Multipoint set policy");
            String mpSw = OpenHaylouNativeBridge.nativeSwitchPhonMultipointActive(phonSession, 1);
            check(mpSw.contains("ok=1") && mpSw.contains("active_slot=1"), "Wave 3 0x25 Multipoint switch active");

            String ppSet = OpenHaylouNativeBridge.nativeSetPhonPairingProto(
                phonSession, true, true, false, 0x11, 0x22, 0x33, -55, 500, "Haylou S40");
            check(ppSet.contains("ok=1") && ppSet.contains("fp_en=1") && ppSet.contains("sp_en=1") && ppSet.contains("fp_mid=112233"),
                "Wave 3 0x26 Fast/Swift Pair set config");
            byte[] fpKey = new byte[32];
            for (int i = 0; i < 32; i++) fpKey[i] = (byte) (i + 1);
            String ppKey = OpenHaylouNativeBridge.nativeSetPhonFastPairKey(phonSession, fpKey);
            check(ppKey.contains("ok=1") && ppKey.contains("fp_key=1"), "Wave 3 0x26 Fast Pair key loaded");
            String ppClr = OpenHaylouNativeBridge.nativeSetPhonFastPairKey(phonSession, null);
            check(ppClr.contains("ok=1") && ppClr.contains("fp_key=0"), "Wave 3 0x26 Fast Pair key cleared");

            String fmBeacon = OpenHaylouNativeBridge.nativeSetPhonFindMyBeaconConfig(
                phonSession, true, true, true, 900, 4, 0, 15);
            check(fmBeacon.contains("ok=1") && fmBeacon.contains("apple_en=1") && fmBeacon.contains("google_en=1") &&
                  fmBeacon.contains("wake_en=1") && fmBeacon.contains("wake_s=900"),
                "Wave 3 0x27 Find-My beacon config");
            byte[] appleKey = new byte[28];
            for (int i = 0; i < 28; i++) appleKey[i] = (byte) (0xA0 + i);
            byte[] googleKey = new byte[32];
            for (int i = 0; i < 32; i++) googleKey[i] = (byte) (0xB0 + i);
            String fmA = OpenHaylouNativeBridge.nativeSetPhonFindMyBeaconKey(phonSession, 0, appleKey);
            check(fmA.contains("ok=1") && fmA.contains("apple_key=1"), "Wave 3 0x27 Apple key loaded");
            String fmG = OpenHaylouNativeBridge.nativeSetPhonFindMyBeaconKey(phonSession, 1, googleKey);
            check(fmG.contains("ok=1") && fmG.contains("google_key=1"), "Wave 3 0x27 Google key loaded");
            String fmSirenOn = OpenHaylouNativeBridge.nativeSetPhonFindMySiren(phonSession, true, 85, 60);
            check(fmSirenOn.contains("ok=1") && fmSirenOn.contains("siren=1") && fmSirenOn.contains("siren_vol=85"),
                "Wave 3 0x27 Find-My siren on");
            String fmSirenOff = OpenHaylouNativeBridge.nativeSetPhonFindMySiren(phonSession, false, 85, 0);
            check(fmSirenOff.contains("ok=1") && fmSirenOff.contains("siren=0"), "Wave 3 0x27 Find-My siren off");
            String fmAClr = OpenHaylouNativeBridge.nativeSetPhonFindMyBeaconKey(phonSession, 0, null);
            check(fmAClr.contains("ok=1") && fmAClr.contains("apple_key=0"), "Wave 3 0x27 Apple key cleared");

            // F4 active codec / sample-rate / VBUS & encrypted Auracast join/stop JNI checks
            String f4Snap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(f4Snap.contains("phon_codec=4") && f4Snap.contains("phon_sample_rate_hz=48000") &&
                  f4Snap.contains("phon_vbus_present=0"),
                "F4 LE Unicast snapshot emits codec=4, sample_rate_hz=48000, and vbus_present=0");
            check(OpenHaylouNativeBridge.nativeSetPhonAudioMode(phonSession, 0 /* ClassicLdac */) == 0,
                "F4 switch audio mode to Classic LDAC");
            String f4LdacSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(f4LdacSnap.contains("phon_codec=3") && f4LdacSnap.contains("phon_sample_rate_hz=96000"),
                "F4 Classic LDAC emits phon_codec=3 and phon_sample_rate_hz=96000");

            String f4AuraSources = OpenHaylouNativeBridge.nativeAuracastScanAndGetSources(phonSession);
            check(f4AuraSources.contains("Encrypted Lounge"), "F4 Auracast scan returns encrypted source");
            byte[] shortPass = "secret".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            check(OpenHaylouNativeBridge.nativeAuracastJoin(phonSession, 0x445566L, shortPass) == 0,
                "F4 Auracast join encrypted source with UTF-8 Broadcast_Code");
            String auraJoinedSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(auraJoinedSnap.contains("phon_auracast_state=4") &&
                  auraJoinedSnap.contains("phon_broadcast_id=4478310"),
                "F4 Auracast join updates phon_auracast_state=4 and phon_broadcast_id");
            check(OpenHaylouNativeBridge.nativeAuracastStop(phonSession) == 0, "F4 Auracast stop");
            String auraStoppedSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(auraStoppedSnap.contains("phon_auracast_state=0") &&
                  auraStoppedSnap.contains("phon_broadcast_id=0"),
                "F4 Auracast stop resets state and broadcast_id");

            // Wear / In-Ear Detection round-trip on Phon session (maps cleanly to 0x20 imu_wear_enabled)
            check(OpenHaylouNativeBridge.nativeSetWearDetection(phonSession, false) == 0,
                "Phon nativeSetWearDetection(false) succeeds without Stock Haylou client");
            String wearOffSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(wearOffSnap.contains("wear_detection=0") && wearOffSnap.contains("periph_imu_flags=14"),
                "Phon wear_detection=0 clears bit 0 of periph_imu_flags while preserving other IMU flags");
            check(OpenHaylouNativeBridge.nativeSetWearDetection(phonSession, true) == 0,
                "Phon nativeSetWearDetection(true) succeeds");
            String wearOnSnap = OpenHaylouNativeBridge.nativeGetStateSnapshot(phonSession);
            check(wearOnSnap.contains("wear_detection=1") && wearOnSnap.contains("periph_imu_flags=15"),
                "Phon wear_detection=1 sets bit 0 of periph_imu_flags");
        } finally {
            OpenHaylouNativeBridge.nativeDestroySession(phonSession);
        }

        System.out.println("PASS: All OpenHaylou Android Wave 3 Universal Catalog, Concurrency, Phon, and JNI checks succeeded (core " + version + ")");
    }

    private static byte[] makeTestWav48kStereo(int taps) {
        final int channels = 2;
        final int rate = 48000;
        final int dataBytes = taps * channels * 2;
        byte[] wav = new byte[44 + dataBytes];
        System.arraycopy("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, wav, 0, 4);
        writeLe32(wav, 4, 36 + dataBytes);
        System.arraycopy("WAVEfmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, wav, 8, 8);
        writeLe32(wav, 16, 16);
        writeLe16(wav, 20, 1);
        writeLe16(wav, 22, channels);
        writeLe32(wav, 24, rate);
        writeLe32(wav, 28, rate * channels * 2);
        writeLe16(wav, 32, channels * 2);
        writeLe16(wav, 34, 16);
        System.arraycopy("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, wav, 36, 4);
        writeLe32(wav, 40, dataBytes);
        for (int i = 0; i < taps; i++) {
            short s = (i == 0) ? (short) 26000 : (short) (2000.0 * Math.exp(-i / 20.0));
            writeLe16(wav, 44 + i * 4, s & 0xFFFF);
            writeLe16(wav, 44 + i * 4 + 2, s & 0xFFFF);
        }
        return wav;
    }

    private static void writeLe16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void writeLe32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }
}
