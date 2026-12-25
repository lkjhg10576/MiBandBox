# BandBox companion ProGuard/R8 rules (release runs R8 in full mode).

# --- Gson-reflected model classes -------------------------------------------
# These classes are (de)serialized reflectively by Gson; field names are the
# wire/disk keys (cache entries, backup index.json), so ignore obfuscation and
# keep all fields (R8 full mode only keeps attributes/fields it can see used).
# -keep class com.lkjhg.bandbox.core.** { *; } previously kept the whole core
# package (including the debug mock transport); replaced with targeted keeps.
-keep class com.lkjhg.bandbox.feature.feeds.StockRepository$CachedStock { <fields>; }
-keep class com.lkjhg.bandbox.feature.feeds.FxRepository$CachedFx { <fields>; }
# 热搜缓存同样走 Gson 反射：items 的泛型 List<HotEntry> 被 R8 降成裸 ArrayList 后，
# 反序列化元素是 LinkedTreeMap，切换来源读缓存时 UI 取 rank/title 抛 ClassCastException 闪退。
-keep class com.lkjhg.bandbox.feature.feeds.HotRepository$CachedHot { <fields>; }
-keep class com.lkjhg.bandbox.feature.feeds.HotEntry { <fields>; }
-keep class com.lkjhg.bandbox.feature.feeds.FeedProtocol$StockItem { <fields>; }
-keep class com.lkjhg.bandbox.feature.feeds.FeedProtocol$FxItem { <fields>; }
-keep class com.lkjhg.bandbox.feature.backup.BackupEntry { <fields>; }
-keep class com.lkjhg.bandbox.feature.backup.BackupStore$BackupIndexFile { <fields>; <init>(); }

# --- Optional Xiaomi Wear SDK ----------------------------------------------
# The AAR is accessed reflectively (Class.forName / getMethod) from
# XiaomiWearSdkBridge. The AAR ships its own consumer keep rules; keep the
# public surface here too as a safety net.
-keep class com.xiaomi.xms.wearable.** { *; }
-keep interface com.xiaomi.xms.wearable.** { *; }
-dontwarn com.xiaomi.xms.wearable.**
