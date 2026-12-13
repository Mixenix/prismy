package io.prismy.core.vpn.subscription

import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPayload
import io.prismy.core.vpn.Subscription
import io.prismy.core.vpn.SubscriptionError
import io.prismy.core.vpn.SubscriptionMetadata
import io.prismy.core.vpn.SubscriptionParser
import io.prismy.core.vpn.SubscriptionUserInfo
import io.prismy.core.vpn.crypto.Base64Heuristics
import io.prismy.core.vpn.crypto.FlexibleBase64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLDecoder
import java.time.Clock

class HappSubscriptionParser(
    private val clock: Clock = Clock.systemUTC(),
) : SubscriptionParser {

    override fun parse(body: ByteArray, headers: Map<String, String>): Subscription {
        val lowerHeaders = headers.mapKeys { it.key.lowercase() }
        val text = Base64Heuristics.decodeUtf8OrNull(body)
            ?: throw SubscriptionError.ParseFailed("body is not valid UTF-8")
        if (text.isBlank()) throw SubscriptionError.ParseFailed("body is empty")
        val locations = parseLocations(text.trim(), depth = 0)
        if (locations.isEmpty()) throw SubscriptionError.NoLocations()
        return Subscription(metadata(lowerHeaders), locations)
    }

    private fun parseLocations(text: String, depth: Int): List<Location> {
        if (text.isBlank()) return emptyList()
        if (depth > MAX_DEPTH) throw SubscriptionError.ParseFailed("nested encoding is too deep")

        if (text.startsWith("[")) {
            val array = try {
                json.parseToJsonElement(text).jsonArray
            } catch (error: Exception) {
                throw SubscriptionError.ParseFailed("invalid JSON body", error)
            }
            return array.mapIndexedNotNull { index, element ->
                val profile = runCatching { element.jsonObject }.getOrNull() ?: return@mapIndexedNotNull null
                location(index + 1, profile)
            }
        }
        if (text.startsWith("{")) {
            val profile = try {
                json.parseToJsonElement(text).jsonObject
            } catch (error: Exception) {
                throw SubscriptionError.ParseFailed("invalid JSON body", error)
            }
            return listOf(location(1, profile))
        }
        if (Base64Heuristics.looksLikeBase64(text)) {
            val decoded = runCatching { FlexibleBase64.decode(text) }.getOrNull()
            val decodedText = decoded?.let(Base64Heuristics::decodeUtf8OrNull)
            if (decodedText != null) {
                return parseLocations(decodedText.trim(), depth + 1)
            }
        }
        return parseUriList(text)
    }

    private fun location(index: Int, profile: JsonObject): Location {
        val remarks = profile["remarks"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "Location $index"
        return Location(
            id = "loc-$index",
            remarks = remarks,
            payload = LocationPayload.XrayJson(profile.toString()),
        )
    }

    private fun parseUriList(text: String): List<Location> {
        val lines = text.lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
        if (lines.isEmpty()) throw SubscriptionError.ParseFailed("empty subscription body")
        lines.forEachIndexed { index, line ->
            if (!PROXY_URI.matches(line)) {
                throw SubscriptionError.ParseFailed("unexpected line ${index + 1} in uri list")
            }
        }
        return lines.mapIndexed { index, uri ->
            Location(
                id = "loc-${index + 1}",
                remarks = fragmentLabel(uri) ?: "URI ${index + 1}",
                payload = LocationPayload.ProxyUri(uri),
            )
        }
    }

    private fun fragmentLabel(uri: String): String? {
        val fragment = runCatching { URI(uri).rawFragment }.getOrNull() ?: return null
        if (fragment.isBlank()) return null
        return runCatching {
            URLDecoder.decode(fragment, Charsets.UTF_8).replace('+', ' ')
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun metadata(headers: Map<String, String>): SubscriptionMetadata =
        SubscriptionMetadata(
            title = decodeHeader(headers["profile-title"]),
            announce = decodeHeader(headers["announce"]),
            updateIntervalHours = headers["profile-update-interval"]?.toIntOrNull(),
            supportUrl = headers["support-url"]?.takeIf { it.isNotBlank() },
            providerId = headers["providerid"]?.takeIf { it.isNotBlank() },
            userInfo = headers["subscription-userinfo"]?.let(::parseUserInfo),
            fetchedAt = clock.instant(),
        )

    private fun decodeHeader(value: String?): String? {
        val raw = value?.takeIf { it.isNotBlank() } ?: return null
        if (!raw.startsWith(BASE64_PREFIX, ignoreCase = true)) return raw
        val encoded = raw.substring(BASE64_PREFIX.length).trim()
        val bytes = runCatching { FlexibleBase64.decode(encoded) }.getOrNull() ?: return null
        return Base64Heuristics.decodeUtf8OrNull(bytes)?.takeIf { it.isNotBlank() }
    }

    private fun parseUserInfo(value: String): SubscriptionUserInfo? {
        val fields = value.split(';')
            .mapNotNull { part ->
                val index = part.indexOf('=')
                if (index <= 0) null else part.substring(0, index).trim() to part.substring(index + 1).trim()
            }
            .toMap()
        if (fields.isEmpty()) return null
        fun number(name: String): Long? = fields[name]?.toLongOrNull()
        return SubscriptionUserInfo(
            uploadBytes = number("upload"),
            downloadBytes = number("download"),
            totalBytes = number("total"),
            expireEpochSeconds = number("expire"),
        )
    }

    private companion object {
        const val BASE64_PREFIX = "base64:"
        const val MAX_DEPTH = 3
        val PROXY_URI = Regex("^(vless|vmess|trojan|ss)://\\S+$", RegexOption.IGNORE_CASE)
        val json = Json { ignoreUnknownKeys = true }
    }
}
