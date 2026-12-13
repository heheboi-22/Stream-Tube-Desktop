# Readable stack traces in crash reports.
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-renamesourcefileattribute SourceFile

# NewPipe Extractor parses YouTube with reflection-heavy libraries (Rhino for the
# signature/n-parameter deobfuscation, protobuf for some requests). Keep them whole.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class com.google.protobuf.** { *; }
-keep class org.ocpsoft.prettytime.i18n.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.**
-dontwarn javax.annotation.**
-dontwarn edu.umd.cs.findbugs.annotations.**

# jsoup / nanojson are used through normal calls; nothing extra to keep.
-dontwarn org.jsoup.**

# kotlinx.serialization: keep generated serializers of the app's @Serializable classes.
-keepclassmembers class com.streamtube.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.streamtube.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.streamtube.app.**$$serializer { *; }

# Navigation routes are @Serializable objects/classes looked up by name.
-keep class com.streamtube.app.ui.*Route { *; }
-keep class com.streamtube.app.ui.*Route$* { *; }

# WorkManager instantiates workers by class name.
-keep class com.streamtube.app.download.DownloadWorker { <init>(...); }

-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
