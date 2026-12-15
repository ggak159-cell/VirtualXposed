# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in /Users/lody/Desktop/Android/sdk/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Add any project specific keep options here:

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

-keepclassmembers class com.lody.virtual.sandxposed.backend.LsplantNative {
    private static native <methods>;
}
-keepclassmembers class com.lody.virtual.sandxposed.backend.LsplantXposedBridge$* {
    public java.lang.Object callback(java.lang.Object[]);
}
-keepclassmembers class com.lody.virtual.sandxposed.backend.LsplantXposedBridge$ArtCompatibilityProbe {
    public static int *(int);
}

