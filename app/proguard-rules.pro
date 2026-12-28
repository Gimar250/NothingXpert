# Xposed entry point
-keep class com.nothingxpert.HookEntry { *; }
-keep class com.nothingxpert.hooks.** { *; }
-keep class com.nothingxpert.XPrefs { *; }
-keep class com.nothingxpert.RemotePrefProvider { *; }
-keep class com.nothingxpert.RefreshRateBootReceiver { *; }
-keep class com.nothingxpert.GlyphNotificationService { *; }

# Xposed API (compileOnly)
-dontwarn de.robv.android.xposed.**

# RemotePreferences
-keep class com.crossbowffs.remotepreferences.** { *; }

# Nothing Glyph SDK
-keep class com.nothing.ketchum.** { *; }
-dontwarn com.nothing.ketchum.**

# ML Kit Subject Segmentation
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
