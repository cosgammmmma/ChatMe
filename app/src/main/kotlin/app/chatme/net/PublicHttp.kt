package app.chatme.net

import app.chatme.core.isPublicIpAddress
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * DNS resolver that rejects any hostname resolving to loopback, RFC1918 private,
 * link-local, CGNAT, ULA, multicast, or other non-public IP addresses (SSRF defense).
 */
internal class PublicOnlyDns(
    private val delegate: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty()) throw IOException("无法解析公网域名：$hostname")
        for (addr in addresses) {
            val hostIp = addr.hostAddress.orEmpty()
            val allowed = !addr.isAnyLocalAddress &&
                !addr.isLoopbackAddress &&
                !addr.isLinkLocalAddress &&
                !addr.isSiteLocalAddress &&
                !addr.isMulticastAddress &&
                isPublicIpAddress(hostIp)
            if (!allowed) {
                throw IOException("已拦截非公网目标地址：$hostname")
            }
        }
        return addresses
    }
}

/** Creates an OkHttpClient restricted to public HTTPS with redirects disabled. */
internal fun createPublicHttpsClient(
    base: OkHttpClient = OkHttpClient(),
    dns: Dns = PublicOnlyDns(),
): OkHttpClient = base.newBuilder()
    .followRedirects(false)
    .followSslRedirects(false)
    .dns(dns)
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .callTimeout(20, TimeUnit.SECONDS)
    .build()

internal fun readLimitedUtf8(response: Response, maxBytes: Long): String {
    val source = response.body?.source() ?: throw IOException("响应内容为空")
    source.request(maxBytes + 1)
    val available = minOf(source.buffer.size, maxBytes)
    return source.buffer.readUtf8(available)
}
