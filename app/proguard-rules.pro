# DueWise Release R8 / ProGuard Rules

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Moshi & generated @JsonClass adapters
-keepclassmembers class * {
    @com.squareup.moshi.FromJson <methods>;
    @com.squareup.moshi.ToJson <methods>;
}
-keep @com.squareup.moshi.JsonClass class com.example.data.remote.** { *; }
-keepclassmembers class com.example.data.remote.** { *; }

# Retrofit service interfaces
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn okhttp3.**
-dontwarn retrofit2.**

# Room entities, DAOs, and TypeConverters
-keep class com.example.data.local.** { *; }
-keep class com.example.data.model.** { *; }
-keep class com.duewise.engine.models.** { *; }
