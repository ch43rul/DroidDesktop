# Keep UID 2000 local daemon entry point (loaded by app_process from base.apk)
-keep class com.droiddesktop.launcher.daemon.** { *; }

# Keep libadb-android, SPAKE2 native JNI, Conscrypt, sun-security-android & HiddenApiBypass
-keep class io.github.muntashirakon.adb.** { *; }
-keep class io.github.muntashirakon.crypto.spake2.** { *; }
-keep class android.sun.security.** { *; }
-keep class android.sun.misc.** { *; }
-keep class org.conscrypt.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn android.sun.**
-dontwarn org.apache.harmony.**
-dontwarn com.android.org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn io.github.muntashirakon.**

# Keep DataStore & Kotlin metadata
-keep class androidx.datastore.** { *; }
-keep class kotlin.Metadata { *; }

# Silence warnings for hidden Android framework reflection targets
-dontwarn android.os.ServiceManager
-dontwarn android.app.IActivityManager**
-dontwarn android.app.IActivityTaskManager**
-dontwarn android.app.IApplicationThread
-dontwarn android.app.ProfilerInfo
-dontwarn android.hardware.input.**

# Keep reflection targets used by Android 13-17 window/input controllers
-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod
