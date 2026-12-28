# Rust and the C++ libraries look these up by name. Without one of them the app builds fine and then crashes,
# for example in the first call, so try calls and unusual files after changing anything here.
-keep class app.ketchi.** { *; }
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
-keep class org.videolan.** { *; }
-keepattributes *Annotation*,InnerClasses,Signature,SourceFile,LineNumberTable
-dontobfuscate
-dontwarn org.videolan.**
-dontwarn org.webrtc.**
-dontwarn org.jni_zero.JniZeroJni
