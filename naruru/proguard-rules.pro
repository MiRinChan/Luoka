# Keep JNI entry points, script RPC callbacks, and Android Manifest components intact
# while allowing R8 to tree-shake unused first-party and library code.
-keep class io.github.libreluoka.naruru.scripts.PocketPyBridge { *; }
-keep interface io.github.libreluoka.naruru.scripts.ScriptRpcCallback { *; }
-keepclassmembers class * implements io.github.libreluoka.naruru.scripts.ScriptRpcCallback { *; }
-keepclassmembers class io.github.libreluoka.naruru.SystemEnvironment {
    native <methods>;
}
-keepclassmembers class io.github.libreluoka.naruru.WirelessAdbPairing {
    native <methods>;
}
-keep class moe.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
