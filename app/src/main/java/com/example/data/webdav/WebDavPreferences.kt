package com.example.data.webdav

import android.content.Context
import android.content.SharedPreferences
import com.example.data.security.SecureAccountStorage

/**
 * WebDAV 的配置与**同步水位**。
 *
 * 配置（地址 / 账号 / 密码）用户输入；水位（`lastEtag` / `lastPushedHash`）
 * 是这个类自己的账本，用户看不见但整套合并逻辑靠它：
 *
 * - `lastEtag` 是**上一次读到或写成功时**服务器给的那枚 ETag。下次拉取带
 *   `If-None-Match`，304 就说明"没有任何人动过这个文件"，一个字节都不用下载。
 * - `lastPushedHash` 是**上一次成功写入的那份内容**的 SHA-256。它挡住的是
 *   "自己写 → 自己触发 → 又写一遍"的回声：导入远端数据会改库、改库会触发自动保存，
 *   而那时导出的内容往往和刚写上去的一模一样，凭这枚哈希直接跳过。
 *
 * 密码**不落明文**：走 [SecureAccountStorage.sealSecret]（AndroidKeyStore AES-GCM）。
 * 文件本身不加密是用户的明确要求，但"把口令明文写进 SharedPreferences"是另一件事 ——
 * 前者是共享数据的取舍，后者只是省事。
 */
