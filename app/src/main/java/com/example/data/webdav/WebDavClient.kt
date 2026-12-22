package com.example.data.webdav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 一次失败属于哪一类。分类的意义只在于**用户能做什么**，不是给日志看的。 */
enum class WebDavFailureKind {
    /** 地址 / 路径 / 文件配置有问题，用户得改配置。 */
    CONFIG,

    /** 401 / 403：口令不对，或者这个应用密码没有该目录的权限。 */
    AUTH,

    /** 连不上：DNS、TLS、超时、被拦截。 */
    NETWORK,

    /** 服务器回了非 2xx 但不是上面几类。 */
    SERVER,

    /** 对方给的内容不是一份合法的快照。**绝不能拿本机内容覆盖它。** */
    INVALID_CONTENT
}

class WebDavException(
    val kind: WebDavFailureKind,
    override val message: String,
    cause: Throwable? = null,
    /**
     * 服务端的 HTTP 状态码；本机侧的失败（连不上、地址不合法）为 null。
     *
     * 有它才能**按码判断「要不要重试」**：412 是「有人抢先写了」，重来一次就好；
     * 而靠在 message 里找 "412" 这种写法，改一句文案就会静默失效。
     */
    val code: Int? = null
) : Exception(message, cause)

/** 拉取结果。三态就够：没变、变了（带内容）、不存在。 */
sealed interface WebDavFetch {
    /** 304：自上次之后没有任何人写过。 */
    data object NotModified : WebDavFetch

    /** 200：文件在，内容与 ETag 一起给出。ETag 可能为 null（个别服务端不给）。 */
    data class Body(val text: String, val etag: String?) : WebDavFetch

    /** 404：文件还不存在 —— 第一次同步就是这样，不是错误。 */
    data object Missing : WebDavFetch
}

/**
 * 一个**只做四件事**的 WebDAV 客户端：GET / PUT / MKCOL / 错误归一。
 *
 * ## 为什么不是通用 WebDAV 库
 *
 * 这个功能要的只是「读一个 JSON 文件、写回一个 JSON 文件」。PROPFIND 列目录、
 * LOCK 独占写、XML 解析这些东西本 App 一个都用不上，而每引一样就多一份
 * 「某个服务端又不兼容」的可能。坚果云 / Nextcloud / 群晖 / Alist 这几家
 * 对 `GET` + `PUT` + Basic 认证都是通的，这够了。
 *
 * ## ETag 不是必需项
 *
 * 有服务端（尤其是一些网关）不返回 ETag。这时 [WebDavFetch.Body.etag] 为 null，
 * 合并逻辑退化成「每次都读全文再比内容哈希」—— 多花一次流量，结论一样。
 * 不能因为拿不到 ETag 就拒绝工作。
 */
interface WebDavClient {
    suspend fun fetch(url: String, username: String, password: String, etag: String?): WebDavFetch
    suspend fun upload(url: String, username: String, password: String, text: String, ifMatch: String?): String?
    suspend fun verify(url: String, username: String, password: String)
}

/**
 * OkHttp 实现。
 *
 * 抽成接口只为一件事：**同步编排（拉 → 合 → 推、412 重试、回声抑制）
 * 必须能离线测**。那段逻辑比 HTTP 本身复杂得多，而用真网络去测它，
 * 就会变成"只有连上网、且服务器恰好配合"才跑得起来的测试。
 */
