package com.example.data.webdav

import android.content.Context
import android.os.Build
import com.example.data.repository.TaskRepository
import com.example.data.transfer.ImportReport
import com.example.data.transfer.ImportStrategy
import com.example.data.transfer.PreviewResult
import com.example.data.transfer.ScheduleExportService
import com.example.data.transfer.ScheduleImportService
import com.example.data.webdav.document.WebDavDocumentCodec
import com.example.data.webdav.document.WebDavDocumentDto
import com.example.data.webdav.document.WebDavDocumentMapper
import com.example.data.webdav.document.WebDavDocs
import com.example.data.webdav.document.WebDavInvalidDocumentException
import com.example.data.webdav.document.WebDavMerger
import com.example.data.webdav.document.WebDavTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** 界面要看的全部状态。**不存异常对象**：跨进程 / 跨弹层复用一个 Throwable 没有意义。 */
data class WebDavStatus(
    val configured: Boolean = false,
    val autoSync: Boolean = true,
    val running: Boolean = false,
    val lastSyncedAt: Long = 0L,
    val lastError: String? = null,
    val lastErrorAt: Long = 0L,
    val lastTaskCount: Int = -1,
    val targetUrl: String = "",
    /** 本地副本（「本地一份」）最后一次写入时间；0 = 还没写过。 */
    val localCopySavedAt: Long = 0L,
)

/** 一次同步做了什么。给界面一句人话，也方便测试断言。 */
data class WebDavSyncOutcome(
    val ok: Boolean,
    val message: String,
    /** 本次从远端合并进来的新增条数。 */
    val importedTasks: Int = 0,
    /** 本次被远端墓碑删掉的条数。 */
    val deletedTasks: Int = 0,
    /** 是否真的写了云端文件。false = 内容没变 / 只是拉取。 */
    val uploaded: Boolean = false,
)

/**
 * 待办 / 课程 ⇄ 一个 WebDAV 上的 JSON 文件（**本地与云端各一份，提交时自动合并两版**）。
 *
 * ## 文件长什么样
 *
 * `data/webdav/document` 里的 [WebDavDocumentDto]：
 * `{ format, schemaVersion, savedAt, config{校历/规则/分类}, data{courses, todos, exams}, sync{deletedTodos} }`。
 * **配置与日程 / 待办分块**，别的协同软件只要读 `data.todos` / `data.courses` 就能用；
 * 校历、生成规则这些 App 内部配置在 `config` 里，备份恢复时一并带走。
 *
 * ## 两份副本 + 一份共同祖先
 *
 * ```
 * <filesDir>/webdav/miulist.json          本地副本（每次提交后写入，完整备份）
 * <filesDir>/webdav/base.json             上一次见到的云端内容（三路合并的祖先）
 * 云端（WebDAV 服务器）                   云端副本
 * 数据库（Room）                          运行时的本机状态
 * ```
 *
 * 一次提交（[syncNow] / [pushIfChanged]）做这些事：
 *
 * ```
 * local  = 数据库导出          （本机此刻）
 * base   = base.json           （上次见到的云端，可没有）
 * remote = GET 云端（条件请求） （云端此刻；304 时等于 base）
 * merged = merge(base, local, remote)
 *          → 写库（把远端的改动并入本机）
 *          → 写本地副本 = merged
 *          → merged 与 remote 不同时才 PUT 回云端（If-Match，412 时重读重合并再写一次）
 *          → base = 已确认的云端状态（拉取后先记 remote；PUT 成功后再记 merged）
 * ```
 *
 * 所以：**本机改的东西不会因为云端旧而被覆盖，云端改的东西也会被合进来**；
 * 即便此刻离线写不上去，本地副本已经落盘、base 仍是上一次的云端，下一次提交
 * 会基于同样的三路关系重试，不会丢改动。
 *
 * 合并规则见 [WebDavMerger]：待办按 `updatedAt` / 墓碑 `deletedAt` 较晚者胜、并集；
 * 课程与考试并集；配置块、分类与规则三路判断。
 *
 * ## 防回声
 *
 * 合并结果写库会触发 Room 的变更流（[dataChanges]），流又触发自动保存 —— 必须
 * 不能形成「自己写 → 自己触发 → 再写一次」。靠的是 [WebDavDocs.contentHash]：
 * 指纹忽略 `savedAt`/`device`/`appVersion` 与列表顺序；内容一致时既不写库也不 PUT。
 */
