# Manifest components (MainActivity, MediaListener, ConfigReceiver) are kept by AAPT rules.
# OkHttp, Okio, Tink and kotlinx-coroutines ship their own consumer rules inside their jars.
# Tink's compile-time annotations are not part of the APK.
-dontwarn com.google.errorprone.annotations.**
