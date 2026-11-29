package org.nodescope.android.core.network

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.nodescope.android.BuildConfig

private val nodeScopeUserAgent = "NodeScope-Android/${BuildConfig.VERSION_NAME}"

private val userAgentInterceptor = Interceptor { chain ->
    val request = chain.request().newBuilder()
        .header("User-Agent", nodeScopeUserAgent)
        .build()
    chain.proceed(request)
}

internal fun OkHttpClient.Builder.nodeScopeUserAgent(): OkHttpClient.Builder =
    addInterceptor(userAgentInterceptor)
