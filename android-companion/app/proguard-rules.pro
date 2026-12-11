# BandBox companion ProGuard rules (release is not minified yet).
# Protocol data classes must keep their field names for Gson.
-keep class com.lkjhg.bandbox.core.** { *; }

# Optional Xiaomi Wear SDK is accessed reflectively; keep its public surface if
# minification is ever enabled. (The AAR also ships its own proguard.txt.)
-keep class com.xiaomi.xms.wearable.** { *; }
-keep interface com.xiaomi.xms.wearable.** { *; }
-dontwarn com.xiaomi.xms.wearable.**
