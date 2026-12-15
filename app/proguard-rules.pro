# Android uses the LuaJ VM directly, without the desktop JSR-223 adapter.
-keep class org.luaj.** { *; }
-keep class lua { *; }
-keep class luac { *; }
-keep class luajc { *; }
-keep class luajc$* { *; }
-dontwarn javax.script.**
-dontwarn org.apache.bcel.**
