# Keep JNI entry points, callbacks, and models
-keep class com.bitperfect.usbbridge.nativebridge.** { *; }
-keep interface com.bitperfect.usbbridge.nativebridge.** { *; }
-keep class * implements com.bitperfect.usbbridge.nativebridge.NativeIsoThreadListener {
    void onIsoThreadStarted(int);
}

# Keep Shizuku UserService (loaded out-of-process under uid=2000 via app_process) & AIDL stubs
-keep class com.bitperfect.usbbridge.shizuku.** { *; }
-keep interface com.bitperfect.usbbridge.shizuku.** { *; }

# Keep Shizuku SDK / Provider classes
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# Keep AccessibilityService for physical volume key takeover
-keep class com.bitperfect.usbbridge.service.VolumeKeyAccessibilityService { *; }
