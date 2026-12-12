# Keep SR TermHost application, security vault, engine, service, and ViewModel classes intact
-keep class com.example.** { *; }
-keepclassmembers class com.example.** { *; }

# Keep Android Jetpack Lifecycle / Room / Coroutines reflection members
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable
-keep class * extends androidx.room.RoomDatabase { *; }

# ==============================================================================
# Google Gson R8 / ProGuard Troubleshooting Rules
# Reference: https://github.com/google/gson/blob/main/Troubleshooting.md
# ==============================================================================
# Preserve Gson generic TypeToken subclasses, custom TypeAdapters, and factories
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keep class * extends com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer

# Prevent R8/ProGuard from stripping or breaking fields marked @SerializedName,
# preserve Gson's com.google.gson.internal reflection classes, and keep no-arg constructors
# intact to avoid sun.misc.Unsafe allocation injecting null into Kotlin non-null vals.
-keep @interface com.google.gson.annotations.SerializedName
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
    <init>();
}
-keep class com.google.gson.internal.** { *; }
-keepclassmembers class com.example.data.remote.** {
    <init>(...);
    <fields>;
    <methods>;
}
-dontwarn com.google.gson.**

# Firebase Realtime Database, Firestore, & Analytics model serialization keep rules
-keepclassmembers class * {
    @com.google.firebase.database.PropertyName <fields>;
    @com.google.firebase.database.PropertyName <methods>;
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.PropertyName <methods>;
}
-keep class com.google.firebase.database.** { *; }
-keep class com.google.firebase.analytics.** { *; }

-dontwarn kotlinx.coroutines.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
