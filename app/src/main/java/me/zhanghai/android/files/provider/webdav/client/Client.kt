/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import android.os.SystemClock
import java8.nio.file.Path as Java8Path
import okhttp3.Response as OkHttpResponse
import at.bitfire.dav4jvm.DavCollection
import at.bitfire.dav4jvm.DavResource
import at.bitfire.dav4jvm.HttpUtils
import at.bitfire.dav4jvm.Property
import at.bitfire.dav4jvm.Response
import at.bitfire.dav4jvm.UrlUtils
import at.bitfire.dav4jvm.exception.ConflictException
import at.bitfire.dav4jvm.exception.DavException
import at.bitfire.dav4jvm.exception.ForbiddenException
import at.bitfire.dav4jvm.exception.HttpException
import at.bitfire.dav4jvm.exception.NotFoundException
import at.bitfire.dav4jvm.exception.PreconditionFailedException
import at.bitfire.dav4jvm.exception.ServiceUnavailableException
import at.bitfire.dav4jvm.exception.UnauthorizedException
import at.bitfire.dav4jvm.property.webdav.CreationDate
import at.bitfire.dav4jvm.property.webdav.GetContentLength
import at.bitfire.dav4jvm.property.webdav.GetLastModified
import at.bitfire.dav4jvm.property.webdav.ResourceType
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit
import java8.nio.channels.SeekableByteChannel
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.okHttpClient
import me.zhanghai.android.files.cloud.OmCloud
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedOutputStream
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import me.zhanghai.android.files.provider.webdav.toFileSystemException
import me.zhanghai.android.files.util.localizedText
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Route

// See also https://github.com/miquels/webdavfs/blob/master/fuse.go
object Client {
    private val FILE_PROPERTIES = arrayOf(
        ResourceType.NAME,
        CreationDate.NAME,
        GetContentLength.NAME,
        GetLastModified.NAME
    )

    @Volatile
    lateinit var authenticator: Authenticator

    private val clients = mutableMapOf<Authority, OkHttpClient>()

    private val redirects = mutableMapOf<Authority, ServerRedirect>()

    private val collectionMemberCache = Collections.synchronizedMap(WeakHashMap<Path, Response>())

    @Throws(IOException::class)
    private fun getClient(authority: Authority): OkHttpClient {
        val isCloud = OmCloud.isOwn(authority)
        if (isCloud) OmCloud.ensureRunning(authority)
        synchronized(clients) {
            var client = clients[authority]
            if (client == null) {
                val authenticatorInterceptor =
                    OkHttpAuthenticatorInterceptor(authenticator, authority, getRedirect(authority))
                client = okHttpClient.newBuilder()
                    // Turn off follow redirects for PROPFIND.
                    .followRedirects(false)
                    .cookieJar(MemoryCookieJar())
                    .addNetworkInterceptor(authenticatorInterceptor)
                    .authenticator(authenticatorInterceptor)
                    // It answers to an upload when the cloud drive has the whole file.
                    .apply { if (isCloud) readTimeout(30, TimeUnit.MINUTES) }
                    .build()
                clients[authority] = client
            }
            return client
        }
    }

    private fun getRedirect(authority: Authority): ServerRedirect =
        synchronized(redirects) {
            redirects.getOrPut(authority) { ServerRedirect { SystemClock.elapsedRealtime() } }
        }

    /**
     * Runs [block] on the resource of [path], at the address the server redirects to if it is
     * known. dav4jvm follows the redirects of the requests that only read; [isWrite] is for the
     * others, that need to know the address before they are sent.
     */
    @Throws(DavException::class, IOException::class)
    private fun <R> request(
        path: Path,
        isWrite: Boolean = false,
        isListing: Boolean = false,
        block: (OkHttpClient, HttpUrl) -> Pair<R, DavResource>
    ): R {
        val client = getClient(path.authority)
        val redirect = getRedirect(path.authority)
        val isTrusted = authenticator.getAuthentication(path.authority) is RedirectedAuthentication
        if ((isWrite || (isTrusted && !isListing)) && !redirect.isKnown(path.url)) {
            findRedirect(client, redirect, path)
        }
        val url = redirect.resolve(path.url)
        return try {
            runAt(client, redirect, path, url, isListing, block)
        } catch (e: IOException) {
            // The server is no longer where it was: ask for its address again.
            if (url == path.url || !e.isConnectFailure) throw e
            redirect.forget()
            if (isWrite) findRedirect(client, redirect, path)
            runAt(client, redirect, path, redirect.resolve(path.url), isListing, block)
        }
    }

    private fun <R> runAt(
        client: OkHttpClient,
        redirect: ServerRedirect,
        path: Path,
        url: HttpUrl,
        isListing: Boolean,
        block: (OkHttpClient, HttpUrl) -> Pair<R, DavResource>
    ): R {
        val (result, resource) = block(client, url)
        if (isListing) redirect.found(path.url, resource.location)
        return result
    }

