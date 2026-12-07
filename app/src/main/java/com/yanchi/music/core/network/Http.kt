package com.yanchi.music.core.network

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

object Http {
    const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .addInterceptor(DefaultHeaders)
            .addInterceptor(CookieInjector)
            .build()
    }

    /** 不带默认 UA 的裸客户端：部分源（咪咕/酷我）要求伪装成它们自己的 App 客户端 */
    val rawClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .addInterceptor(CookieInjector)
            .build()
    }

    /**
     * 把内嵌浏览器登录抓来的 Cookie 按域名自动带进请求。
     *
     * 之前登录只把 Cookie 存进 [CookieStore]，没有任何源去读它——登录等于白登。
     * 这里统一注入：请求自己没写 Cookie 时补上该域名的登录态，源不需要逐个改。
     */
    private object CookieInjector : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            if (req.header("Cookie") != null) return chain.proceed(req)
            val cookie = CookieStore.cookieFor(req.url.host)
            if (cookie.isNullOrBlank()) return chain.proceed(req)
            YLog.i("http", "注入 Cookie -> ${req.url.host} (${cookie.length} 字符)")
            return chain.proceed(req.newBuilder().header("Cookie", cookie).build())
        }
    }

    private object DefaultHeaders : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request().newBuilder()
                .header("User-Agent", UA)
                .header("Accept", "*/*")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            return chain.proceed(req)
        }
    }
}
