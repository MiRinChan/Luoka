# Keep first-party manager classes, JNI entry points, and Android components intact
# while allowing R8 to tree-shake unused AndroidX / Compose / Coroutines library code.
-keep class io.github.libreluoka.naruru.** { *; }

-keep class io.github.libreluoka.naruru.scripts.PocketPyBridge { *; }
-keep interface io.github.libreluoka.naruru.scripts.ScriptRpcCallback { *; }
-keepclassmembers class * implements io.github.libreluoka.naruru.scripts.ScriptRpcCallback { *; }