class WebDavSyncService(
    private val context: Context,
    private val prefs: WebDavPreferences,
    private val client: WebDavClient,
    private val exportService: ScheduleExportService,
    private val importService: ScheduleImportService,
    private val taskRepository: TaskRepository,
    /**
     * 本机数据发生变化的信号（待办 / 课程 / 分类任意一张表变动都会发）。
     * 只提供「变了」这一个事实，真正的判定是导出后比指纹。
     */
    private val dataChanges: Flow<Unit>,
    /** 远端内容合进本机之后调一次。桌面小组件不在 Room 的观察网络里，要单独通知。 */
    private val onRemoteApplied: suspend () -> Unit = {},
    /** 可注入的时钟，方便测试；生产用系统时间。 */
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val codec = WebDavDocumentCodec()
    private val mutex = Mutex()
    private val _status = MutableStateFlow(readStatus())
    val status: StateFlow<WebDavStatus> = _status.asStateFlow()

    /** 绑定到进程级作用域，之后本机一改就自动提交。由 `MiuListApplication` 调用一次。 */
    @OptIn(FlowPreview::class)
    fun bindToProcess(scope: CoroutineScope) {
        scope.launch {
            dataChanges
                // 第一发来自 Room 的初始查询结果，不是「用户改了什么」，丢掉。
                .drop(1)
                // 3 秒：连续勾掉五条待办只该合并上传一次。
                // 不能更短 —— 坚果云等平台对请求频率有限制，每 3 秒一次 GET+PUT 足够友好。
                .debounce(3_000)
                .collect { runCatching { pushIfChanged() } }
        }
    }

    // ------------------------------------------------------------------ 对外操作

    fun refreshStatus() {
        _status.value = readStatus()
    }

    /**
     * 保存配置。**目标地址（URL / 文件名）一变就清水位与 base**：旧 ETag、旧云端内容
     * 属于旧文件，拿它们去合并只会把旧文件的数据混进来。
     */
    fun saveConfig(url: String, username: String, password: String, autoSync: Boolean, fileName: String) {
        val before = prefs.targetUrl()
        prefs.url = url
        prefs.username = username
        prefs.fileName = fileName
        // 密码留空 = 不改：用户只想改地址时不该被逼着重输口令。
        if (password.isNotBlank()) {
            // 密封失败只可能是一件事：这台设备没有可用的密钥库。
            // 不能让异常冒出去把弹层带崩 —— 最坏结果应该是「没保存上」。
            runCatching { prefs.password = password }.onFailure { error ->
                prefs.lastError = "这台设备无法安全保存密码，WebDAV 暂时用不了：${error.message ?: "密钥库不可用"}"
            }
        }
        prefs.autoSync = autoSync
        if (before != prefs.targetUrl()) {
            prefs.resetWatermark()
            prefs.lastSyncedAt = 0L
            prefs.lastTaskCount = -1
            clearBase()
        }
        prefs.lastError = null
        refreshStatus()
    }

    fun setAutoSync(enabled: Boolean) {
        prefs.autoSync = enabled
        refreshStatus()
    }

    suspend fun testConnection(): WebDavSyncOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val url = prefs.targetUrl()
            if (url.isBlank()) {
                return@withLock WebDavSyncOutcome(false, "先填一个 WebDAV 地址，例如 https://dav.jianguoyun.com/dav/")
            }
            markRunning()
            try {
                client.verify(url, prefs.username, prefs.password)
                // 401 / 网络错误会在这句之前抛出，走到这里说明「地址 + 账号 + 路径」都通了。
                succeed(WebDavSyncOutcome(true, "连接正常。文件位置：${prefs.fileName.ifBlank { WebDavPreferences.DEFAULT_FILE_NAME }}"))
            } catch (e: WebDavException) {
                fail(e.message)
            } catch (e: Exception) {
                fail("连接失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                markIdle()
            }
        }
    }

    /** 手动「立即同步」：拉云端 + 合并 + 推本机（自动同步关着也能用）。 */
    suspend fun syncNow(): WebDavSyncOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!prefs.isConfigured()) {
                return@withLock WebDavSyncOutcome(false, "先填一个 WebDAV 地址")
            }
            markRunning()
            try {
                succeed(commitLocked())
            } catch (e: WebDavException) {
                fail(e.message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("同步失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                markIdle()
            }
        }
    }

    /**
     * 自动保存：本机一改就合并并上传。
     *
     * 与 [syncNow] 走同一个 [commitLocked] —— 自动保存不是另一条弱化版的同步，
     * 只是由数据变更触发。
     */
    suspend fun pushIfChanged(): WebDavSyncOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!prefs.autoSync || !prefs.isConfigured()) {
                return@withLock WebDavSyncOutcome(false, "未开启 WebDAV 同步")
            }
            markRunning()
            try {
                succeed(commitLocked())
            } catch (e: WebDavException) {
                fail(e.message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("自动保存失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                markIdle()
            }
        }
    }

    /** 后台通道用：只拉不推（15 分钟作业 / 启动时）。 */
    suspend fun pullIfConfigured(): WebDavSyncOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!prefs.autoSync || !prefs.isConfigured()) {
                return@withLock WebDavSyncOutcome(false, "未开启 WebDAV 同步")
            }
            markRunning()
            try {
                succeed(pullLocked())
            } catch (e: WebDavException) {
                fail(e.message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("同步失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                markIdle()
            }
        }
    }

    // ------------------------------------------------------------------ 核心：提交（拉 → 合 → 推）

    private suspend fun commitLocked(): WebDavSyncOutcome {
        val url = prefs.targetUrl()
        if (url.isBlank()) {
            throw WebDavException(WebDavFailureKind.CONFIG, "先填一个 WebDAV 地址，例如 https://dav.jianguoyun.com/dav/")
        }
        val now = clock()
        // 过期墓碑（90 天）不再参与合并；留在库里只会让文件一直变胖。
        taskRepository.pruneTombstones(now - WebDavMerger.TOMBSTONE_TTL_MILLIS)

        val base = readBase()
        val local = buildLocalDoc(now)
        val localHash = WebDavDocs.contentHash(local)
        // **先把本地副本落盘再碰网络**：离线 / 服务器挂了 / 上传失败时，
        // 「本地一份」已经存在（完整备份），不会因为一次失败的同步而什么都留不下。
        writeLocalCopy(local)

        // 1. 读云端。没有 base（首次 / 升级后 / 换过目标）时强制全量读，不用条件头。
        val fetch = fetchRemote(url, allowConditional = true)
        var remote: WebDavDocumentDto? = when (fetch) {
            FetchOutcome.Missing -> null
            FetchOutcome.NotModified -> base
            is FetchOutcome.Body -> fetch.doc
        }
        var etag: String? = when (fetch) {
            is FetchOutcome.Body -> fetch.etag
            FetchOutcome.NotModified -> prefs.lastEtag
            FetchOutcome.Missing -> null
        }

        // 2. 合并本机一份 + 云端一份（base 只用于没有时间戳的记录做三路判断）。
        var current = WebDavMerger.merge(base, local, remote ?: WebDavDocumentDto(), now)
        // 合并完成后，本机已含云端这份 → 后续再合并时，公有祖先就是刚读到的云端。
        var knownRemote: WebDavDocumentDto? = remote

        var imported = 0
        var deleted = 0
        var applied = false
        if (WebDavDocs.contentHash(current) != localHash) {
            val report = applyToDatabaseLocked(current)
            imported = report.taskMerge.added
            deleted = report.taskMerge.deleted
            applied = true
            runCatching { onRemoteApplied() }
            // 合并结果与进去时的本机不同 → 本地副本更新成合并后的并集。
            writeLocalCopy(current)
        }

        // 先记下「刚读到的云端」：即便稍后上传失败，下一次也能基于它做正确的三路合并。
        writeBaseOrClear(knownRemote)

        // 3. 云端若不是我们刚合并出的那份 → 写回。带 If-Match，412 时重读、重合并、重写一次。
        //    注意：云端原文里若留着「已删待办的旧副本 + 更晚的墓碑」这类冲突，规范化后
        //    它与 current 指纹相同（decode 已丢掉旧副本），但文件本身并不一致（外部
        //    工具读 data.todos 会看到已删的待办）—— 这种也要写回一次规范化结果。
        var uploaded = false
        val remoteMatchesCurrent = remote != null &&
            WebDavDocs.contentHash(remote) == WebDavDocs.contentHash(current)
        val remoteNeedsCleanup = (fetch as? FetchOutcome.Body)?.needsCleanup == true
        if (!remoteMatchesCurrent || remoteNeedsCleanup) {
            var tries = 0
            while (true) {
                val outgoing = stamped(current)
                try {
                    val newEtag = client.upload(url, prefs.username, prefs.password, codec.encode(outgoing), etag)
                    uploaded = true
                    etag = newEtag ?: etag
                    // 云端现在是这份内容了：base 推进到它
                    writeBaseOrClear(outgoing)
                    break
                } catch (e: WebDavException) {
                    if (e.code != 412 || tries >= 1) throw e
                    tries++
                    // **有人在我们读取之后又写了。** 重新无条件读一次、重新合并。
                    val fresh = fetchRemote(url, allowConditional = false)
                    val freshBody = fresh as? FetchOutcome.Body
                    val freshDoc = freshBody?.doc
                    val freshEtag = freshBody?.etag
                    // 三路合并：base = 本机已合并进来的那份云端（knownRemote），local = current，remote = 新读到的
                    val mergedAgain = WebDavMerger.merge(knownRemote, current, freshDoc ?: WebDavDocumentDto(), clock())
                    if (WebDavDocs.contentHash(mergedAgain) != WebDavDocs.contentHash(current)) {
                        val report = applyToDatabaseLocked(mergedAgain)
                        imported += report.taskMerge.added
                        deleted += report.taskMerge.deleted
                        applied = true
                        runCatching { onRemoteApplied() }
                        current = mergedAgain
                        writeLocalCopy(current)
                    }
                    knownRemote = freshDoc
                    writeBaseOrClear(knownRemote)
                    etag = freshEtag ?: etag
                    if (freshDoc != null &&
                        WebDavDocs.contentHash(current) == WebDavDocs.contentHash(freshDoc) &&
                        freshBody?.needsCleanup != true
                    ) {
                        // 合并结果已经等于云端那份（且原文没有需要清理的冲突），不需要再 PUT。
                        break
                    }
                }
            }
        } else {
            writeBaseOrClear(remote)
        }

        prefs.lastEtag = etag
        prefs.lastSyncedAt = clock()
        prefs.lastError = null
        prefs.lastTaskCount = current.data?.todos.orEmpty().size
        return WebDavSyncOutcome(
            ok = true,
            message = buildMessage(imported, deleted, uploaded, applied),
            importedTasks = imported,
            deletedTasks = deleted,
            uploaded = uploaded,
        )
    }

    // ------------------------------------------------------------------ 核心：只拉（后台）

    private suspend fun pullLocked(): WebDavSyncOutcome {
        val url = prefs.targetUrl()
        if (url.isBlank()) throw WebDavException(WebDavFailureKind.CONFIG, "还没配置 WebDAV 地址")
        val now = clock()
        taskRepository.pruneTombstones(now - WebDavMerger.TOMBSTONE_TTL_MILLIS)

        val base = readBase()
        val fetch = fetchRemote(url, allowConditional = true)
        return when (fetch) {
            FetchOutcome.Missing -> {
                // 云端文件不在了（被人删了 / 换了目录）→ 旧的 base 作废；本机数据不受影响。
                clearBase()
                prefs.lastEtag = null
                prefs.lastSyncedAt = clock()
                prefs.lastError = null
                WebDavSyncOutcome(true, "云端还没有这个文件，下一次保存会创建它")
            }
            FetchOutcome.NotModified -> {
                prefs.lastSyncedAt = clock()
                prefs.lastError = null
                WebDavSyncOutcome(true, "远端没有新内容")
            }
            is FetchOutcome.Body -> {
                val local = buildLocalDoc(now)
                val localHash = WebDavDocs.contentHash(local)
                val merged = WebDavMerger.merge(base, local, fetch.doc, now)
                var imported = 0
                var deleted = 0
                var applied = false
                if (WebDavDocs.contentHash(merged) != localHash) {
                    val report = applyToDatabaseLocked(merged)
                    imported = report.taskMerge.added
                    deleted = report.taskMerge.deleted
                    applied = true
                    runCatching { onRemoteApplied() }
                }
                // 本地副本写合并结果（即使只拉了没推，本机已含两边）；base 记「读到的云端」。
                writeLocalCopy(merged)
                writeBaseOrClear(fetch.doc)
                // 原文里有「已删待办旧副本 + 更晚墓碑」这类冲突时不推进 ETag：
                // 推了 ETag 下次提交就会拿到 304（remote 取 base 的规范形态），
                // needsCleanup 标记被丢掉、云端永远留着旧副本。留旧 ETag →
                // 下次提交重新拿到 200（带 needsCleanup），自然把规范结果写回云端。
                if (!fetch.needsCleanup) {
                    prefs.lastEtag = fetch.etag ?: prefs.lastEtag
                }
                prefs.lastSyncedAt = clock()
                prefs.lastError = null
                prefs.lastTaskCount = merged.data?.todos.orEmpty().size
                WebDavSyncOutcome(
                    ok = true,
                    message = buildMessage(imported, deleted, uploaded = false, applied = applied),
                    importedTasks = imported,
                    deletedTasks = deleted,
                    uploaded = false,
                )
            }
        }
    }

    // ------------------------------------------------------------------ 读云端 / 落库

    private sealed interface FetchOutcome {
        data object Missing : FetchOutcome
        data object NotModified : FetchOutcome
        /**
         * [needsCleanup] = 云端原文带着被规范化丢掉的旧副本 / 脏墓碑（见
         * [WebDavDocs.hasResolvableConflict]）：内容指纹虽然相同，提交时仍要写回规范形态。
         */
        data class Body(
            val doc: WebDavDocumentDto,
            val etag: String?,
            val needsCleanup: Boolean = false,
        ) : FetchOutcome
    }

    /**
     * 读云端并解码成文档。
     *
     * 只有当我们**已有 base 和上次的 ETag** 时才发条件请求 —— 没有 base 时
     * 304 没法对应到具体内容，必须全量拿。
     *
     * 内容为空按「文件不存在」处理（个别服务端对一个刚被清空/占位的文件回 200 空体）。
     * 内容读不懂则抛 [WebDavFailureKind.INVALID_CONTENT]：**绝不覆盖读不懂的远端文件**。
     */
    private suspend fun fetchRemote(url: String, allowConditional: Boolean): FetchOutcome {
        val base = readBase()
        val etagForRequest = if (allowConditional && base != null) prefs.lastEtag else null
        return when (val fetched = client.fetch(url, prefs.username, prefs.password, etagForRequest)) {
            is WebDavFetch.NotModified -> FetchOutcome.NotModified
            is WebDavFetch.Missing -> FetchOutcome.Missing
            is WebDavFetch.Body -> {
                if (fetched.text.isBlank()) {
                    FetchOutcome.Missing
                } else {
                    val doc = try {
                        codec.decode(fetched.text)
                    } catch (e: WebDavInvalidDocumentException) {
                        throw WebDavException(
                            WebDavFailureKind.INVALID_CONTENT,
                            "远端文件读不懂，本次没有写入：${e.message}"
                        )
                    }
                    FetchOutcome.Body(doc, fetched.etag, codec.hasResolvableConflict(fetched.text))
                }
            }
        }
    }

    /**
     * 把一份文档合并结果落实成数据库状态。
     *
     * 不自己写落库逻辑：文档 → v4 快照 JSON → 现有的 `ScheduleImportService`（SNAPSHOT 策略）。
     * 这样待办 LWW/墓碑、课程按自然键合并、考试、规则、待办分类与校历的落库口径
     * 与「数据导入 / 导出」完全一致。
     */
    private suspend fun applyToDatabaseLocked(doc: WebDavDocumentDto): ImportReport {
        val json = WebDavDocumentMapper.toScheduleDocumentJson(doc)
        return when (val preview = importService.preview(json, ImportStrategy.SNAPSHOT)) {
            is PreviewResult.Failed -> throw WebDavException(
                WebDavFailureKind.INVALID_CONTENT,
                "合并后的数据没通过校验：${preview.message}"
            )
            is PreviewResult.Ready -> importService.commit(preview)
        }
    }

    // ------------------------------------------------------------------ 本地 / 云端两份副本

    private suspend fun buildLocalDoc(now: Long): WebDavDocumentDto =
        WebDavDocumentMapper.fromBundle(
            bundle = exportService.exportBundle(),
            savedAt = now,
            device = deviceLabel,
            appVersion = appVersion(),
        )

    private fun stamped(doc: WebDavDocumentDto): WebDavDocumentDto = doc.copy(
        format = WebDavDocs.FORMAT,
        schemaVersion = WebDavDocs.SCHEMA_VERSION,
        savedAt = WebDavTime.toIso(clock()),
        device = deviceLabel,
        appVersion = appVersion(),
    )

    private fun storeDir(): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    /** 上一次见到的云端内容（三路合并的公有祖先）。 */
    private fun baseFile(): File = File(storeDir(), BASE_FILE_NAME)

    /** 本地副本：每次提交后写入，内容 = 合并结果（完整备份，含配置与日程/待办）。 */
    private fun localCopyFile(): File = File(
        storeDir(),
        prefs.fileName.ifBlank { WebDavPreferences.DEFAULT_FILE_NAME }.let { name ->
            name.replace('/', '_').replace('\\', '_')
        }
    )

    private fun readBase(): WebDavDocumentDto? {
        val file = baseFile()
        if (!file.isFile) return null
        return runCatching { codec.decode(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun writeBaseOrClear(doc: WebDavDocumentDto?) {
        if (doc == null) {
            clearBase()
            return
        }
        writeAtomically(baseFile(), codec.encode(doc))
    }

    private fun clearBase() {
        runCatching { baseFile().delete() }
    }

    private fun writeLocalCopy(doc: WebDavDocumentDto) {
        writeAtomically(localCopyFile(), codec.encode(stamped(doc)))
        prefs.lastLocalCopyAt = clock()
    }

    /** 先写临时文件再 rename，避免写到一半被杀进程留下半截 JSON。 */
    private fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            runCatching { target.delete() }
            if (!tmp.renameTo(target)) {
                // 极少数文件系统 rename 会被拒：退化为直接写。
                target.writeText(text, Charsets.UTF_8)
                runCatching { tmp.delete() }
            }
        }
    }

    // ------------------------------------------------------------------ 状态

    private fun readStatus() = WebDavStatus(
        configured = prefs.isConfigured(),
        autoSync = prefs.autoSync,
        running = false,
        lastSyncedAt = prefs.lastSyncedAt,
        lastError = prefs.lastError,
        lastErrorAt = prefs.lastErrorAt,
        lastTaskCount = prefs.lastTaskCount,
        targetUrl = prefs.targetUrl(),
        localCopySavedAt = prefs.lastLocalCopyAt,
    )

    private fun markRunning() {
        _status.value = readStatus().copy(running = true)
    }

    private fun markIdle() {
        _status.value = readStatus()
    }

    private fun succeed(outcome: WebDavSyncOutcome): WebDavSyncOutcome {
        _status.value = readStatus()
        return outcome
    }

    private fun fail(message: String): WebDavSyncOutcome {
        prefs.lastError = message
        prefs.lastErrorAt = System.currentTimeMillis()
        _status.value = readStatus()
        return WebDavSyncOutcome(false, message)
    }

    private fun buildMessage(imported: Int, deleted: Int, uploaded: Boolean, applied: Boolean): String {
        val parts = buildList {
            if (imported > 0) add("取回 $imported 条待办")
            if (deleted > 0) add("删除 $deleted 条")
            if (applied && imported == 0 && deleted == 0) add("已合并云端改动")
            if (uploaded) add("已保存到云端")
        }
        return if (parts.isEmpty()) "已是最新" else parts.joinToString(" · ")
    }

    private val deviceLabel: String
        get() = runCatching { Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android" }.getOrDefault("Android")

    private fun appVersion(): String = runCatching {
        val pkg = context.packageName
        context.packageManager.getPackageInfo(pkg, 0).versionName ?: "?"
    }.getOrDefault("?")

    private companion object {
        const val DIR_NAME = "webdav"
        const val BASE_FILE_NAME = "base.json"
    }
}
