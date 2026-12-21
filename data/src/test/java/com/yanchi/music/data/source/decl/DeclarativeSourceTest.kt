package com.yanchi.music.data.source.decl

import com.yanchi.music.data.model.Quality
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 拿**真实接口**跑一遍声明式源，不打桩、不造数据。
 *
 * 为什么要在 JVM 上测而不是只在模拟器上测：lite30 那台 AOSP 镜像的系统根证书不全，
 * 这批域名（含本来就能用的网易云）在它上面一律 `Trust anchor for certification path not found`，
 * 那条路测不出「配置写得对不对」，只能测出「模拟器连不上」。这里直接走宿主机网络，
 * 跑的是同一份 `SourceConfigParser` + `DeclarativeSource`，能真正确认字段路径、正则、降级链。
 *
 * 需要联网。跑法：`gradle :data:testReleaseUnitTest --tests "*DeclarativeSourceTest*"`
 */
class DeclarativeSourceTest {

    private fun configOf(name: String): SourceConfig {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/assets/sources/$name")
            if (f.exists()) return SourceConfigParser.parse(f.readText())
            dir = dir.parentFile
        }
        error("找不到 assets/sources/$name")
    }

    private fun source(name: String) = DeclarativeSource(configOf(name))

    private fun dump(tag: String, songs: List<com.yanchi.music.data.model.Song>) {
        println("[$tag] ${songs.size} 条")
        songs.take(5).forEach {
            println("   ${it.id} | ${it.title} | ${it.artist} | ${it.album} | ${it.durationMs}ms | ${it.coverUrl}")
        }
    }

    @Test
    fun itunes_json模式() = runBlocking {
        val s = source("itunes.json")
        val songs = s.search("青花瓷", 0, 5)
        dump("itunes", songs)

        assertTrue("iTunes 应搜到结果", songs.isNotEmpty())
        songs.forEach {
            assertTrue("id 不能为空", it.id.isNotBlank())
            assertTrue("title 不能为空", it.title.isNotBlank())
            assertEquals("时长照实写 30 秒试听", 30_000L, it.durationMs)
            assertTrue("previewUrl 必须带出来", it.extra.startsWith("http"))
            it.coverUrl?.let { c -> assertTrue("封面应换成 600x600：$c", c.contains("600x600")) }
        }

        val st = s.resolveStream(songs.first(), Quality.STANDARD)!!
        assertEquals("取流就是 extra 里的试听直链", songs.first().extra, st.url)
    }

    @Test
    fun audius_json加直链构造() = runBlocking {
        val s = source("audius.json")
        val songs = s.search("lofi", 0, 5)
        dump("audius", songs)

        assertTrue("Audius 应搜到结果", songs.isNotEmpty())
        songs.forEach {
            assertTrue("id 要带 audius: 前缀", it.id.startsWith("audius:"))
            assertTrue("时长应已从秒换算成毫秒", it.durationMs > 0)
        }

        val st = s.resolveStream(songs.first(), Quality.EXHIGH)!!
        assertTrue("直链应是 /stream 接口：${st.url}", st.url.contains("/stream"))
        assertTrue("直链要带 app_name", st.url.contains("app_name=musicdl"))
    }

    @Test
    fun kuwo_多档降级() = runBlocking {
        val s = source("kuwo.json")
        val songs = s.search("青花瓷", 0, 10)
        dump("kuwo", songs)

        assertTrue("酷我应搜到结果", songs.isNotEmpty())

        // 要标准档：配置里的无损/极高两档应被 rank 过滤掉，只剩 128kmp3
        val st = s.resolveStream(songs.first(), Quality.STANDARD)
        if (st != null) {
            println("   酷我取流 -> ${st.quality} ${st.format} ${st.url.take(80)}")
            assertEquals("要标准档就只能落 STANDARD", Quality.STANDARD, st.quality)
        }
    }

    @Test
    fun xmfwav_正则模式() = runBlocking {
        val s = source("xmfwav.json")

        // 这个站从本机出口和模拟器出口都是 503（回包是上游 Envoy 的
        // "upstream connect error ... reset reason: connection timeout"，不是站点自己的错误页）。
        // 拿不到真实页面就不断言、也不假装通过——标成 skip，等真机上验。
        val songs = try {
            s.search("青花瓷", 0, 10)
        } catch (e: Throwable) {
            dump("xmfwav(不可达)", emptyList())
            println("   ${e.message}")
            org.junit.Assume.assumeTrue("xmfwav 出口不可达，跳过：${e.message}", false)
            return@runBlocking
        }

        dump("xmfwav", songs)

        assertTrue("小蜜蜂应搜到结果", songs.isNotEmpty())
        songs.forEach {
            assertTrue("id 应该是纯数字：${it.id}", it.id.all { c -> c.isDigit() })
            assertTrue("extra 应是详情页路径：${it.extra}", it.extra == "/song/${it.id}")
            assertTrue("title 不该残留标签：${it.title}", !it.title.contains('<'))
        }

        val st = s.resolveStream(songs.first(), Quality.HIGH)
        if (st != null) {
            println("   小蜜蜂直链 -> ${st.format} ${st.url}")
            assertTrue("直链必须 https", st.url.startsWith("https://"))
        }
    }
}
