# R8 rules for the release build (minifyEnabled true, R8 full mode, the AGP 8
# default). Libraries that ship their own consumer rules (Capacitor core,
# AndroidX, Compose, CameraX, Firebase, ML Kit, Kotlin coroutines) are not
# repeated here.
#
# For more details, see
#   https://developer.android.com/build/shrink-code

# --- Capacitor core -------------------------------------------------------
# Capacitor's consumer rules keep the plugin classes, but in @capacitor/android
# 8.5.0 they do not keep the annotation types that Capacitor reads by
# reflection. In full mode R8 then folds the cached @CapacitorPlugin
# annotation to null, and permission calls such as checkPermissions() crash
# (ionic-team/capacitor#8589). These are the rules added upstream in
# ionic-team/capacitor#8646, which no release includes yet. They are harmless
# once @capacitor/android ships them.
-keep @interface com.getcapacitor.annotation.** { *; }
-keep @interface com.getcapacitor.PluginMethod { *; }
-keep @interface com.getcapacitor.NativePlugin { *; }

# @ActivityCallback and @PermissionCallback methods are found by name through
# reflection (proposed upstream in ionic-team/capacitor#8657). Every plugin in
# this app is a public class, which Capacitor's own rules already keep in
# full; this covers callbacks declared on a non-public base class.
-keepclassmembers class * extends com.getcapacitor.Plugin {
    @com.getcapacitor.annotation.ActivityCallback <methods>;
    @com.getcapacitor.annotation.PermissionCallback <methods>;
}

# --- @capacitor/barcode-scanner (io.ionic.libs:ionbarcode-android) --------
# The scan parameters and the scan result travel to and from the scanner
# activity as Serializable Intent extras.
-keep class com.outsystems.plugins.barcode.model.** { *; }

# The plugin adds the scanner library with "@aar", so the library's own
# dependencies on Gson and on the newer JetBrains annotations are not on the
# classpath. The library only refers to them through annotations
# (@SerializedName, @VisibleForTesting), so nothing is missing at runtime.
-dontwarn com.google.gson.annotations.SerializedName
-dontwarn org.jetbrains.annotations.VisibleForTesting

# --- Crash reports --------------------------------------------------------
# Keep line numbers so Play Console can retrace stack traces with the mapping
# file that the Android Gradle plugin embeds in the app bundle.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
