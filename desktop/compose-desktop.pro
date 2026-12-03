# Keep names/members involved in native calls, reflection and service loading.
-keep class com.niefigger.wptoolkit.generator.warp.WindowsCiadpiDll { *; }
-keep class com.niefigger.wptoolkit.generator.warp.WindowsCiadpiDll$Companion { *; }
-keepclasseswithmembers,includedescriptorclasses class * {
    native <methods>;
}

# Native JNA callbacks, structures and exported interface method names.
-keep class com.sun.jna.** { *; }
# JCA provider service names and Conscrypt's JNI registration.
-keep class org.conscrypt.** { *; }
# Skia/Skiko native bindings and callbacks.
-keep class org.jetbrains.skia.** { *; }
-keep class org.jetbrains.skiko.** { *; }

# Keep BC API links intact: the portable staging task restores the original
# signed bcprov JAR rather than shipping the rewritten ProGuard output.
-keep class org.bouncycastle.** { *; }

# Dispatchers.Main is located via ServiceLoader at runtime.
-keep class kotlinx.coroutines.swing.** { *; }
-keep class * implements kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keep class * implements kotlinx.coroutines.CoroutineExceptionHandler { *; }

# OkHttp can discover alternative TLS providers at runtime. Android and
# optional JVM provider implementations are not part of the Windows package.
-dontwarn android.**
-dontwarn dalvik.**
-dontwarn com.android.org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.bouncycastle.tls.**

# OkHttp includes Native Image build-time substitutions. WP Toolkit ships
# a regular Temurin JVM, so these optional GraalVM APIs are never used.
-dontwarn org.graalvm.nativeimage.hosted.**
-dontwarn com.oracle.svm.core.annotate.**

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable
