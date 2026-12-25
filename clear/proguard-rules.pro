-dontwarn java.lang.management.**
-dontwarn javax.**
-dontwarn org.slf4j.**
-dontwarn com.google.mediapipe.**
-dontwarn com.google.auto.value.**
# called from MediaPipe's native code, and read by name by protobuf
-keep class com.google.mediapipe.framework.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
