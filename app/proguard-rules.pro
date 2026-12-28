# Keep AIDL interfaces and Shizuku UserService entry points
-keep class com.droiddesktop.launcher.shizuku.** { *; }
-keep class com.droiddesktop.launcher.shizuku.IDroidDesktopShellService { *; }
-keep class com.droiddesktop.launcher.shizuku.IDroidDesktopShellService$Stub { *; }
-keep class com.droiddesktop.launcher.shizuku.IDroidDesktopShellService$Stub$Proxy { *; }
-keep class com.droiddesktop.launcher.shizuku.DroidDesktopShellService { *; }

# Keep Shizuku & HiddenApiBypass
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class org.lsposed.hiddenapibypass.** { *; }

# Keep DataStore & Kotlin metadata
-keep class androidx.datastore.** { *; }
-keep class kotlin.Metadata { *; }

# Silence warnings for hidden Android framework reflection targets
-dontwarn android.os.ServiceManager
-dontwarn android.app.IActivityTaskManager**
-dontwarn android.hardware.input.**

# Keep reflection targets used by Android 13-17 window/input controllers
-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod
