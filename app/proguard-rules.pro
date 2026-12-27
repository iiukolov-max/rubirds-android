# Keep generic signatures, annotations, and enclosing metadata required by Retrofit,
# Kotlin coroutines (suspend Continuation<T>), and kotlinx.serialization under R8 Full Mode.
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault

# Retrofit 2 + R8 Full Mode (official rules + explicit RuBirdsApi preservation)
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1> { *; }
-keep interface ru.rubirds.app.data.remote.RuBirdsApi { *; }
-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}
-dontwarn retrofit2.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn kotlin.Unit

# kotlinx.serialization + API DTOs
-keepattributes *Annotation*
-keep class kotlinx.serialization.** { *; }
-keepclassmembers class kotlinx.serialization.** { *; }
-keep,includedescriptorclasses class ru.rubirds.app.data.remote.dto.** { *; }
-keepclassmembers class ru.rubirds.app.data.remote.dto.** { *; }
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# Native / map libraries
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# JNI symbols used by the experimental TinyASR build.
-keep class ru.rubirds.app.voice.TinyAsrNative { native <methods>; }
