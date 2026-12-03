# Keep SR TermHost application, security vault, engine, service, and ViewModel classes intact
-keep class com.example.** { *; }
-keepclassmembers class com.example.** { *; }

# Keep Android Jetpack Lifecycle / Room / Coroutines reflection members
-keepattributes Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-keep class * extends androidx.room.RoomDatabase { *; }
-dontwarn kotlinx.coroutines.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