    /** Asks for the folder of [path], only to see where the server sends the request to. */
    @Throws(IOException::class)
    private fun findRedirect(client: OkHttpClient, redirect: ServerRedirect, path: Path) {
        val url = path.url.resolve("./") ?: path.url
        val resource = DavResource(client, url)
        try {
            resource.propfind(0, ResourceType.NAME) { _, _ -> }
        } catch (e: DavException) {
            // The request that follows tells what is wrong, if anything.
        }
        redirect.found(url, resource.location)
    }

    private val IOException.isConnectFailure: Boolean
        get() = this is ConnectException || this is NoRouteToHostException ||
            this is UnknownHostException || this is SSLHandshakeException ||
            this is SSLPeerUnverifiedException ||
            // Not while waiting for an answer: the server may have done what was asked.
            (this is SocketTimeoutException && message?.contains("connect") == true)

    /** Explains a refused sign-in at an address of another domain. */
    private fun DavException.withRedirect(path: Path, resource: DavResource): DavException {
        val host = resource.location.host
        val isOtherDomain =
            !UrlUtils.hostToDomain(host).equals(UrlUtils.hostToDomain(path.url.host), true)
        return if (this is UnauthorizedException && isOtherDomain &&
            authenticator.getAuthentication(path.authority).let {
                it is PasswordAuthentication || it is AccessTokenAuthentication
            }
        ) {
            RedirectedSignInException(
                localizedText(
                    R.string.om_webdav_redirect_not_trusted_format,
                    "The server redirects to %1\$s, which did not get the password.", host
                ), this
            )
        } else {
            this
        }
    }

