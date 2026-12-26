package com.local.ktv

/**
 * 识别源站下发的「版权提示 / 广告」媒体地址（引导加客服的图片+语音或提示视频）。
 *
 * 源站在点歌时对**有版权限制的歌曲**不会返回歌曲文件，而是返回一段提示视频地址
 * （历史上出现过 `http://gz.ac16.vip/ad_files/my_ad_video.ts`、wb66/demo、纯 IP、
 * `pub-*.r2.dev/ss/` 等形态）。这段视频能通过 [SongFileValidator] 的内容校验
 * （≥6MB / ≥60s / TS 包完整），不拦就会被当成歌曲下载、缓存并播放。
 *
 * 因此地址必须过 [isTrustedSongUrl]：
 * 1. 非 http(s) → 不可信；
 * 2. 命中提示/广告特征（路径 `/ad_files/`、`my_ad_video`、域名 `*.ac16.vip`）；
 * 3. wb66 / demo 关键字、纯 IP 主机、R2 测试桶；
 * 4. URL 里的媒体文件名（`.ts`/`.mp4` 等）与点歌编号不一致（真源恒为 `/<musicno>.ts`）。
 */
object AdVideoFilter {

    private val AD_MARKERS = listOf("/ad_files/", "my_ad_video")
    private val AD_HOSTS = listOf("ac16.vip")
    private val DEMO_KEYWORDS = listOf("wb66", "demo")
    private val IPV4_HOST = Regex("^https?://\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?/", RegexOption.IGNORE_CASE)
    private val R2_DEMO = Regex("pub-[a-z0-9]+\\.r2\\.dev/ss/", RegexOption.IGNORE_CASE)
    /** 媒体文件名主体：真源恒为 `/<musicno>.ts`（也兼容其它扩展名）；提示视频常叫 `my_ad_video` / `copyright` 等。 */
    private val MEDIA_BASENAME =
        Regex("/([^/?]+)\\.(?:ts|ls|mp4|mkv|flv|avi|mov)(?:\\?|$)", RegexOption.IGNORE_CASE)

    /** 命中提示/广告域名或路径特征。 */
    @JvmStatic
    fun isAdVideo(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val lower = url.lowercase()
        if (AD_MARKERS.any { lower.contains(it) }) return true
        val host = hostOf(url) ?: return false
        return AD_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    /** 命中 demo/测试资源特征：wb66|demo、纯 IP、R2 测试桶。 */
    @JvmStatic
    fun isDemoUrl(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val lower = url.lowercase()
        if (DEMO_KEYWORDS.any { lower.contains(it) }) return true
        if (IPV4_HOST.containsMatchIn(url)) return true
        if (R2_DEMO.containsMatchIn(url)) return true
        return false
    }

    /**
     * 统一可信校验。
     *
     * @param musicno 点歌编号；只传「从 `song.filename` 推出」的编号（数据库主键可能不是
     *                点歌编号，拿去比对会把正常地址误杀）。null/空时跳过文件名规则。
     */
    @JvmStatic
    fun isTrustedSongUrl(url: String?, musicno: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        if (isAdVideo(url) || isDemoUrl(url)) return false
        val name = MEDIA_BASENAME.find(url)?.groupValues?.getOrNull(1)
        if (name != null && !musicno.isNullOrEmpty() && name != musicno) return false
        return true
    }

    private fun hostOf(url: String): String? =
        runCatching { java.net.URI(url).host?.lowercase() }.getOrNull()
}
