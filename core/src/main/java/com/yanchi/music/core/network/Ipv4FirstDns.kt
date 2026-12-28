package com.yanchi.music.core.network

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * 系统解析出 AAAA 时 OkHttp 会先拨 IPv6；部分运营商网络 IPv6 半通，
 * 连接失败后整条请求就挂了。这里保留系统结果，只把 A 记录排到 AAAA 前面：
 * 双栈优先走 IPv4，纯 IPv6 网络仍能用 AAAA，不把 IPv6 彻底关掉。
 */
object Ipv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> = order(Dns.SYSTEM.lookup(hostname))

    internal fun order(addresses: List<InetAddress>): List<InetAddress> {
        val v4 = addresses.filterIsInstance<Inet4Address>()
        val v6 = addresses.filterIsInstance<Inet6Address>()
        if (v4.isEmpty() || v6.isEmpty()) return addresses
        return v4 + v6
    }
}
