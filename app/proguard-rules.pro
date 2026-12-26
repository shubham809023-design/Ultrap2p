# UltraP2P 2.0 ProGuard / R8 Rules

# Preserve Android Components declared in AndroidManifest
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.content.BroadcastReceiver

# Preserve Kotlin reflection & Coroutines service loading
-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# Preserve Protocol and Transfer data models
-keepclassmembers class com.ultrap2p.app.Protocol** { *; }
-keepclassmembers class com.ultrap2p.app.TcpTransport** { *; }

# Fast deterministic shrinking on mobile devices (skips iterative inlining loops while keeping full tree-shaking & resource shrinking)
-dontoptimize
