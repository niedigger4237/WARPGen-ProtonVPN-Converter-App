# JNI uses exported Java_com_niefigger_wptoolkit_* symbols.
# Retain the native entry point class and descriptors, including its companion.
-keep,includedescriptorclasses class com.niefigger.wptoolkit.generator.warp.NativeByeDpi {
    native <methods>;
}
-keepclassmembers,includedescriptorclasses class com.niefigger.wptoolkit.generator.warp.NativeByeDpi$Companion {
    native <methods>;
}

# ViewModelProvider obtains these constructors reflectively.
-keepclassmembers class com.niefigger.wptoolkit.ConverterActivity$FileState {
    public <init>();
}
-keepclassmembers class com.niefigger.wptoolkit.generator.warp.AndroidWarpViewModel {
    public <init>(android.app.Application);
}

# Keep useful source locations in release stack traces.
-keepattributes SourceFile,LineNumberTable

# GoMobile binding classes are looked up by JNI.
-keep class com.niefigger.wptoolkit.nativecore.nfprobe.** { *; }
-keep class go.** { *; }

-keep class com.niefigger.wptoolkit.nativecore.nfprobeliteapi.** { *; }
