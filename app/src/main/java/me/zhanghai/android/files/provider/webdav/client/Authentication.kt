/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import android.os.Parcelable
import android.util.Log
import at.bitfire.dav4jvm.BasicDigestAuthHandler
import at.bitfire.dav4jvm.UrlUtils
import kotlinx.parcelize.Parcelize
import okhttp3.Authenticator
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

sealed class Authentication : Parcelable {
    /**
     * @param isRedirectTarget Whether an address is the one the server redirects to, for
     * [RedirectedAuthentication].
     */
    abstract fun createAuthenticatorInterceptor(
        authority: Authority,
        isRedirectTarget: (HttpUrl) -> Boolean = { false }
    ): AuthenticatorInterceptor
}

/**
 * [authentication] that is also sent to the address the server redirects to, even when it belongs
 * to another domain: only when the user turned it on for this server.
 */
@Parcelize
data class RedirectedAuthentication(
    val authentication: Authentication
) : Authentication() {
    override fun createAuthenticatorInterceptor(
        authority: Authority,
        isRedirectTarget: (HttpUrl) -> Boolean
    ): AuthenticatorInterceptor =
        object : AuthenticatorInterceptor {
            private val inOwnDomain = authentication.createAuthenticatorInterceptor(authority)
            private val inAnyDomain = when (authentication) {
                is PasswordAuthentication -> authentication.createAuthenticatorInterceptor(authority, null)
                is AccessTokenAuthentication -> authentication.createAuthenticatorInterceptor(null)
                else -> inOwnDomain
            }

            // A file may be downloaded from yet another place (the signed link of a cloud drive),
            // that must not get the password.
            private fun forRequest(request: Request): AuthenticatorInterceptor =
                if ((request.method != "GET" && request.method != "HEAD") || isRedirectTarget(request.url)) {
                    inAnyDomain
                } else {
                    inOwnDomain
                }

            override fun authenticate(route: Route?, response: Response): Request? =
                forRequest(response.request).authenticate(route, response)

            override fun intercept(chain: Interceptor.Chain): Response =
                forRequest(chain.request()).intercept(chain)
        }
}

interface AuthenticatorInterceptor : Authenticator, Interceptor

@Parcelize
data object NoneAuthentication : Authentication() {
    override fun createAuthenticatorInterceptor(
        authority: Authority,
        isRedirectTarget: (HttpUrl) -> Boolean
    ): AuthenticatorInterceptor =
        object : AuthenticatorInterceptor {
            override fun authenticate(route: Route?, response: Response): Request? = null

            override fun intercept(chain: Interceptor.Chain): Response =
                chain.proceed(chain.request())
        }
}

@Parcelize
data class PasswordAuthentication(
    val password: String
) : Authentication() {
    override fun createAuthenticatorInterceptor(
        authority: Authority,
        isRedirectTarget: (HttpUrl) -> Boolean
    ): AuthenticatorInterceptor =
        createAuthenticatorInterceptor(authority, UrlUtils.hostToDomain(authority.host))

    /** @param domain The only one that gets the password, or null for any. */
    internal fun createAuthenticatorInterceptor(
        authority: Authority,
        domain: String?
    ): AuthenticatorInterceptor =
        object : AuthenticatorInterceptor {
            private val basicDigestAuthHandler = BasicDigestAuthHandler(
                domain, authority.username, password.toCharArray()
            )

            override fun authenticate(route: Route?, response: Response): Request? =
                basicDigestAuthHandler.authenticate(route, response)

            override fun intercept(chain: Interceptor.Chain): Response =
                basicDigestAuthHandler.intercept(chain)
        }
}

@Parcelize
data class AccessTokenAuthentication(
    val accessToken: String
) : Authentication() {
    override fun createAuthenticatorInterceptor(
        authority: Authority,
        isRedirectTarget: (HttpUrl) -> Boolean
    ): AuthenticatorInterceptor =
        createAuthenticatorInterceptor(UrlUtils.hostToDomain(authority.host))

    /** @param domain The only one that gets the token, or null for any. */
    internal fun createAuthenticatorInterceptor(domain: String?): AuthenticatorInterceptor =
        object : AuthenticatorInterceptor {
            override fun authenticate(route: Route?, response: Response): Request? = null

            override fun intercept(chain: Interceptor.Chain): Response {
                val request = chain.request()
                val requestHost = request.url.host
                if (domain != null && !UrlUtils.hostToDomain(requestHost).equals(domain, true)) {
                    Log.w(
                        LOG_TAG,
                        "Not authenticating against $requestHost because it doesn't belong to " +
                            domain
                    )
                    return chain.proceed(request)
                }
                val newRequest = request.newBuilder()
                    .header("Authorization", "Bearer $accessToken")
                    .build()
                return chain.proceed(newRequest)
            }
        }

    companion object {
        private val LOG_TAG = AccessTokenAuthentication::class.java.simpleName
    }
}
