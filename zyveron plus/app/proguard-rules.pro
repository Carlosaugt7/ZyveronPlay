-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.vortexmax.app.data.** { *; }
-dontwarn org.schabi.newpipe.**
-keep class org.schabi.newpipe.** { *; }
-dontwarn java.beans.**
-dontwarn org.mozilla.javascript.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn com.grack.nanojson.**
-keep class com.grack.nanojson.** { *; }
-dontwarn org.jsoup.**
-keep class org.jsoup.** { *; }
-dontwarn com.google.protobuf.**
-keep class com.google.protobuf.** { *; }
-dontwarn javax.script.**
-keep class com.google.firebase.** { *; }
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
