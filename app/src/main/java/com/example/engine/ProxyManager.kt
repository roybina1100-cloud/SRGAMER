package com.example.engine

import okhttp3.OkHttpClient
import java.net.Proxy
import java.util.concurrent.TimeUnit

class ProxyManager {

    fun buildDirectHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS)
            .writeTimeout(14, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    fun buildHttpClient(): OkHttpClient = buildDirectHttpClient()
}
