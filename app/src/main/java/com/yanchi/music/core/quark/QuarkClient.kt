package com.yanchi.music.core.quark

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 夸克网盘客户端：分享链接 → 转存到「砚听音乐」目录 → 拿直链。
 *
 * 六步流程来自 musicdl 的 QuarkParser（逐项核对过，2026-12-09 用真 Cookie 跑通，耗时 1.7s）：
 *  1. POST drive-h/share/sharepage/token        取 stoken
 *  2. GET  drive-h/share/sharepage/detail       列出分享内容，取 fid / share_fid_token
 *  3. 目录：POST file/info/path_list 查 /砚听音乐，没有就 POST file 建一个
 *  4. POST drive-pc/share/sharepage/save        to_pdir_fid 指到上面那个目录，取 task_id
 *  5. GET  drive-pc/clouddrive/task             取 save_as.save_as_top_fids[0]
 *  6. POST drive-pc/clouddrive/file/download    取 download_url
 *
 * 两个实测坑：
 *  - 直链必须带夸克 Cookie，否则回调拒绝：`require login [auth not found]`（裸 403 XML）。
 *  - 删除文件必须带 current_dir_fid，只给 file_list 会报「current_dir_fid,filelist 不能同时为空」。
 */
class QuarkClient(private val cookie: String) {

    companion object {
        /** 转存落地的专用目录，播放一首进一个，App 启动时清空上一次的残留 */
        const val DIR_NAME = "砚听音乐"

        private const val HOST = "https://drive-h.quark.cn/1/clouddrive"
        private const val PC = "https://drive-pc.quark.cn/1/clouddrive"
        private const val UA_JSON =
            "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/94.0.4606.71 Safari/537.36 Core/1.94.225.400 QQBrowser/12.2.5544.400"
        private const val UA_DOWNLOAD =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "quark-cloud-drive/2.5.56 Chrome/100.0.4896.160 Electron/18.3.5.12-a038f7b798 " +
                "Safari/537.36 Channel/pckk_other_ch"
        private const val JSON = "application/json; charset=utf-8"

        /** 从登录态里拿夸克 Cookie；没登录返回 null */
        fun cookie(): String? = CookieStore.cookieFor("pan.quark.cn")?.takeIf { it.isNotBlank() }
    }

    private val json = Json { ignoreUnknownKeys = true }

    data class Staged(val fid: String, val downloadUrl: String, val fileName: String)

    fun hasLogin(): Boolean = cookie.isNotBlank()

    private fun api(base: String, extra: Map<String, String> = emptyMap()): String {
        val b = base.toHttpUrl().newBuilder()
            .addQueryParameter("pr", "ucpro")
            .addQueryParameter("fr", "pc")
            .addQueryParameter("uc_param_str", "")
            .addQueryParameter("__dt", "1200")
            .addQueryParameter("__t", System.currentTimeMillis().toString())
        extra.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build().toString()
    }

