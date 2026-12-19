# R8 rules for the release and qa builds (#136). First hardening pass: shrink and optimise the
# libraries, keep the app's own classes whole. Most libraries here (LiteRT-LM, MediaPipe, ML Kit,
# Tink) reach Java from native code or load classes by name, and the app sets a LiteRT-LM flag by
# reflection (GemmaSpeculativeFlag), so those packages are kept whole too. Tighten later only with
# a phone run of the qa build after each step.

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable,Exceptions
# Readable stack traces in the activity log and crash reports; names stay in a mapping file anyway.
-renamesourcefileattribute SourceFile

# The app itself: Room entities and DAOs, @Serializable classes, AppFunctions, the GGUF JNI bridge
# (native methods and the GgufTokenSink callbacks onBytes/onTruncated found by name from C++).
-keep class dev.lattice.edge.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# On-device runtimes with native code or reflection.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-keep class com.google.crypto.tink.** { *; }

# kotlinx.serialization: generated serializers are found through the companion.
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# Optional annotation and platform classes some libraries refer to but never load on Android.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.auto.value.**
-dontwarn com.google.j2objc.annotations.**
# MediaPipe's profiler and graph-template APIs name protos that the published tasks jars leave out;
# the app never calls them (known MediaPipe packaging gap).
-dontwarn com.google.mediapipe.proto.CalculatorProfileProto$CalculatorProfile
-dontwarn com.google.mediapipe.proto.GraphTemplateProto$CalculatorGraphTemplate
