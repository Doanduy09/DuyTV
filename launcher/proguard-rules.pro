# Proguard / R8 rules for DuyLauncher (Anti-Bloat: cắt giảm APK ~13.5MB -> ~3.5MB, bảo vệ 100% Entrypoints & Compose)
-keep class com.duytv.launcher.MainActivity { *; }
-keep class androidx.core.content.FileProvider { *; }

-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses

# Coil / OkHttp / Coroutines optional JVM warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
