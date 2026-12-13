package com.guoares.photoshow.data.connector

import com.guoares.photoshow.domain.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavXmlParserTest {

    @Test
    fun `parses Synology and Alist PROPFIND responses with Chinese filenames and filters self`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/%E7%9B%B8%E5%86%8C/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%9B%B8%E5%86%8C/%E6%97%85%E8%A1%8C%2B2026/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:displayname>旅行+2026</D:displayname>
                    <D:resourcetype><D:collection/></D:resourcetype>
                    <D:getlastmodified>Sun, 01 Nov 2026 08:30:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%9B%B8%E5%86%8C/IMG_001.jpg</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>409600</D:getcontentlength>
                    <D:getcontenttype>image/jpeg</D:getcontenttype>
                    <D:resourcetype/>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%9B%B8%E5%86%8C/clip.mp4</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>10485760</D:getcontentlength>
                    <D:resourcetype/>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/%E7%9B%B8%E5%86%8C/@eaDir/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val entries = WebDavXmlParser.parsePropfind(xml, "http://192.168.1.10:5244/dav/%E7%9B%B8%E5%86%8C/")
        assertEquals(3, entries.size)

        val folder = entries[0]
        assertTrue(folder.isDirectory)
        assertEquals("旅行+2026", folder.name)
        assertEquals("/dav/相册/旅行+2026", folder.path)
        assertTrue(folder.modifiedAt > 0L)

        val video = entries[1]
        assertFalse(video.isDirectory)
        assertEquals("clip.mp4", video.name)
        assertEquals(MediaType.VIDEO, video.mediaType)
        assertEquals(10485760L, video.size)

        val photo = entries[2]
        assertFalse(photo.isDirectory)
        assertEquals("IMG_001.jpg", photo.name)
        assertEquals(MediaType.PHOTO, photo.mediaType)
        assertEquals(409600L, photo.size)
    }
}
