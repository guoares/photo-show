package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.PhotoQualityMode
import com.guoares.photoshow.domain.model.SourceCredentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
              {"id": 1, "name": "", "fileNums": 52, "isHide": false},
              {"id": 2, "name": "路人甲", "fileNums": 10, "isHide": true},
              {"id": 3, "name": "爸爸", "fileNums": 180, "isHide": false}
            ]
            """.trimIndent()
        )
        assertEquals(1, people.size)
        assertEquals("爸爸", people[0].name)
        assertEquals(180, people[0].fileNum)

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

    @Test
    fun `parses real v1_59_1 timeline object with m key, extra map, and timelineMonth month-keyed map`() {
        val timelineResp = """
            {
              "list": [
                {"m": "2026-01", "year": 2026, "month": 1, "count": 42},
                {"m": "2025-12", "year": 2025, "month": 12, "count": 18}
              ],
              "extra": {
                "2026-01": {
                  "result": [
                    {
                      "day": "2026-01-10",
                      "list": [{"id": 1, "MD5": "m1", "width": 4000, "height": 3000, "R": 90}],
                      "ids": [1, 2, 3]
                    }
                  ],
                  "duplicateFiles": {"dup": [99]}
                }
              }
            }
        """.trimIndent()
        val months = MtPhotosParser.parseTimelineMonths(timelineResp)
        assertEquals(2, months.size)
        assertEquals("2026-01", months[0].month)
        assertEquals(42, months[0].count)
        assertEquals("2025-12", months[1].month)

        val extra = MtPhotosParser.parseTimelineExtra(timelineResp)
        assertTrue(extra.containsKey("2026-01"))
        val extraRefs = extra["2026-01"]!!
        assertEquals(listOf(1L, 2L, 3L), extraRefs.map { it.id })
        assertEquals("m1", extraRefs[0].md5)
        assertEquals(3000, extraRefs[0].width)
        assertEquals(4000, extraRefs[0].height)

        val monthMapResp = """
            {
              "2026-01": {
                "result": [
                  {
                    "day": "2026-01-15",
                    "list": [
                      {"id": 10, "MD5": "m10", "fileType": "JPEG", "width": 1920, "height": 1080}
                    ],
                    "ids": [10, 11, 12]
                  }
                ]
              }
            }
        """.trimIndent()
        val monthRefs = MtPhotosParser.parseGroupedOrFlatFileRefs(monthMapResp)
        assertEquals(listOf(10L, 11L, 12L), monthRefs.map { it.id })
        assertEquals("m10", monthRefs[0].md5)
    }

    @Test
    fun `parses folderFiles list+ids, top-level folders array, timeline count, and md5 media fallback`() {
        val folderFilesResp = """
            {
              "result": [
                {
                  "day": "2026-08-01",
                  "list": [{"id": 50, "MD5": "m50", "R": 270, "width": 1920, "height": 1080}],
                  "ids": [50, 51]
                }
              ],
              "totalCount": 2,
              "duplicateFiles": {}
            }
        """.trimIndent()
        val folderRefs = MtPhotosParser.parseGroupedOrFlatFileRefs(folderFilesResp)
        assertEquals(listOf(50L, 51L), folderRefs.map { it.id })
        assertEquals(1080, folderRefs[0].width)
        assertEquals(1920, folderRefs[0].height)

        val topArrayFolders = """[{"id": 7, "name": "旅行", "subFileNum": 25}]"""
        val folderPage = MtPhotosParser.parseFolderPage(topArrayFolders)
        assertEquals(1, folderPage.folders.size)
        assertEquals(7L, folderPage.folders[0].id)
        assertEquals("旅行", folderPage.folders[0].name)

        assertEquals(12480, MtPhotosParser.parseTimelineCount("""{"count": 12480}"""))
        assertEquals(
            MediaType.PHOTO,
            MtPhotosParser.detectMediaType(fileName = "", fileType = "", durationSec = null, hasMd5 = true)
        )
        assertEquals(
            "50.jpg",
            MtPhotosParser.inferDisplayFileName(50L, "", "IMAGE", MediaType.PHOTO)
        )
        assertEquals(
            "60.mp4",
            MtPhotosParser.inferDisplayFileName(60L, "", "VIDEO", MediaType.VIDEO)
        )
    }

    @Test
    fun `builds quality-tiered photo URLs for DATA_SAVER_PROXY, BALANCED_HD, and GIF`() {
        val base = "http://192.168.1.10:8063"

        val hdJpg = MtPhotosParser.buildPhotoUrls(
            base, "10", "m10", "photo.jpg", "JPEG", "a1", sdkInt = 33, quality = PhotoQualityMode.BALANCED_HD
        )
        assertEquals(
            listOf(
                "$base/gateway/file/10/m10?auth_code=a1&type=hd",
                "$base/gateway/file/10/m10?auth_code=a1&type=proxy",
                "$base/gateway/file/10/m10?auth_code=a1&type=ori"
            ),
            hdJpg
        )

        val proxyJpg = MtPhotosParser.buildPhotoUrls(
            base, "10", "m10", "photo.jpg", "JPEG", "a1", sdkInt = 33, quality = PhotoQualityMode.DATA_SAVER_PROXY
        )
        assertEquals(
            listOf(
                "$base/gateway/file/10/m10?auth_code=a1&type=proxy",
                "$base/gateway/file/10/m10?auth_code=a1&type=hd",
                "$base/gateway/file/10/m10?auth_code=a1&type=ori"
            ),
            proxyJpg
        )

        val hdGif = MtPhotosParser.buildPhotoUrls(
            base, "11", "m11", "anim.gif", "GIF", "a1", sdkInt = 33, quality = PhotoQualityMode.BALANCED_HD
        )
        assertEquals(
            listOf(
                "$base/gateway/file/11/m11?auth_code=a1&type=ori",
                "$base/gateway/file/11/m11?auth_code=a1&type=hd"
            ),
            hdGif
        )
    }

    @Test
    fun `parses lightweight fileInfo metadata with gpsInfo and rotation swap`() {
        val meta = MtPhotosParser.parseFileDetailMetadata(
            """
            {
              "id": 99,
              "tokenAt": "2025-10-03T15:30:00Z",
              "width": 4000,
              "height": 3000,
              "m_rotate": 90,
              "gpsInfo": {
                "country": "中国",
                "province": "浙江省",
                "city": "杭州市",
                "district": "西湖区"
              }
            }
            """.trimIndent()
        )
        assertNotNull(meta)
        assertTrue(meta!!.takenAtMs > 0L)
        assertEquals(3000, meta.width)
        assertEquals(4000, meta.height)
        assertEquals("浙江省 · 杭州市 · 西湖区", meta.locationText)
    }

    @Test
    fun `partitions selected targets, builds searchV2 payload, and intersects ref sets`() {
        val folders = listOf(
            SelectedFolderEntity("1", "s1", MtPhotosParser.PREFIX_PERSON + "7", MtPhotosParser.PREFIX_PERSON + "7", "宝宝"),
            SelectedFolderEntity("2", "s1", MtPhotosParser.PREFIX_PERSON + "9", MtPhotosParser.PREFIX_PERSON + "9", "妈妈"),
            SelectedFolderEntity("3", "s1", MtPhotosParser.PREFIX_LOC_CITY + "杭州市", MtPhotosParser.PREFIX_LOC_CITY + "杭州市", "杭州"),
            SelectedFolderEntity("4", "s1", MtPhotosParser.PREFIX_LOC_COUNTRY + "JP:日本", MtPhotosParser.PREFIX_LOC_COUNTRY + "JP:日本", "日本"),
            SelectedFolderEntity("5", "s1", MtPhotosParser.PREFIX_ALBUM + "18", MtPhotosParser.PREFIX_ALBUM + "18", "精选"),
            SelectedFolderEntity("6", "s1", MtPhotosParser.PREFIX_FOLDER + "42", MtPhotosParser.PREFIX_FOLDER + "42", "DCIM", includeSubfolders = true),
            SelectedFolderEntity("7", "s1", MtPhotosParser.PREFIX_MONTH + "2025-05", MtPhotosParser.PREFIX_MONTH + "2025-05", "2025-05")
        )
        val dims = MtPhotosParser.partitionSelectedTargets(folders)
        assertEquals(listOf(7L, 9L), dims.peopleIds)
        assertEquals(2, dims.locations.size)
        assertEquals("杭州市", dims.locations[0].cityOrLabel)
        assertFalse(dims.locations[0].isCountry)
        assertTrue(dims.locations[1].isCountry)
        assertEquals("JP", dims.locations[1].countryCode)
        assertEquals(listOf(18L), dims.albumIds)
        assertEquals(listOf(42L to true), dims.folderTargets)
        assertEquals(listOf("2025-05"), dims.months)

        val payloadOr = MtPhotosParser.buildSearchV2Payload(
            MtPhotosSearchCriteria(
                startDateMs = 1735689600000L,
                endDateMs = 1767225599999L,
                peopleIds = dims.peopleIds,
                peopleMatchAll = false,
                albumIds = dims.albumIds,
                placeL2 = "杭州市",
                photosOnly = true
            )
        )
        assertTrue(payloadOr.contains("\"tokenAtStart\":1735689600000"))
        assertTrue(payloadOr.contains("\"tokenAtEnd\":1767225599999"))
        assertTrue(payloadOr.contains("\"people\":[7,9]"))
        assertTrue(payloadOr.contains("\"peopleUseOr\":true"))
        assertTrue(payloadOr.contains("\"placeL2\":\"杭州市\""))
        assertTrue(payloadOr.contains("\"fileType\":\"image\""))

        val payloadAnd = MtPhotosParser.buildSearchV2Payload(
            MtPhotosSearchCriteria(
                peopleIds = dims.peopleIds,
                peopleMatchAll = true
            )
        )
        assertTrue(payloadAnd.contains("\"peopleUseOr\":false"))

        val setA = listOf(MtFileRefDto(id = 1L, md5 = "m1"), MtFileRefDto(id = 2L), MtFileRefDto(id = 3L))
        val setB = listOf(MtFileRefDto(id = 2L, fileName = "b.jpg", tokenAtMs = 12345L), MtFileRefDto(id = 3L), MtFileRefDto(id = 4L))
        val setC = listOf(MtFileRefDto(id = 2L, md5 = "m2"), MtFileRefDto(id = 5L))
        val common = MtPhotosParser.intersectRefSets(listOf(setA, setB, setC))
        assertEquals(1, common.size)
        assertEquals(2L, common[0].id)
        assertEquals("m2", common[0].md5)
        assertEquals("b.jpg", common[0].fileName)
        assertEquals(12345L, common[0].tokenAtMs)
    }

    @Test
    fun `parsePeopleList reads fileNums with fallbacks and excludes unnamed or hidden people`() {
        val raw = """
            [
              {"id": 10, "name": "郭忆寒", "fileNums": 256, "cover": "md5a", "isHide": false},
              {"id": 11, "name": " 郭忆阳 ", "fileNums": "48", "cover": "md5b", "isHide": false},
              {"id": 12, "name": "叶子", "fileNum": 95, "isHide": false},
              {"id": 13, "name": "郭彦明", "file_nums": 14, "isHide": false},
              {"id": 14, "name": "景仰英", "count": 7, "isHide": false},
              {"id": 15, "name": "", "fileNums": 33, "isHide": false},
              {"id": 16, "name": null, "fileNums": 21, "isHide": false},
              {"id": 17, "name": "   ", "fileNums": 19, "isHide": false},
              {"id": 18, "fileNums": 11, "isHide": false},
              {"id": 19, "name": "隐藏人物1", "fileNums": 88, "isHide": true},
              {"id": 20, "name": "隐藏人物2", "fileNums": 66, "is_hide": true}
            ]
        """.trimIndent()
        val parsed = MtPhotosParser.parsePeopleList(raw)
        assertEquals(5, parsed.size)
        assertEquals(listOf("郭忆寒", "郭忆阳", "叶子", "郭彦明", "景仰英"), parsed.map { it.name })
        assertEquals(listOf(256, 48, 95, 14, 7), parsed.map { it.fileNum })
        assertEquals("md5a", parsed[0].cover)
    }
}
