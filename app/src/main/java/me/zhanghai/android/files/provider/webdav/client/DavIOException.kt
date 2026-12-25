/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import at.bitfire.dav4jvm.exception.DavException
import java.io.IOException

class DavIOException(cause: IOException) : DavException(cause.message ?: "", cause) {
    override val cause: Throwable
        get() = super.cause!!
}

/** The server redirects to an address that does not get the password unless the user says so. */
class RedirectedSignInException(message: String, cause: Throwable) : DavException(message, cause)

fun IOException.toDavException(): DavIOException = DavIOException(this)