    private fun call(url: String, method: String, body: String?, ua: String): JsonObject? {
        val media = JSON.toMediaType()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Cookie", cookie)
            .header("Referer", "https://pan.quark.cn/")
            .header("Origin", "https://pan.quark.cn")
            .header("Accept", "application/json, text/plain, */*")
            .apply {
                if (method == "POST") post((body ?: "{}").toRequestBody(media)) else get()
            }
            .build()
        return runCatching {
            Http.rawClient.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                val code = root?.get("code")?.jsonPrimitive?.intOrNull
                if (!resp.isSuccessful || (code != null && code != 0)) {
                    YLog.w(
                        "quark",
                        "HTTP ${resp.code} code=$code ${root?.get("message")?.jsonPrimitive?.contentOrNull} " +
                            "url=${url.substringBefore('?').takeLast(46)}",
                    )
                }
                root
            }
        }.getOrElse {
            YLog.w("quark", "请求异常: ${it.message}")
            null
        }
    }

    /**
     * 在根目录里按名字找已存在的目录。
     *
     * 为什么需要这条：真机日志里 `file/info/path_list` 会间歇性返回
     * `HTTP 500 code=15000 inner error`（夸克服务端内部错误，requestId 每次都不同），
     * 而目录其实已经建好了；同一个时间点再 POST file 建目录又会撞 `code=23008 file is doloading[同名冲突]`。
     * 所以这两条路都得留一条「直接列根目录找同名 fid」的兜底，不然启动清空会误判成「找不到目录」。
     */
    private suspend fun findInRoot(name: String): String? {
        var page = 1
        while (page <= 4) {
            val root = call(
                api("$PC/file/sort", mapOf("pdir_fid" to "0", "_page" to page.toString(), "_size" to "50", "_fetch_total" to "1")),
                "GET", null, UA_JSON,
            ) ?: return null
            val list = root["data"]?.jsonObject?.get("list")?.jsonArray ?: return null
            for (e in list) {
                val o = e.jsonObject
                val fileName = o["file_name"]?.jsonPrimitive?.contentOrNull
                val isDir = o["dir"]?.jsonPrimitive?.contentOrNull == "true" ||
                    o["dir"]?.jsonPrimitive?.intOrNull == 1
                if (fileName == name && isDir) {
                    val fid = o["fid"]?.jsonPrimitive?.contentOrNull
                    if (!fid.isNullOrBlank()) return fid
                }
            }
            page++
        }
        return null
    }

    /** 确保 /砚听音乐 存在，返回它的目录 fid */
    suspend fun ensureDir(name: String = DIR_NAME): String? = withContext(Dispatchers.IO) {
        // 先查（path_list 偶发 15000，重试一次）
        var found: String? = null
        var attempt = 0
        while (found.isNullOrBlank() && attempt < 2) {
            found = call(
                api("$PC/file/info/path_list"),
                "POST",
                jsonObjectOf("file_path", "/$name").toString(),
                UA_JSON,
            )?.get("data")?.jsonArray?.firstOrNull()?.jsonObject?.get("fid")?.jsonPrimitive?.contentOrNull
            attempt++
        }
        if (!found.isNullOrBlank()) return@withContext found

        // path_list 不通时直接列根目录找，别急着建
        findInRoot(name)?.let {
            YLog.i("quark", "path_list 不可用，从根目录列表找到 /$name ($it)")
            return@withContext it
        }

        // 再建
        val created = call(
            api("$PC/file"),
            "POST",
            """{"pdir_fid":"0","file_name":"$name","dir_path":"","dir":true}""",
            UA_JSON,
        )?.get("data")?.jsonObject?.get("fid")?.jsonPrimitive?.contentOrNull
        if (!created.isNullOrBlank()) {
            YLog.i("quark", "已创建目录 /$name ($created)")
            return@withContext created
        }
        // 23008 同名冲突：说明目录本来就存在，回去找
        val again = findInRoot(name)
        if (again != null) YLog.i("quark", "建目录撞同名，改用已有目录 /$name ($again)")
        again
    }

    /** 列出目录里的文件（只返回 fid，用于清空） */
    suspend fun listDir(dirFid: String): List<String> = withContext(Dispatchers.IO) {
        val root = call(
            api("$PC/file/sort", mapOf("pdir_fid" to dirFid, "_page" to "1", "_size" to "100", "_fetch_total" to "1")),
            "GET", null, UA_JSON,
        ) ?: return@withContext emptyList()
        root["data"]?.jsonObject?.get("list")?.jsonArray?.mapNotNull {
            it.jsonObject["fid"]?.jsonPrimitive?.contentOrNull
        } ?: emptyList()
    }

    /** 清空目录，返回删掉的条数 */
    suspend fun clearDir(dirFid: String): Int = withContext(Dispatchers.IO) {
        val fids = listDir(dirFid)
        if (fids.isEmpty()) return@withContext 0
        val body = """{"action_type":2,"file_list":[${fids.joinToString(",") { "\"$it\"" }}],"exclude_fids":[],"current_dir_fid":"$dirFid"}"""
        val ok = call(api("$PC/file/delete"), "POST", body, UA_JSON)
            ?.get("code")?.jsonPrimitive?.intOrNull == 0
        if (ok) YLog.i("quark", "清空目录 $dirFid：删除 ${fids.size} 个文件")
        else YLog.w("quark", "清空目录失败 $dirFid")
        if (ok) fids.size else 0
    }

    /** 分享链接 → 转存到 dirFid → 直链（直链必须带 Cookie 才能下） */
    suspend fun transfer(shareUrl: String, dirFid: String): Staged? = withContext(Dispatchers.IO) {
        val pwdId = shareUrl.substringAfterLast('/').substringBefore('?').substringBefore(' ')
        if (pwdId.isBlank()) return@withContext null

        // 1. stoken
        val token = call(
            api("$HOST/share/sharepage/token"),
            "POST",
            """{"pwd_id":"$pwdId","passcode":"","support_visit_limit_private_share":"true"}""",
            UA_JSON,
        )?.get("data")?.jsonObject?.get("stoken")?.jsonPrimitive?.contentOrNull
        if (token.isNullOrBlank()) {
            YLog.w("quark", "取 stoken 失败 pwd_id=$pwdId")
            return@withContext null
        }

        // 2. 分享内容
        val detail = call(
            api(
                "$HOST/share/sharepage/detail",
                mapOf(
                    "ver" to "2", "pwd_id" to pwdId, "stoken" to token, "pdir_fid" to "0",
                    "force" to "0", "_page" to "1", "_size" to "50", "_fetch_banner" to "1",
                    "_fetch_share" to "1", "fetch_relate_conversation" to "1", "_fetch_total" to "1",
                    "_sort" to "file_type:asc,file_name:asc",
                ),
            ),
            "GET", null, UA_JSON,
        )?.get("data")?.jsonObject?.get("list")?.jsonArray
        if (detail.isNullOrEmpty()) {
            YLog.w("quark", "分享里没有文件 pwd_id=$pwdId")
            return@withContext null
        }
        // 取最大的文件（分享里可能夹着封面图之类的小文件）
        val file = detail.mapNotNull { it.jsonObject }.maxByOrNull {
            it["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        } ?: return@withContext null
        val fid = file["fid"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
        val fidToken = file["share_fid_token"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
        val fileName = file["file_name"]?.jsonPrimitive?.contentOrNull.orEmpty()

        // 3. 转存（to_pdir_fid 指向专用目录，不落「来自：分享」）
        val taskId = call(
            api("$PC/share/sharepage/save"),
            "POST",
            """{"pwd_id":"$pwdId","stoken":"$token","pdir_fid":"0","to_pdir_fid":"$dirFid",""" +
                """"fid_list":["$fid"],"fid_token_list":["$fidToken"],"scene":"link"}""",
            UA_JSON,
        )?.get("data")?.jsonObject?.get("task_id")?.jsonPrimitive?.contentOrNull
        if (taskId.isNullOrBlank()) {
            YLog.w("quark", "转存失败 pwd_id=$pwdId")
            return@withContext null
        }

        // 4. 等任务完成
        var savedFid: String? = null
        for (i in 0 until 6) {
            val task = call(
                api("$PC/task", mapOf("task_id" to taskId, "retry_index" to i.toString())),
                "GET", null, UA_JSON,
            )
            savedFid = task?.get("data")?.jsonObject?.get("save_as")?.jsonObject
                ?.get("save_as_top_fids")?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
            if (!savedFid.isNullOrBlank()) break
            kotlinx.coroutines.delay(300)
        }
        if (savedFid.isNullOrBlank()) {
            YLog.w("quark", "转存任务没完成 task=$taskId")
            return@withContext null
        }

        // 5. 直链
        val dl = call(
            api("$PC/file/download"),
            "POST",
            """{"fids":["$savedFid"]}""",
            UA_DOWNLOAD,
        )?.get("data")?.jsonArray?.firstOrNull()?.jsonObject?.get("download_url")?.jsonPrimitive?.contentOrNull
        if (dl.isNullOrBlank()) {
            YLog.w("quark", "取直链失败 fid=$savedFid")
            return@withContext null
        }
        YLog.i("quark", "转存完成 $fileName → $savedFid")
        Staged(savedFid, dl, fileName)
    }

    /** 删掉单个文件（播放失败时顺手清理） */
    suspend fun delete(fid: String, dirFid: String) {
        withContext(Dispatchers.IO) {
            call(
                api("$PC/file/delete"),
                "POST",
                """{"action_type":2,"file_list":["$fid"],"exclude_fids":[],"current_dir_fid":"$dirFid"}""",
                UA_JSON,
            )
        }
    }

    private fun jsonObjectOf(key: String, value: String): JsonObject =
        json.parseToJsonElement("""{"$key":"$value"}""").jsonObject

    /** 直链播放要带的头：夸克 CDN 会校验登录态 */
    fun downloadHeaders(): Map<String, String> = mapOf(
        "Cookie" to cookie,
        "User-Agent" to UA_DOWNLOAD,
        "Referer" to "https://pan.quark.cn/",
    )
}
