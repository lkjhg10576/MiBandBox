package com.lkjhg.bandbox.feature.lyrics

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumArtTest {
    @Test
    fun neteaseUsesHttpsAndRejectsUnrelatedHosts() = runBlocking {
        val client = MusicLyricsClient {
            """{"code":200,"result":{"songs":[
                {"id":1,"name":"甲","al":{"picUrl":"http://p1.music.126.net/a.jpg"},"publishTime":1003334400007},
                {"id":2,"name":"乙","al":{"picUrl":"https://p1.music.126.net.example.com/a.jpg"}}
            ]}}"""
        }
        val songs = client.search(LyricsSource.NETEASE, "甲")
        assertEquals("https://p1.music.126.net/a.jpg", songs[0].coverUrl)
        assertEquals("2001-10-18", songs[0].releaseDate)
        assertEquals("", songs[1].coverUrl)
    }

    @Test
    fun qqHandlesBothSearchFormatsAndGroupedEditions() = runBlocking {
        val client = MusicLyricsClient {
            """{"code":0,"data":{"song":{"list":[
                {"songid":1,"songname":"甲","albummid":"012ABC","pubtime":1003334400,
                 "grp":[{"id":2,"name":"甲","album":{"mid":"DEF123"},"time_public":"2002-03-01"}]},
                {"id":3,"name":"乙","albummid":"../other"}
            ]}}}"""
        }
        val songs = client.search(LyricsSource.QQ, "甲")
        assertTrue(songs[0].coverUrl.endsWith("T002R1200x1200M000012ABC.jpg"))
        assertTrue(songs[1].coverUrl.endsWith("T002R1200x1200M000DEF123.jpg"))
        assertEquals("", songs[2].coverUrl)
        assertEquals(listOf("2001-10-18", "2002-03-01", ""), songs.map { it.releaseDate })
    }

    @Test
    fun samplesDistinctZonesAndKeepsMonochromeGradientsVisible() {
        val stripes = intArrayOf(0xffff0022.toInt(), 0xff119900.toInt(), 0xff0022ff.toInt())
        val palette = albumPalette(IntArray(4096) { stripes[it * 3 / 4096] })
        for ((i, color) in palette.withIndex()) {
            val rgb = color.drop(1).chunked(2).map { it.toInt(16) }
            assertEquals(rgb.max(), rgb[i])
            assertTrue(rgb.max() <= 112)
        }
        for (solid in listOf(-1, 0xff000000.toInt(), 0xff221155.toInt(), 0)) {
            val stops = albumPalette(IntArray(4096) { solid })
            assertEquals(3, stops.distinct().size)
            assertTrue(stops.all { it.matches(Regex("#[0-9A-F]{6}")) })
        }
    }
}
