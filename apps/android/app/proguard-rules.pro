# Google's code scanner finds these by name and calls their empty constructor, which R8 no longer keeps by itself (AGP 9).
# Without this, "Scan the code" crashes in release builds only.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
