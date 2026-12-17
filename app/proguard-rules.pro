# Preserve JNI entrypoints, Zero-PII OTA logger, and native callback interface + implementations
-keep class org.openhaylou.android.core.OpenHaylouNativeBridge { *; }
-keep class org.openhaylou.android.core.OpenHaylouOtaLog { *; }
-keep interface org.openhaylou.android.core.OpenHaylouNativeCallbacks { *; }
-keep class * implements org.openhaylou.android.core.OpenHaylouNativeCallbacks {
    public void onSendControlBytes(byte[]);
    public void onSendRcspBytes(byte[]);
    public void onStateUpdated(java.lang.String);
    public void onOtaProgress(int, int, long, long, java.lang.String);
    public boolean onSendPhonGattBytes(byte[]);
    public boolean onSendPhonOtaBytes(byte[]);
    public void onRequestPhonCachedRead();
}
