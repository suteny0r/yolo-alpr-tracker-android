# ALPR Tracker ProGuard Rules

# Keep native methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep DetectionResult class (created from JNI)
-keep class com.alpr.tracker.DetectionResult { *; }
-keep class com.alpr.tracker.NativeLib { *; }

# CameraX
-keep class androidx.camera.** { *; }

# Keep Kotlin metadata
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
