-dontwarn android.media.**

# JNI resolves these exact class and method names from native code.
-keep class com.freetushkan.revocal.audio.UvrNative { *; }
-keep class com.freetushkan.revocal.audio.NativeSeparationResult { *; }

# JNI calls this SAM callback by method name from native code.
-keep interface com.freetushkan.revocal.audio.NativeProgressListener { *; }
-keepclassmembers class * implements com.freetushkan.revocal.audio.NativeProgressListener {
    public boolean onProgress(float);
}

# Preserve useful source locations in minified release crash traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
