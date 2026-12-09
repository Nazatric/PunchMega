# Keep generated serialization adapters and annotations used by typed navigation.
-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature
-keepclassmembers class ** {
    @kotlinx.serialization.Serializable <fields>;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class **$$serializer { *; }
-keepclassmembers class **$Companion { kotlinx.serialization.KSerializer serializer(...); }

# Room's generated implementations and persisted model metadata.
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class **_Impl { *; }

# Network libraries retain their own consumer rules; preserve optional metadata.
-dontwarn okhttp3.**
-dontwarn okio.**
-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod

# Android entry points are also kept by the manifest merger.
-keep class * extends android.app.Service { *; }
-keep class * extends android.content.BroadcastReceiver { *; }
