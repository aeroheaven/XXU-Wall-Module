# Keep Xposed entry point
-keep class me.yourschool.wall.entry.** { *; }

# Keep reflection targets
-keepnames class mqq.manager.** { *; }
-keepnames class com.tencent.qqnt.kernel.nativeinterface.** { *; }
