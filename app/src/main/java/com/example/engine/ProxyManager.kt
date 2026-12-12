package com.example.engine

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ProxyManager {

    private class InMemoryCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            val key = url.topPrivateDomain() ?: url.host
            val list = store.getOrPut(key) { mutableListOf() }
            synchronized(list) {
                val now = System.currentTimeMillis()
                cookies.forEach { incoming ->
                    list.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }
                    if (incoming.expiresAt > now) {
                        list += incoming
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val key = url.topPrivateDomain() ?: url.host
            val list = store[key] ?: return emptyList()
            val now = System.currentTimeMillis()
            return synchronized(list) {
                list.removeAll { it.expiresAt <= now }
                list.filter { it.matches(url) }
            }
        }
    }

    fun buildDirectHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .cookieJar(InMemoryCookieJar())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .writeTimeout(16, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    fun buildHttpClient(): OkHttpClient = buildDirectHttpClient()
}
