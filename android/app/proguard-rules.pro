# R8 rules for the release app (M14c), on top of AGP's proguard-android-optimize.txt and the rules each library ships
# (Room, Hilt, kotlinx.serialization, Navigation, WorkManager, Glance, DataStore, Tink, CameraX, ML Kit, Firebase,
# OkHttp, Coil: R8 reads them from their AARs and jars; build/outputs/mapping/release/configuration.txt has the lot).
# The rules here are the app's own: where it, or a library, reaches app classes by name. verifyReleaseR8Keeps
# (build-logic's R8KeepCheck, run by assembleRelease and bundleRelease) fails the build if any of them stops holding.
# docs/PERFORMANCE.md explains each.

# Crash reports from Play read through mapping.txt (uploaded with the bundle); keep the line numbers to map.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# kotlinx.serialization. The library's rules keep a @Serializable class's Companion and serializer(); these repeat
# them for the app's own classes, so a library or R8 change can't break what reads them by reflection: Navigation's
# type-safe routes look a route's serializer up from its class (KClass.serializer()), and the wire DTOs, Room
# converters and the licence report all decode through serializer().
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,InnerClasses,Signature
-if @kotlinx.serialization.Serializable class com.mwbm.clearlist.**
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class com.mwbm.clearlist.** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class com.mwbm.clearlist.** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# Room 3: RoomDatabase finds ClearlistDatabase_Impl by name (room3-runtime's own rule; repeated so the check above
# and this file say the same).
-keep class * extends androidx.room3.RoomDatabase { void <init>(); }

# WorkManager stores a worker's class name in its own database, which outlives an app update, and makes it with
# (Context, WorkerParameters): the name must never change between releases (the widget's periodic refresh).
-keep class com.mwbm.clearlist.** extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Glance: a placed widget's tap names its ActionCallback (actionRunCallback), made with <init>(); the receiver's
# GlanceAppWidget is recorded by class name in Glance's own store. Both survive updates, so their names stay.
-keep class com.mwbm.clearlist.** implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}
-keep class com.mwbm.clearlist.** extends androidx.glance.appwidget.GlanceAppWidget

# Tink needs nothing here: the secrets are sealed with an AES-GCM key held in the Android Keystore
# (KeystoreSecretKey, Tink's AndroidKeystore), so no Tink keyset is ever serialised or parsed, and Tink's own rules
# cover the rest (its -dontwarn for errorprone and javax annotations among them). DataStore's preferences file and
# Glance's state are protocol-buffers-lite messages read field by field by name: their libraries keep them, and
# verifyReleaseR8Keeps checks they did. CameraX and ML Kit are found through the manifest (their registrars), which
# aapt's generated rules and the libraries keep; the check covers those names too.