class OkHttpWebDavClient(
    private val http: OkHttpClient = defaultClient()
) : WebDavClient {

    /**
     * 条件读取。[etag] 非 null 时带 `If-None-Match`，服务器回 304 就一个字节都不传。
     */
    override suspend fun fetch(
        url: String,
        username: String,
        password: String,
        etag: String?
    ): WebDavFetch = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url.toHttpUrlOrNull() ?: throw invalidUrl(url))
            .applyAuth(username, password)
            .apply { if (!etag.isNullOrBlank()) header("If-None-Match", etag) }
            .get()
            .build()

        execute(request) { response ->
            when {
                response.code == 304 -> WebDavFetch.NotModified
                response.code == 404 -> WebDavFetch.Missing
                response.isSuccessful -> WebDavFetch.Body(
                    text = response.body?.string().orEmpty(),
                    etag = response.header("ETag")
                )
                else -> throw httpFailure(response.code, response.message)
            }
        }
    }

    /**
     * 写入。[ifMatch] 非 null 时带 `If-Match`：服务器上那份已经被别人改过就回 412，
     * 由调用方重新合并再来一次。**这个头是「两份改动不会互相覆盖」的关键。**
     *
     * 父目录不存在（409/404）时自动逐级 MKCOL 后重试一次 —— 第一次往一个新目录里写
     * 就是这种情况，不该让用户切到网页端手动建文件夹。
     *
     * @return 服务端新给的 ETag（可能为 null）。
     */
    override suspend fun upload(
        url: String,
        username: String,
        password: String,
        text: String,
        ifMatch: String?
    ): String? = withContext(Dispatchers.IO) {
        when (val first = put(url, username, password, text, ifMatch)) {
            is PutOutcome.Written -> first.etag
            is PutOutcome.NeedCollection -> {
                ensureParentCollections(url, username, password)
                when (val second = put(url, username, password, text, ifMatch)) {
                    is PutOutcome.Written -> second.etag
                    is PutOutcome.NeedCollection -> throw WebDavException(
                        WebDavFailureKind.CONFIG,
                        "目录建不起来，请检查地址里的路径（或先在网盘网页端建好这个文件夹）"
                    )
                }
            }
        }
    }

    /**
     * 只验证「地址 + 账号 + 目录」这三件事，**不写任何东西**。
     *
     * 用 GET 而不是 PROPFIND：能读才算真的能用，而「PROPFIND 成功、GET 被网关挡掉」
     * 的情况是见过的。文件不存在也算通 —— 404 说明认证与路径都已经过了。
     */
    override suspend fun verify(url: String, username: String, password: String) {
        fetch(url, username, password, etag = null)
    }

    // ------------------------------------------------------------------ 内部

    private sealed interface PutOutcome {
        data class Written(val etag: String?) : PutOutcome

        /** 父目录不存在，值得建一次再重试。 */
        data object NeedCollection : PutOutcome
    }

    private fun put(
        url: String,
        username: String,
        password: String,
        text: String,
        ifMatch: String?
    ): PutOutcome {
        val request = Request.Builder()
            .url(url.toHttpUrlOrNull() ?: throw invalidUrl(url))
            .applyAuth(username, password)
            .apply { if (!ifMatch.isNullOrBlank()) header("If-Match", ifMatch) }
            .put(text.toRequestBody(JSON))
            .build()
        return execute(request) { response ->
            when {
                response.isSuccessful -> PutOutcome.Written(response.header("ETag"))
                // 409 Conflict 是 WebDAV 里「父集合不存在」的标准回答；
                // 少数服务端给 404，两种都按同一件事处理。
                response.code == 409 || response.code == 404 -> PutOutcome.NeedCollection
                else -> throw httpFailure(response.code, response.message)
            }
        }
    }

    /**
     * 建父目录，从最浅一层开始逐级 MKCOL。
     *
     * 已存在时服务器回 405（Not Allowed）或 301，都算成功；
     * 其它失败**不抛**：真正的结论由紧随其后的那次 PUT 给出 ——
     * 目录建不成就一定写不进去，而 PUT 的错误信息更具体。
     */
    private fun ensureParentCollections(url: String, username: String, password: String) {
        val parsed = url.toHttpUrlOrNull() ?: return
        val host = "${parsed.scheme}://${parsed.host}:${parsed.port}"
        val segments = parsed.pathSegments.filter { it.isNotEmpty() }.dropLast(1)
        if (segments.isEmpty()) return
        for (depth in 1..segments.size) {
            val target = "$host/" + segments.take(depth).joinToString("/")
            val request = Request.Builder()
                .url(target.toHttpUrlOrNull() ?: continue)
                .applyAuth(username, password)
                .method("MKCOL", null)
                .build()
            runCatching { http.newCall(request).execute().close() }
        }
    }

    private fun <T> execute(request: Request, read: (okhttp3.Response) -> T): T {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw WebDavException(
                WebDavFailureKind.NETWORK,
                "连不上服务器：${e.message ?: "网络不可用"}",
                e
            )
        }
        response.use { return read(it) }
    }

    private fun invalidUrl(url: String) = WebDavException(
        WebDavFailureKind.CONFIG,
        "地址不合法：$url"
    )

    private fun Request.Builder.applyAuth(username: String, password: String): Request.Builder =
        apply {
            if (username.isNotBlank() || password.isNotBlank()) {
                header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
            }
        }

    private fun httpFailure(code: Int, message: String): WebDavException = when (code) {
        401, 403 -> WebDavException(
            WebDavFailureKind.AUTH,
            "账号或密码不正确（HTTP $code）。坚果云这类服务要用「应用密码」，不是登录密码。",
            code = code
        )
        404 -> WebDavException(WebDavFailureKind.CONFIG, "路径不存在（HTTP 404）", code = code)
        409 -> WebDavException(WebDavFailureKind.CONFIG, "目录不存在（HTTP 409）", code = code)
        412 -> WebDavException(WebDavFailureKind.SERVER, "文件已被其他设备更新（HTTP 412）", code = code)
        507 -> WebDavException(WebDavFailureKind.SERVER, "服务器空间不足（HTTP 507）", code = code)
        // 重定向已经被 OkHttp 跟过一次还回到这里，多半是 http → https 或路径改写。
        301, 302, 303, 307, 308 -> WebDavException(
            WebDavFailureKind.CONFIG,
            "地址被服务器重定向（HTTP $code），请改成它以 https 开头或检查路径",
            code = code
        )
        else -> WebDavException(
            WebDavFailureKind.SERVER,
            "服务器返回 " + code + (if (message.isBlank()) "" else "：" + message),
            code = code
        )
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()

        /**
         * 超时给得比"默认值"宽：坚果云在早上高峰期经常 5 秒才回第一个字节，
         * 而这份文件只有几十 KB。给短了，用户看到的是「同步时好时坏」。
         */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
