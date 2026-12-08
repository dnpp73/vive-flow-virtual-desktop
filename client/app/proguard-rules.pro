# Preserve JNI bridge entry points and native upcall targets
-keep @org.dnpp.viveflowdesktop.KeepForJni class *
-keepclassmembers class * {
    @org.dnpp.viveflowdesktop.KeepForJni <methods>;
    @org.dnpp.viveflowdesktop.KeepForJni <fields>;
    @org.dnpp.viveflowdesktop.KeepForJni <init>(...);
}

# Preserve any native method signatures across app & Wave SDK
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Preserve HTC Wave VR SDK classes and JNI reflection surfaces
-keep class com.htc.vr.** { *; }
-dontwarn com.htc.vr.**