    @Throws(DavException::class)
    fun makeCollection(path: Path) {
        try {
            request(path, isWrite = true) { client, url ->
                DavResource(client, url).let { it.mkCol(null) {} to it }
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(DavException::class)
    fun makeFile(path: Path) {
        try {
            request(path, isWrite = true) { client, url ->
                DavResource(client, url).let { it.putCompat().close() to it }
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(DavException::class)
    fun delete(path: Path) {
        try {
            request(path, isWrite = true) { client, url ->
                DavResource(client, url).let { it.delete {} to it }
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }
        collectionMemberCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(DavException::class)
    fun move(source: Path, target: Path) {
        if (source.authority != target.authority) {
            throw IOException("Paths aren't on the same authority")
        }
        try {
            request(source, isWrite = true) { client, url ->
                val targetUrl = getRedirect(source.authority).resolve(target.url)
                DavResource(client, url).let { it.move(targetUrl, false) {} to it }
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }
        collectionMemberCache -= source
        collectionMemberCache -= target
        LocalWatchService.onEntryDeleted(source as Java8Path)
        LocalWatchService.onEntryCreated(target as Java8Path)
    }

    @Throws(DavException::class)
    fun get(path: Path): InputStream =
        try {
            request(path) { client, url ->
                DavResource(client, url).let { it.getCompat("*/*", null) to it }
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }

    /** The answer to a request for the file from [offset] on: 206, or 200 if the server has no ranges. */
    @Throws(DavException::class)
    fun getFrom(path: Path, offset: Long): OkHttpResponse =
        try {
            request(path) { client, url ->
                DavResource(client, url).let { it.getFromCompat(offset) to it }
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }

    @Throws(DavException::class)
    fun findCollectionMembers(path: Path): List<Path> =
        try {
            request(path, isListing = true) { client, url ->
                val collection = DavCollection(client, url)
                val members = mutableListOf<Path>()
                try {
                    collection.propfind(1, *FILE_PROPERTIES) { response, relation ->
                        if (relation != Response.HrefRelation.MEMBER) {
                            return@propfind
                        }
                        members += path.resolve(response.hrefName())
                            .also {
                                if (response.isSuccess()) {
                                    collectionMemberCache[it] = response
                                }
                            }
                    }
                } catch (e: DavException) {
                    throw e.withRedirect(path, collection)
                }
                members to collection
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }

    @Throws(DavException::class)
    fun findPropertiesOrNull(path: Path, noFollowLinks: Boolean): Response? =
        try {
            findProperties(path, noFollowLinks)
        } catch (e: NotFoundException) {
            null
        } catch (e: IOException) {
            throw e.toDavException()
        }

    // TODO: Support noFollowLinks.
    @Throws(DavException::class)
    fun findProperties(path: Path, noFollowLinks: Boolean): Response {
        synchronized(collectionMemberCache) {
            collectionMemberCache.remove(path)?.let { return it }
        }
        try {
            return request(path, isListing = true) { client, url ->
                val resource = DavResource(client, url)
                try {
                    findProperties(resource, *FILE_PROPERTIES) to resource
                } catch (e: DavException) {
                    throw e.withRedirect(path, resource)
                }
            }
        } catch (e: IOException) {
            throw e.toDavException()
        }
    }

    @Throws(DavException::class, IOException::class)
    internal fun findProperties(resource: DavResource, vararg properties: Property.Name): Response {
        var responseRef: Response? = null
        resource.propfind(0, *properties) { response, relation ->
            if (relation != Response.HrefRelation.SELF) {
                return@propfind
            }
            if (responseRef != null) {
                throw DavException("Duplicate response for self")
            }
            responseRef = response
        }
        val response = responseRef ?: throw DavException("Couldn't find a response for self")
        response.checkSuccess()
        return response
    }

    @Throws(DavException::class)
    fun openByteChannel(path: Path, isAppend: Boolean): SeekableByteChannel {
        try {
            val (resource, patchSupport) = request(path) { client, url ->
                DavResource(client, url).let { it to it.getPatchSupport() to it }
            }
            return NotifyEntryModifiedSeekableByteChannel(
                FileByteChannel(resource, patchSupport, isAppend), path as Java8Path
            )
        } catch (e: IOException) {
            throw e.toDavException()
        }
    }

    @Throws(DavException::class)
    fun setLastModifiedTime(path: Path, lastModifiedTime: Instant) {
        if (true) {
            return
        }
        // The following doesn't work on most servers. See also
        // https://github.com/sabre-io/dav/issues/1277
        try {
            DavResource(getClient(path.authority), path.url).proppatch(
                mapOf(GetLastModified.NAME to HttpUtils.formatDate(lastModifiedTime)), emptyList()
            ) { response, _ -> response.checkSuccess() }
        } catch (e: IOException) {
            throw e.toDavException()
        }
        LocalWatchService.onEntryModified(path as Java8Path)
    }

    @Throws(DavException::class)
    fun put(path: Path): OutputStream =
        try {
            NotifyEntryModifiedOutputStream(
                DavOutputStream(
                    request(path, isWrite = true) { client, url ->
                        DavResource(client, url).let { it.putCompat() to it }
                    }, path.toString()
                ), path as Java8Path
            )
        } catch (e: IOException) {
            throw e.toDavException()
        }

    // @see DavResource.checkStatus
    private fun Response.checkSuccess() {
        if (isSuccess()) {
            return
        }
        val status = status!!
        throw when (status.code) {
            HttpURLConnection.HTTP_UNAUTHORIZED -> UnauthorizedException(status.message)
            HttpURLConnection.HTTP_FORBIDDEN -> ForbiddenException(status.message)
            HttpURLConnection.HTTP_NOT_FOUND -> NotFoundException(status.message)
            HttpURLConnection.HTTP_CONFLICT -> ConflictException(status.message)
            HttpURLConnection.HTTP_PRECON_FAILED -> PreconditionFailedException(status.message)
            HttpURLConnection.HTTP_UNAVAILABLE -> ServiceUnavailableException(status.message)
            else -> HttpException(status.code, status.message)
        }
    }

    /** What the server answers to an upload is only known while writing it. */
    private class DavOutputStream(
        outputStream: OutputStream,
        private val file: String
    ) : DelegateOutputStream(outputStream) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            try {
                super.write(b, off, len)
            } catch (e: DavException) {
                throw e.toFileSystemException(file)
            }
        }

        override fun close() {
            try {
                super.close()
            } catch (e: DavException) {
                throw e.toFileSystemException(file)
            }
        }
    }

    interface Path {
        val authority: Authority
        val url: HttpUrl
        fun resolve(other: String): Path
    }

    private class OkHttpAuthenticatorInterceptor(
        private val authenticator: Authenticator,
        private val authority: Authority,
        private val redirect: ServerRedirect
    ) : AuthenticatorInterceptor {
        private var authenticatorInterceptorCache: Pair<Authentication, AuthenticatorInterceptor>? =
            null

        private fun getAuthenticatorInterceptor(): AuthenticatorInterceptor {
            val authentication = authenticator.getAuthentication(authority)
                ?: throw IOException("No authentication found for $authority")
            authenticatorInterceptorCache?.let {
                (cachedAuthentication, cachedAuthenticatorInterceptor) ->
                if (cachedAuthentication == authentication) {
                    return cachedAuthenticatorInterceptor
                }
            }
            return authentication.createAuthenticatorInterceptor(authority, redirect::isTarget).also {
                authenticatorInterceptorCache = authentication to it
            }
        }

        override fun authenticate(route: Route?, response: OkHttpResponse): Request? =
            getAuthenticatorInterceptor().authenticate(route, response)

        override fun intercept(chain: Interceptor.Chain): OkHttpResponse =
            getAuthenticatorInterceptor().intercept(chain)
    }
}
