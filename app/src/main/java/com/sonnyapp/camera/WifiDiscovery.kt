package com.sonnyapp.camera

import java.net.Inet4Address
import java.net.InetAddress

/** 仅从当前 Wi-Fi 的 IPv4 路由选择目标，双栈网络常常先返回 IPv6。 */
internal fun wifiGateway(gateways: List<InetAddress?>): Inet4Address? =
    gateways.filterIsInstance<Inet4Address>().firstOrNull { !it.isAnyLocalAddress && !it.isLoopbackAddress }

internal fun cameraSubnet(local: String?, gateway: String?): Boolean =
    gateway == "192.168.122.1" || local?.startsWith("192.168.122.") == true

/** 仅尝试当前热点内的设备描述服务。已联网的普通 Wi-Fi 只有手动检测才尝试网关。 */
internal fun cameraDescriptionUrls(local: String?, gateway: Inet4Address?, tryGateway: Boolean): List<String> {
    val host = gateway?.hostAddress
    val hosts = linkedSetOf<String>()
    if (cameraSubnet(local, host)) hosts.add("192.168.122.1")
    if (tryGateway && gateway?.isSiteLocalAddress == true && host != null) hosts.add(host)
    return hosts.filterNot { it == local }.map { "http://$it:64321/dd.xml" }
}
