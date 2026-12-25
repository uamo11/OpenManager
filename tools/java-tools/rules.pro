# Only what JavaToolsImpl reaches is left. Names stay, and nothing is optimized, as in the app.
-dontobfuscate
-dontoptimize
-ignorewarnings
-dontwarn **
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*
-keep class me.zhanghai.android.files.javatools.JavaToolsImpl { public <init>(); }
# D8 creates these by their name.
-keep class com.android.tools.r8.threading.** { *; }
-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }
