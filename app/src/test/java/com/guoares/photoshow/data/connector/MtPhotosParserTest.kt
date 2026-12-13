package com.guoares.photoshow.data.connector

import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.SourceCredentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MtPhotosParserTest {

    @Test
    fun `normalizeBaseUrl adds scheme and default port only when scheme missing`() {
        assertEquals("http://192.168.1.10:8063", MtPhotosParser.normalizeBaseUrl("192.168.1.10"))
        assertEquals("http://192.168.1.10:9000", MtPhotosParser.normalizeBaseUrl("192.168.1.10:9000"))
        assertEquals("https://nas.demo.com", MtPhotosParser.normalizeBaseUrl("https://nas.demo.com/"))
        assertEquals("http://192.168.1.10:8063/mt", MtPhotosParser.normalizeBaseUrl("http://192.168.1.10:8063/mt/"))
    }

    @Test
    fun `parseShareInput supports share album, hash route, homepage, files link, and raw key`() {
        val simple = MtPhotosParser.parseShareInput("http://192.168.1.10:8063/share/abc123")
        assertNotNull(simple)
        assertEquals("http://192.168.1.10:8063", simple!!.baseUrl)
        assertEquals("abc123", simple.shareKey)
        assertEquals(MtPhotosShareKind.AUTO, simple.kind)
        assertNull(simple.embeddedPwd)

        val hashed = MtPhotosParser.parseShareInput("https://nas.demo.com:8443/#/share/album/xyz999?pwd=5678")
        assertNotNull(hashed)
        assertEquals("https://nas.demo.com:8443", hashed!!.baseUrl)
        assertEquals("xyz999", hashed.shareKey)
        assertEquals(MtPhotosShareKind.ALBUM, hashed.kind)
        assertEquals("5678", hashed.embeddedPwd)

        val homepage = MtPhotosParser.parseShareInput("http://192.168.1.10:8063/share-homepage/home01")
        assertNotNull(homepage)
        assertEquals("home01", homepage!!.shareKey)
        assertEquals(MtPhotosShareKind.HOMEPAGE, homepage.kind)

        val filesLink = MtPhotosParser.parseShareInput("http://192.168.1.10:8063/share/files/f777")
        assertNotNull(filesLink)
        assertEquals("f777", filesLink!!.shareKey)
        assertEquals(MtPhotosShareKind.FILES_LINK, filesLink.kind)

        val plainKey = MtPhotosParser.parseShareInput("plainKey123")
        assertNotNull(plainKey)
        assertNull(plainKey!!.baseUrl)
        assertEquals("plainKey123", plainKey.shareKey)
        assertEquals(MtPhotosShareKind.AUTO, plainKey.kind)
    }

    @Test
    fun `parses albums, folders, people, locations, and timeline dimensions`() {
        val albums = MtPhotosParser.parseAlbums(
            """[{"id": 12, "name": "宝宝成长", "count": 320, "cover": "md5a"}]"""
        )
        assertEquals(1, albums.size)
        assertEquals(12L, albums[0].id)
        assertEquals("宝宝成长", albums[0].name)
        assertEquals(320, albums[0].count)

        val folderPage = MtPhotosParser.parseFolderPage(
            """
            {
              "path": "/photos/2026",
              "folderList": [{"id": 7, "name": "新疆自驾", "path": "/photos/2026/新疆自驾", "subFileNum": 48, "mtime": "2026-08-15T10:20:00Z"}],
              "fileList": [{"id": 901, "MD5": "deadbeef", "fileName": "cover.jpg", "fileType": "JPEG"}]
            }
            """.trimIndent()
        )
        assertEquals("/photos/2026", folderPage.path)
        assertEquals(1, folderPage.folders.size)
        assertEquals(7L, folderPage.folders[0].id)
        assertEquals(1, folderPage.files.size)
        assertEquals("cover.jpg", folderPage.files[0].fileName)

        val people = MtPhotosParser.parsePeopleList(
            """
            [
              {"id": 1, "name": "", "fileNum": 52, "isHide": false},
              {"id": 2, "name": "路人甲", "fileNum": 10, "isHide": true},
              {"id": 3, "name": "爸爸", "fileNum": 180, "isHide": false}
            ]
            """.trimIndent()
        )
        assertEquals(2, people.size)
        assertEquals("未命名人物 #1", people[0].name)
        assertEquals("爸爸", people[1].name)

        val addresses = MtPhotosParser.parseAddressList(
            """
            [
              {"id": "杭州市", "name": "杭州市", "groupType": "city", "count": 210},
              {"id": "country:JP", "name": "日本", "groupType": "country", "countryCode": "JP", "count": 95}
            ]
            """.trimIndent()
        )
        assertEquals(2, addresses.size)
        assertEquals("city", addresses[0].groupType)
        assertEquals("JP", addresses[1].countryCode)

        val months = MtPhotosParser.parseTimelineMonths("""[{"month":"2026-10","count":64}]""")
        assertEquals(1, months.size)
        assertEquals("2026-10", months[0].month)
        assertEquals(64, months[0].count)
    }

    @Test
    fun `parses grouped folderFiles, peopleFileListV2, and flat timelineMonth deduplicated`() {
        val groupedResult = MtPhotosParser.parseGroupedOrFlatFileRefs(
            """
            {
              "result": [
                {"date": "2026-09-01", "files": [{"id": 100, "MD5": "m1"}, {"id": 101, "MD5": "m2"}]},
                {"date": "2026-09-02", "files": [{"id": 101, "MD5": "m2"}, {"id": 102, "MD5": "m3"}]}
              ],
              "totalCount": 3
            }
            """.trimIndent()
        )
        assertEquals(listOf(100L, 101L, 102L), groupedResult.map { it.id })

        val groupedArray = MtPhotosParser.parseGroupedOrFlatFileRefs(
            """[{"date":"2026-09-01","files":[{"id": 201, "MD5":"x1", "fileName":"a.heic"}]}]"""
        )
        assertEquals(1, groupedArray.size)
        assertEquals("a.heic", groupedArray[0].fileName)

        val flatArray = MtPhotosParser.parseGroupedOrFlatFileRefs(
            """[{"id": 301, "MD5": "f1", "fileName": "b.mp4", "tokenAt": "2026-10-01T12:00:00Z"}]"""
        )
        assertEquals(1, flatArray.size)
        assertEquals(301L, flatArray[0].id)
        assertTrue(flatArray[0].tokenAtMs > 0L)
    }

    @Test
    fun `parseFilesInfo swaps dimensions on 90 or 270 m_rotate and detects video and timestamp`() {
        val raw = """
            [
              {
                "id": 501,
                "MD5": "abc501",
                "fileName": "IMG_501.HEIC",
                "fileSize": 3145728,
                "fileType": "HEIC",
                "tokenAt": "2026-05-20 14:30:00",
                "width": 4032,
                "height": 3024,
                "m_rotate": 90
              },
              {
                "id": 502,
                "MD5": "abc502",
                "fileName": "clip.mov",
                "fileSize": 104857600,
                "fileType": "MOV",
                "duration": 18.4,
                "tokenAt": "1767225600",
                "width": 1920,
                "height": 1080,
                "m_rotate": 180
              }
            ]
        """.trimIndent()
        val parsed = MtPhotosParser.parseFilesInfo(raw)
        assertEquals(2, parsed.size)

        val img = parsed[0]
        assertEquals(3024, img.width)
        assertEquals(4032, img.height)
        assertTrue(img.tokenAtMs > 0L)
        assertEquals(MediaType.PHOTO, MtPhotosParser.detectMediaType(img.fileName, img.fileType, img.durationSec))

        val vid = parsed[1]
        assertEquals(1920, vid.width)
        assertEquals(1080, vid.height)
        assertEquals(1767225600_000L, vid.tokenAtMs)
        assertEquals(MediaType.VIDEO, MtPhotosParser.detectMediaType(vid.fileName, vid.fileType, vid.durationSec))
    }

    @Test
    fun `builds original-first URLs with API under 28 HEIC and RAW safe fallback`() {
        val base = "http://192.168.1.10:8063"

        // Standard JPEG -> ori
        val jpgUrls = MtPhotosParser.buildPhotoUrls(
            base, "10", "md5jpg", "IMG_10.jpg", "JPEG", "code+1", sdkInt = 24
        )
        assertEquals(listOf("$base/gateway/file/10/md5jpg?auth_code=code%2B1&type=ori"), jpgUrls)

        // API 29 HEIC -> ori
        val heicModern = MtPhotosParser.buildPhotoUrls(
            base, "11", "md5heic", "IMG_11.HEIC", "HEIC", "auth1", sdkInt = 29, albumId = 42L
        )
        assertEquals(listOf("$base/gateway/file/11/md5heic?auth_code=auth1&type=ori&albumId=42"), heicModern)

        // API 26 (Android 8.0) HEIC -> /gateway/jpeg fallback then hd
        val heicLegacy = MtPhotosParser.buildPhotoUrls(
            base, "11", "md5heic", "IMG_11.HEIC", "HEIC", "auth1", sdkInt = 26, albumId = 42L
        )
        assertEquals(
            listOf(
                "$base/gateway/jpeg/md5heic?auth_code=auth1&albumId=42",
                "$base/gateway/file/11/md5heic?auth_code=auth1&type=hd&albumId=42"
            ),
            heicLegacy
        )

        // Camera RAW -> hd then jpeg
        val rawUrls = MtPhotosParser.buildPhotoUrls(
            base, "12", "md5dng", "DSC_12.DNG", "DNG", "auth1", sdkInt = 33
        )
        assertEquals(
            listOf(
                "$base/gateway/file/12/md5dng?auth_code=auth1&type=hd",
                "$base/gateway/jpeg/md5dng?auth_code=auth1"
            ),
            rawUrls
        )

        // Thumbnails & relative video stream link resolution
        assertEquals(
            "$base/gateway/s260/md5jpg?auth_code=auth1&id=10&albumId=42",
            MtPhotosParser.buildThumbnailUrl(base, "10", "md5jpg", MediaType.PHOTO, "auth1", 42L)
        )
        assertEquals(
            "$base/gateway/poster/md5vid?auth_code=auth1&id=15",
            MtPhotosParser.buildThumbnailUrl(base, "15", "md5vid", MediaType.VIDEO, "auth1")
        )
        assertEquals(
            "$base/gateway/stream/token123",
            MtPhotosParser.resolveStreamLink(base, "/gateway/stream/token123")
        )
    }

    @Test
    fun `config and item metadata roundtrip cleanly`() {
        val creds = SourceCredentials(
            clientSecret = "http://192.168.1.10:8063/share/abc",
            extraJson = MtPhotosParser.encodeConfig(MtPhotosConfig(MtPhotosAuthMode.SHARE_LINK))
        )
        assertEquals(MtPhotosAuthMode.SHARE_LINK, MtPhotosParser.parseConfig(creds).authMode)

        val meta = MtPhotosItemMeta(md5 = "m123", albumId = 8L, shareKey = "k9", fileType = "HEIC")
        val encoded = MtPhotosParser.encodeItemMeta(meta)
        assertEquals(meta, MtPhotosParser.parseItemMeta(encoded))
    }
}
