#!/bin/bash
# build.sh <app/src/main/java> : compiles the real classes of the app with the harness.
set -e; cd "$(dirname "$0")"; A=$1; P=$A/me/zhanghai/android/files; CP=$(ls lib/*.jar | tr '\n' ':'); mkdir -p out stub/androidx/annotation
echo 'package androidx.annotation; public @interface NonNull {}' > stub/androidx/annotation/NonNull.java
javac -nowarn -cp "$CP" -d out stub/androidx/annotation/NonNull.java $A/com/hierynomus/smbj/auth/OmNtlmAuthenticator.java $A/com/hierynomus/smbj/security/OmSecurityProvider.java $A/com/hierynomus/smbj/share/FileAccessor.java
JAVA_OPTS=-Xmx600m ${KOTLINC:-kotlinc} -nowarn -cp "out:$CP" -d out src/Harness.kt $P/provider/smb/client/FileByteChannel.kt $P/provider/common/{AbstractFileByteChannel,ForceableChannel,FutureExtensions,ByteBufferExtensions}.kt $P/util/{ThrowableExtensions,AutoCloseableExtensions}.kt
