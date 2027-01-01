-dontwarn java.lang.management.**
-dontwarn javax.**
-dontwarn org.slf4j.**
-dontwarn com.google.mediapipe.**
-dontwarn com.google.auto.value.**
# called from MediaPipe's native code, and read by name by protobuf
-keep class com.google.mediapipe.framework.** { *; }
-keep class com.google.mediapipe.tasks.** { *; }
# finds the class that uses it by walking up the stack: shrunk, it throws, and no hand is ever found
-keep class com.google.common.flogger.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# started by name in a process of Shizuku
-keep class com.hypermagic.clear.Shell { <init>(...); }