class WebDavPreferences(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    /** 复用账号那套 Keystore 密钥来密封口令，见 [sealSecret] 的说明。 */
    private val sealer: SecureAccountStorage = SecureAccountStorage(appContext, SEALER_PREF_NAME)

    var url: String
        get() = prefs.getString(KEY_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_URL, normalizeUrl(value)).apply()

    var username: String
        get() = prefs.getString(KEY_USER, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_USER, value.trim()).apply()

    /** 明文只在这里进出，落盘一律是密文。解不开（密钥被作废）时按"没配密码"处理。 */
    var password: String
        get() = prefs.getString(KEY_PASSWORD, null)?.let { sealed ->
            runCatching { sealer.openSecret(sealed) }.getOrNull()
        }.orEmpty()
        set(value) {
            val editor = prefs.edit()
            if (value.isBlank()) {
                editor.remove(KEY_PASSWORD)
            } else {
                // 密封这一步可能抛（设备没有可用密钥库）。抛出去比静默存明文好：
                // 调用方会把它显示成"这台设备无法安全保存密码"，用户还能改主意。
                editor.putString(KEY_PASSWORD, sealer.sealSecret(value))
            }
            editor.apply()
        }

    /**
     * 自动同步总开关。**默认开**：用户既然填了地址，就是要它自己跑 ——
     * 让他每次手动点一下才叫同步，那不叫同步。
     */
    var autoSync: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SYNC, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SYNC, value).apply()

    /** 服务器上的文件名。跟地址分开存，方便用户改目录而不重填文件名。 */
    var fileName: String
        get() = prefs.getString(KEY_FILE_NAME, DEFAULT_FILE_NAME).orEmpty()
        set(value) = prefs.edit().putString(KEY_FILE_NAME, value.trim().ifBlank { DEFAULT_FILE_NAME }).apply()

    /** 上一次看到 / 写成功时的 ETag。null = 还没跟这个文件打过交道。 */
    var lastEtag: String?
        get() = prefs.getString(KEY_ETAG, null)
        set(value) = prefs.edit().putString(KEY_ETAG, value).apply()

    /** 上一次成功写入的内容哈希（SHA-256，十六进制）。 */
    var lastPushedHash: String?
        get() = prefs.getString(KEY_PUSH_HASH, null)
        set(value) = prefs.edit().putString(KEY_PUSH_HASH, value).apply()

    var lastSyncedAt: Long
        get() = prefs.getLong(KEY_LAST_SYNCED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_SYNCED_AT, value).apply()

    var lastError: String?
        get() = prefs.getString(KEY_LAST_ERROR, null)
        set(value) = prefs.edit().putString(KEY_LAST_ERROR, value).apply()

    var lastErrorAt: Long
        get() = prefs.getLong(KEY_LAST_ERROR_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_ERROR_AT, value).apply()

    /** 最近一次成功同步时文件里有多少条待办（含墓碑），给界面一句人话。 */
    var lastTaskCount: Int
        get() = prefs.getInt(KEY_LAST_TASK_COUNT, -1)
        set(value) = prefs.edit().putInt(KEY_LAST_TASK_COUNT, value).apply()

    /** 本地副本最后一次写入时间（本地一份的备份）。 */
    var lastLocalCopyAt: Long
        get() = prefs.getLong(KEY_LAST_LOCAL_COPY_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_LOCAL_COPY_AT, value).apply()

    /**
     * 完整的目标地址：目录 + 文件名。
     *
     * 用户可能填到目录（以 `/` 结尾）也可能直接填到文件，两种都认：
     * 以 `/` 结尾就补文件名，否则原样当文件路径。
     */
    fun targetUrl(): String {
        val base = normalizeUrl(url).trimEnd('/')
        if (base.isEmpty()) return ""
        val name = fileName.trim().ifBlank { DEFAULT_FILE_NAME }
        // 用户把完整文件地址填进来的情况：末段已经带 `.json`，就不再拼一层。
        return if (base.endsWith(".json", ignoreCase = true)) base else "$base/$name"
    }

    fun isConfigured(): Boolean = url.isNotBlank()

    fun hasPassword(): Boolean = password.isNotBlank()

    /**
     * 清空配置。**同时清水位** —— 换了账号或文件路径之后，
     * 拿旧 ETag 去条件请求只会得到一堆无意义的 200，而旧哈希还会让第一次
     * 上传被误判成"内容没变"。
     */
    fun clear() {
        prefs.edit()
            .remove(KEY_URL)
            .remove(KEY_USER)
            .remove(KEY_PASSWORD)
            .remove(KEY_ETAG)
            .remove(KEY_PUSH_HASH)
            .remove(KEY_LAST_SYNCED_AT)
            .remove(KEY_LAST_ERROR)
            .remove(KEY_LAST_ERROR_AT)
            .remove(KEY_LAST_TASK_COUNT)
            .remove(KEY_LAST_LOCAL_COPY_AT)
            .apply()
    }

    /** 只清水位，不动配置。用户手动点「重新同步」时用。 */
    fun resetWatermark() {
        prefs.edit().remove(KEY_ETAG).remove(KEY_PUSH_HASH).apply()
    }

    companion object {
        const val DEFAULT_FILE_NAME = "miulist.json"

        /**
         * 补齐协议头。用户从坚果云网页复制出来常常是 `dav.jianguoyun.com/dav/...`
         * （没有 `https://`），直接拿去做 URL 会解析失败并报「地址不合法」——
         * 这里统一补 https；已经带 `http://` / `https://` 的原样保留（局域网自建
         * WebDAV 常用 http）。
         */
        fun normalizeUrl(raw: String): String {
            val t = raw.trim()
            if (t.isEmpty()) return ""
            return if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) {
                t
            } else {
                "https://$t"
            }
        }

        /** 与账号存储分开的两个文件：清浙大凭据不该把 WebDAV 口令一起清掉。 */
        private const val PREF_NAME = "miulist_webdav"
        private const val SEALER_PREF_NAME = "miulist_webdav_sealer"

        private const val KEY_URL = "url"
        private const val KEY_USER = "user"
        private const val KEY_PASSWORD = "password_sealed"
        private const val KEY_AUTO_SYNC = "auto_sync"
        private const val KEY_FILE_NAME = "file_name"
        private const val KEY_ETAG = "etag"
        private const val KEY_PUSH_HASH = "push_hash"
        private const val KEY_LAST_SYNCED_AT = "last_synced_at"
        private const val KEY_LAST_ERROR = "last_error"
        private const val KEY_LAST_ERROR_AT = "last_error_at"
        private const val KEY_LAST_TASK_COUNT = "last_task_count"
        private const val KEY_LAST_LOCAL_COPY_AT = "last_local_copy_at"
    }
}
