# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Native methods
# https://www.guardsquare.com/en/products/proguard/manual/examples#native
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# App
-keep class me.zhanghai.android.files.** implements androidx.appcompat.view.CollapsibleActionView { *; }
-keep class me.zhanghai.android.files.provider.common.ByteString { *; }
-keep class me.zhanghai.android.files.provider.linux.syscall.** { *; }
-keepnames class * extends java.lang.Exception
# For Class.getEnumConstants()
-keepclassmembers enum * {
    public static **[] values();
}
-keepnames class me.zhanghai.android.files.** implements android.os.Parcelable

# Apache FtpServer
-keepclassmembers class * implements org.apache.mina.core.service.IoProcessor {
    public <init>(java.util.concurrent.ExecutorService);
    public <init>(java.util.concurrent.Executor);
    public <init>();
}

# Bouncy Castle
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }

# SMBJ
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
-dontwarn sun.security.x509.X509Key

# SMBJ-RPC
-dontwarn java.rmi.UnmarshalException

# CVE-2024-52046: Prohibit and eliminate unsafe Java ObjectSerialization classes in MINA
-dontwarn org.apache.mina.filter.codec.serialization.**
-assumenosideeffects class org.apache.mina.filter.codec.serialization.** {
    *;
}

# om-vault JNI: native methods and the progress callback called by name from Rust.
-keep class me.zhanghai.android.files.vault.OmVaultNative { *; }
-keep interface me.zhanghai.android.files.vault.OmVaultNative$ProgressListener { *; }

# AxmlIdMapRepair.normalizeAttributeLayout reaches these package-private ARSCLib members by reflection.
-keepclassmembers class com.reandroid.arsc.chunk.xml.ResXmlElement { *** getStartElement(); }
-keepclassmembers class com.reandroid.arsc.chunk.xml.ResXmlStartElement {
    *** getAttributeStart();
    *** getAttributeUnitSize();
}

# --- OpenManager: R8 shrinks the libraries only ---
# OpenManager's own code is kept whole: Rust and C call it back by name (extractor, walker, vault,
# dav1d), and it uses reflection on itself and on the framework. Names stay as they are (crash logs
# from users stay readable) and nothing is optimized: only unused library code goes.
-dontobfuscate
-dontoptimize
-ignorewarnings
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*
-keep class me.zhanghai.android.files.** { *; }
-keep interface me.zhanghai.android.files.** { *; }
-keep class com.termux.** { *; }
# Patched library classes compiled from this app's sources.
-keep class androidx.media3.decoder.av1.** { *; }
# dav1d_jni.cc reads and writes the decoder buffers' fields and methods by name.
-keep class androidx.media3.decoder.** { *; }
-keep class androidx.appcompat.app.AppCompatDelegateCompat { *; }
-keep class androidx.appcompat.widget.FixPaddingListPopupWindow { *; }
-keep class androidx.swiperefreshlayout.widget.ThemedSwipeRefreshLayout { *; }
-keep class com.google.android.material.appbar.OnWindowInsetChangedAppBarLayout { *; }
-keep class at.bitfire.dav4jvm.DavResourceAccessor { *; }
-keep class com.hierynomus.smbj.share.FileAccessor { *; }
-keep class com.hierynomus.smbj.share.ShareAccessor { *; }
-keep class net.schmizz.sshj.sftp.RemoteFileAccessor { *; }
-keep class rikka.shizuku.ShizukuProcessFactory { *; }
# Reverse-engineering libraries: reflection, templates and classes named in strings.
-keep class com.reandroid.** { *; }
-keep class com.android.tools.smali.** { *; }
-keep class org.antlr.** { *; }
-keep class org.stringtemplate.** { *; }
-keep class com.android.apksig.** { *; }
# Editor, SMB1 and smbj's event bus (handlers are found by their annotation).
-keep class io.github.rosemoe.** { *; }
-keep class jcifs.** { *; }
-keep class net.engio.** { *; }
-keepclassmembers class * {
    @net.engio.mbassy.listener.Handler *;
}
# SSH: algorithms are created from factories that name them.
-keep class net.schmizz.** { *; }
-keep class com.hierynomus.sshj.** { *; }

# D8 (JAR to DEX): what the app calls, and what it creates by its name.
-keep class com.android.tools.r8.D8 { public static void run(com.android.tools.r8.D8Command); }
-keep class com.android.tools.r8.threading.** { *; }
-keepclassmembers enum com.android.tools.r8.** { public static **[] values(); public static ** valueOf(java.lang.String); }
-dontwarn com.android.tools.r8.**
-dontwarn com.googlecode.**
-dontwarn org.benf.cfr.**
-dontwarn org.objectweb.asm.**
