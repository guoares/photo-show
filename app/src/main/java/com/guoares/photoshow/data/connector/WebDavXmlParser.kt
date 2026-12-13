package com.guoares.photoshow.data.connector

import com.guoares.photoshow.domain.model.RemoteEntry
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory

object WebDavXmlParser {

    fun parsePropfind(xml: String, requestBaseUrl: String): List<RemoteEntry> {
        if (xml.isBlank()) return emptyList()

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val root = doc.documentElement ?: return emptyList()

        val requestPathNormalized = normalizePath(extractPathFromUrl(requestBaseUrl))
        val result = mutableListOf<RemoteEntry>()

        val responses = findElementsByLocalName(root, "response")
        for (resp in responses) {
            val hrefRaw = firstChildTextByLocalName(resp, "href")?.trim().orEmpty()
            if (hrefRaw.isEmpty()) continue

            val decodedPath = normalizePath(decodeHrefPath(hrefRaw))
            if (decodedPath == requestPathNormalized) {
                // Skip self entry returned by Depth: 1
                continue
            }

            val prop = findFirstDescendantByLocalName(resp, "prop")
            val displayName = prop?.let { firstChildTextByLocalName(it, "displayname")?.trim() }
                ?.takeIf { it.isNotEmpty() }
                ?: decodedPath.trimEnd('/').substringAfterLast('/', "")

            if (displayName.isEmpty() || MediaFileFilter.isIgnoredName(displayName)) continue

            val isDirectory = prop?.let { hasCollectionResourceType(it) }
                ?: hrefRaw.endsWith("/")

            val size = prop?.let {
                firstChildTextByLocalName(it, "getcontentlength")?.trim()?.toLongOrNull()
            } ?: 0L

            val modifiedAt = prop?.let {
                parseWebDavTime(firstChildTextByLocalName(it, "getlastmodified")?.trim())
            } ?: 0L

            val contentType = prop?.let {
                firstChildTextByLocalName(it, "getcontenttype")?.trim()
            }

            val mediaType = if (isDirectory) null else MediaFileFilter.detectMediaType(displayName, contentType)
            if (!isDirectory && mediaType == null) continue

            result += RemoteEntry(
                id = decodedPath,
                name = displayName,
                path = decodedPath,
                isDirectory = isDirectory,
                size = size,
                modifiedAt = modifiedAt,
                mediaType = mediaType
            )
        }

        return result.sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    private fun hasCollectionResourceType(prop: Element): Boolean {
        val resourceType = findFirstDescendantByLocalName(prop, "resourcetype") ?: return false
        return findFirstDescendantByLocalName(resourceType, "collection") != null
    }

    private fun decodeHrefPath(href: String): String {
        val rawPath = if (href.startsWith("http://") || href.startsWith("https://")) {
            extractPathFromUrl(href)
        } else {
            href
        }
        // Preserve literal '+' characters before URLDecoder decodes %XX UTF-8 sequences
        val safePlus = rawPath.replace("+", "%2B")
        return runCatching { URLDecoder.decode(safePlus, "UTF-8") }.getOrDefault(rawPath)
    }

    private fun extractPathFromUrl(url: String): String {
        return runCatching {
            val raw = URI(url).rawPath
            if (raw.isNullOrBlank()) "/" else raw
        }.getOrElse {
            "/"
        }.let { raw ->
            val safePlus = raw.replace("+", "%2B")
            runCatching { URLDecoder.decode(safePlus, "UTF-8") }.getOrDefault(raw)
        }
    }

    fun normalizePath(path: String): String {
        val cleaned = path.replace("//", "/").trimEnd('/')
        return if (cleaned.isEmpty()) "/" else if (cleaned.startsWith("/")) cleaned else "/$cleaned"
    }

    private fun parseWebDavTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrElse {
            runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)
        }
    }

    private fun findElementsByLocalName(parent: Element, localName: String): List<Element> {
        val matches = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                val name = el.localName ?: el.tagName.substringAfter(':')
                if (name.equals(localName, ignoreCase = true)) {
                    matches += el
                } else {
                    matches += findElementsByLocalName(el, localName)
                }
            }
        }
        return matches
    }

    private fun findFirstDescendantByLocalName(parent: Element, localName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                val name = el.localName ?: el.tagName.substringAfter(':')
                if (name.equals(localName, ignoreCase = true)) return el
                val nested = findFirstDescendantByLocalName(el, localName)
                if (nested != null) return nested
            }
        }
        return null
    }

    private fun firstChildTextByLocalName(parent: Element, localName: String): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                val name = el.localName ?: el.tagName.substringAfter(':')
                if (name.equals(localName, ignoreCase = true)) {
                    return el.textContent
                }
            }
        }
        return null
    }
}
