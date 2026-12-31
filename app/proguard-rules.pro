# Gson reflection on data models
-keep class com.deepassist.data.** { *; }
-keepattributes Signature
-keepattributes *Annotation*

-dontwarn okhttp3.**
-dontwarn okio.**

# Read from and written to JSON by field name
-keep class com.deepassist.agent.Shortcut { *; }
-keep class com.deepassist.agent.ShortcutStore$* { *; }

# Called from Rust and C++ by name
-keep class com.deepassist.speech.TinyAsrNative { *; }
-keep class ai.onnxruntime.** { *; }

# Class names in the on-device log stay readable
-keepnames class com.deepassist.**
-keepattributes SourceFile,LineNumberTable
-keepnames class * extends java.lang.Throwable

# ML Kit makes these from names in the manifest
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
