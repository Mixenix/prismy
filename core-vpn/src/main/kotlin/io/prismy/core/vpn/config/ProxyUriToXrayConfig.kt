package io.prismy.core.vpn.config

import io.prismy.core.vpn.ImportError
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/**
 * Converts a single provider URI into one minimal Xray outbound. Everything stays local:
 * no network access, no provider-specific assumptions beyond the standard URI schemes.
 */
object ProxyUriToXrayConfig {

    fun toOutbound(uri: String): JsonObject = when (uri.substringBefore("://").lowercase()) {
        "vless" -> vless(uri)
        "trojan" -> trojan(uri)
        "ss" -> shadowsocks(uri)
        "vmess" -> vmess(uri)
        else -> throw ImportError.UnsupportedInput("unsupported proxy scheme")
    }

    private fun vless(uri: String): JsonObject {
        val parsed = parseUri(uri)
        val id = parsed.userInfo?.takeIf { it.isNotBlank() }
            ?: throw ImportError.UnsupportedInput("vless uri without user id")
        val query = parsed.query
        val security = query["security"].orEmpty()
        val user = buildJsonObject {
            put("id", id)
            put("encryption", query["encryption"] ?: "none")
            query["flow"]?.let { put("flow", it) }
        }
        return buildJsonObject {
            put("tag", "proxy")
            put("protocol", "vless")
            put(
                "settings",
                buildJsonObject {
                    put(
                        "vnext",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("address", parsed.host)
                                    put("port", parsed.port)
                                    put("users", buildJsonArray { add(user) })
                                },
                            )
                        },
                    )
                },
            )
            put("streamSettings", streamSettings(parsed, security, query))
        }
    }

    private fun trojan(uri: String): JsonObject {
        val parsed = parseUri(uri)
        val password = parsed.userInfo?.takeIf { it.isNotBlank() }
            ?: throw ImportError.UnsupportedInput("trojan uri without password")
        val query = parsed.query
        return buildJsonObject {
            put("tag", "proxy")
            put("protocol", "trojan")
            put(
                "settings",
                buildJsonObject {
                    put(
                        "servers",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("address", parsed.host)
                                    put("port", parsed.port)
                                    put("password", password)
                                },
                            )
                        },
                    )
                },
            )
            put("streamSettings", streamSettings(parsed, query["security"].orEmpty(), query))
        }
    }

    private fun shadowsocks(uri: String): JsonObject {
        val raw = uri.removePrefix("ss://")
        val withoutFragment = raw.substringBefore('#')
        val decoded = if (withoutFragment.contains('@')) {
            withoutFragment
        } else {
            String(Base64.getDecoder().decode(withoutFragment), Charsets.UTF_8)
        }
        val at = decoded.lastIndexOf('@')
        if (at <= 0) throw ImportError.UnsupportedInput("malformed ss uri")
        val credentials = decoded.substring(0, at)
        val hostPort = decoded.substring(at + 1)
        val methodPassword = if (credentials.contains(':')) {
            credentials
        } else {
            String(Base64.getDecoder().decode(credentials), Charsets.UTF_8)
        }
        val method = methodPassword.substringBefore(':')
        val password = methodPassword.substringAfter(':')
        val host = hostPort.substringBeforeLast(':')
        val port = hostPort.substringAfterLast(':').toIntOrNull()
            ?: throw ImportError.UnsupportedInput("ss uri without port")
        return buildJsonObject {
            put("tag", "proxy")
            put("protocol", "shadowsocks")
            put(
                "settings",
                buildJsonObject {
                    put(
                        "servers",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("address", host)
                                    put("port", port)
                                    put("method", method)
                                    put("password", password)
                                },
                            )
                        },
                    )
                },
            )
        }
    }

    private fun vmess(uri: String): JsonObject {
        val encoded = uri.removePrefix("vmess://").substringBefore('#')
        val decoded = runCatching {
            String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
        }.getOrElse { throw ImportError.UnsupportedInput("malformed vmess payload") }
        val payload = runCatching {
            JsonObject(kotlinx.serialization.json.Json.parseToJsonElement(decoded).jsonObject)
        }.getOrElse { throw ImportError.UnsupportedInput("malformed vmess json") }
        fun field(name: String): String? =
            payload[name]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val host = field("add") ?: throw ImportError.UnsupportedInput("vmess without address")
        val port = field("port")?.toIntOrNull() ?: throw ImportError.UnsupportedInput("vmess without port")
        val id = field("id") ?: throw ImportError.UnsupportedInput("vmess without id")
        val network = field("net") ?: "tcp"
        val security = field("tls").orEmpty()
        val user = buildJsonObject {
            put("id", id)
            put("alterId", field("aid")?.toIntOrNull() ?: 0)
            put("security", field("scy") ?: "auto")
        }
        val stream = buildJsonObject {
            put("network", network)
            put("security", if (security.equals("tls", true)) "tls" else "none")
            if (security.equals("tls", true)) {
                put(
                    "tlsSettings",
                    buildJsonObject {
                        put("serverName", field("sni") ?: field("host") ?: host)
                    },
                )
            }
            if (network == "ws") {
                put(
                    "wsSettings",
                    buildJsonObject {
                        put("path", field("path") ?: "/")
                        field("host")?.let { wsHost ->
                            put(
                                "headers",
                                buildJsonObject { put("Host", wsHost) },
                            )
                        }
                    },
                )
            }
        }
        return buildJsonObject {
            put("tag", "proxy")
            put("protocol", "vmess")
            put(
                "settings",
                buildJsonObject {
                    put(
                        "vnext",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("address", host)
                                    put("port", port)
                                    put("users", buildJsonArray { add(user) })
                                },
                            )
                        },
                    )
                },
            )
            put("streamSettings", stream)
        }
    }

    private fun streamSettings(
        parsed: ParsedUri,
        security: String,
        query: Map<String, String>,
    ): JsonObject {
        val network = query["type"] ?: "tcp"
        return buildJsonObject {
            put("network", network)
            if (security.equals("tls", true) || security.equals("reality", true)) {
                put("security", "tls")
                put(
                    "tlsSettings",
                    buildJsonObject {
                        put("serverName", query["sni"] ?: parsed.host)
                        query["fp"]?.let { put("fingerprint", it) }
                        query["alpn"]?.let { alpn ->
                            put(
                                "alpn",
                                buildJsonArray { alpn.split(',').filter { it.isNotBlank() }.forEach { add(JsonPrimitive(it)) } },
                            )
                        }
                    },
                )
            } else {
                put("security", "none")
            }
            if (network == "ws") {
                put(
                    "wsSettings",
                    buildJsonObject {
                        put("path", query["path"] ?: "/")
                        query["host"]?.let { host ->
                            put("headers", buildJsonObject { put("Host", host) })
                        }
                    },
                )
            }
            if (network == "grpc") {
                put(
                    "grpcSettings",
                    buildJsonObject {
                        put("serviceName", query["serviceName"] ?: "")
                    },
                )
            }
        }
    }

    private fun parseUri(uri: String): ParsedUri {
        val parsed = runCatching { URI(uri) }.getOrElse {
            throw ImportError.UnsupportedInput("malformed proxy uri")
        }
        val host = parsed.host?.takeIf { it.isNotBlank() }
            ?: throw ImportError.UnsupportedInput("proxy uri without host")
        val port = if (parsed.port > 0) parsed.port else 443
        return ParsedUri(
            userInfo = parsed.userInfo,
            host = host,
            port = port,
            query = parseQuery(parsed.rawQuery),
        )
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val index = pair.indexOf('=')
            if (index <= 0) return@mapNotNull null
            val key = decode(pair.substring(0, index))
            val value = decode(pair.substring(index + 1))
            key to value
        }.toMap()
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, Charsets.UTF_8) }.getOrDefault(value)

    private data class ParsedUri(
        val userInfo: String?,
        val host: String,
        val port: Int,
        val query: Map<String, String>,
    )
}
