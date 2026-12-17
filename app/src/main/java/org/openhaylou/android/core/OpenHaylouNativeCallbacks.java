/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.core;

/**
 * Callback contract invoked from C++ `openhaylou_jni.cpp` when `libphon` emits outbound
 * RFCOMM/RCSP wire frames, state updates (including unsolicited 0x0E events), or OTA progress.
 */
public interface OpenHaylouNativeCallbacks {
    void onSendControlBytes(byte[] packet);

    void onSendRcspBytes(byte[] packet);

    void onStateUpdated(String stateKeyValueLines);

    void onOtaProgress(
        int phaseCode,
        int progressPermille,
        long transferredBytes,
        long totalBytes,
        String detail
    );

    default boolean onSendPhonGattBytes(byte[] packet) { return true; }

    default boolean onSendPhonOtaBytes(byte[] packet) { return true; }

    default void onRequestPhonCachedRead() {}
}
