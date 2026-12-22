package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.TaskDao
import com.example.data.local.TaskEntity
import com.example.data.local.TaskTombstoneDao
import com.example.data.local.TaskTombstoneEntity
import com.example.data.model.TaskStar
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * 待办的读写。
 *
 * ## 删除要留墓碑
 *
 * 每当这里真的删掉一条待办，就顺手写一条 [TaskTombstoneEntity]（同一个事务里）。
 * 这不是「审计日志」—— 它是**跨设备合并里「删除」这个动作唯一的表达方式**：
 * 文件里一条记录消失，另一端无法区分「被删了」和「我还没同步到它」。
 * 详见 [TaskTombstoneEntity] 的类头注释。
 *
 * 因此：**别绕开这个仓储直接删 `taskDao`**。真需要批量删（比如整份替换）时，
 * 用这里的方法，它们会记账。[AppDatabase] 是必需参数，正是为了让「记墓碑」
 * 与「删记录」落在同一个事务里 —— 中间崩一次就会留下一半的状态。
 */
class TaskRepository(
    private val db: AppDatabase,
    private val taskDao: TaskDao,
    private val tombstoneDao: TaskTombstoneDao
) {

    fun getAllTasks(): Flow<List<TaskEntity>> = taskDao.getAllTasks()

    fun getTasksByCourse(courseId: Long): Flow<List<TaskEntity>> = taskDao.getTasksByCourse(courseId)

    fun getPendingTasksByCourse(courseId: Long): Flow<List<TaskEntity>> =
        taskDao.getPendingTasksByCourse(courseId)

    fun countPendingTasksForCourse(courseId: Long): Flow<Int> = taskDao.countPendingTasksForCourse(courseId)

    suspend fun getAllTasksOnce(): List<TaskEntity> = taskDao.getAllTasksOnce()

    /**
     * 新建一条待办：分配 `syncUid` 并盖上 `updatedAt`。
     *
     * 这两件事放在仓储这一层而不是让每个调用方记得做 —— 漏一处就产出一条
     * 「在库里存在、但在同步文件里永远缺席」的待办，而那种缺失没有任何报错。
     */
    suspend fun insertTask(task: TaskEntity): Long {
        val now = System.currentTimeMillis()
        val stamped = task.stamped(now)
        return db.withTransaction {
            clearTombstone(stamped.syncUid)
            taskDao.insertTask(stamped)
        }
    }

    /** 批量插入，逐条盖时间戳（同一批共用同一个时刻）。 */
    suspend fun insertTasks(tasks: List<TaskEntity>): List<Long> {
        if (tasks.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val stamped = tasks.map { it.stamped(now) }
        return db.withTransaction {
            stamped.forEach { clearTombstone(it.syncUid) }
            taskDao.insertTasks(stamped)
        }
    }

    /**
     * 编辑保存。`updatedAt` 由这里盖，不取实体里带的那个值 ——
     * 弹层持有的是一条**旧快照**，它身上的 `updatedAt` 是打开弹层那一刻的。
     */
    suspend fun updateTask(task: TaskEntity) {
        val stamped = task.stamped(System.currentTimeMillis())
        db.withTransaction {
            // 改过就算「活着」：这条 uid 上的旧墓碑必须撤掉，否则合并侧看到
            // 「墓碑比记录新」会把它再删一次，用户会觉得「改了保存，一同步就没了」。
            clearTombstone(stamped.syncUid)
            taskDao.updateTask(stamped)
        }
    }

    /**
     * 删除一条待办，并留下墓碑。
     *
     * 墓碑时间取**本机此刻**，不是这条待办的 `updatedAt`：后者是它最后一次被编辑的
     * 时刻，可能比删除早很多，拿它当墓碑时间会让另一台设备上「删除前又编辑过」的版本
     * 反判为更新、把待办放回来。
     */
    suspend fun deleteTask(task: TaskEntity) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            recordTombstone(task, now)
            taskDao.deleteTask(task)
        }
    }

    /**
     * 按跨设备稳定身份找一条待办。
     *
     * **同步写回的入口。** 网页端只认 `syncUid`（它不知道也不该知道本机自增 id），
     * 所以「改哪一条」只能用这个查。
     *
     * 空串不查：空串是「还没补齐 uid」的占位值，可能命中多行，
     * 拿到任意一条都是错的匹配。
     */
    suspend fun getBySyncUid(syncUid: String): TaskEntity? =
        if (syncUid.isBlank()) null else taskDao.getBySyncUid(syncUid)

    suspend fun countTasks(): Int = taskDao.countTasks()

    suspend fun toggleTaskComplete(id: Long, currentStatus: Boolean) {
        val newStatus = !currentStatus
        val completedAt = if (newStatus) System.currentTimeMillis() else null
        taskDao.updateTaskCompletion(id, newStatus, completedAt, System.currentTimeMillis())
    }

    /**
     * 设星标。取值一律过 [TaskStar.encode]，别在别处拼 `STAR` / 空串。
     */
    suspend fun setTaskStar(id: Long, marked: Boolean) {
        taskDao.updateTaskStar(id, TaskStar.encode(marked), System.currentTimeMillis())
    }

    /**
     * 「同课程 + 同类型 + 同周次 + 同周几 + 开课时刻」的自动待办是否已存在。
     *
     * 抽成方法而不是让引擎直接摸 DAO：预览路径与提交路径都要它，
     * 但前者不该依赖写库能力。
     *
     * **开课时刻这一维区分同一天的两节课**：同一门课同一周几可能排两节，
     * 只按周几判会把它们当成同一条 —— 被删掉的那条就再也补不回来。
     */
    suspend fun hasWeekTask(
        courseId: Long,
        taskTypeName: String,
        week: Int,
        dayOfWeek: Int,
        startTimestamp: Long
    ): Boolean =
        taskDao.findExistingWeekTask(courseId, taskTypeName, week, dayOfWeek, startTimestamp) != null

    /**
     * 这台设备上**有没有用过一键生成**（库里有没有带周次的待办）。
     *
     * 用来给升级上来的老用户定「一键生成待办」的默认值：
     * 一直在用的人不该因为加了开关就突然失去那个入口。
     */
    suspend fun hasGeneratedWeekTasks(): Boolean = taskDao.hasGeneratedWeekTasks()

    /** 删掉某个分类下的全部待办（删自定义分类时走这条），逐条留墓碑。 */
    suspend fun deleteTasksByType(taskType: String): Int {
        val now = System.currentTimeMillis()
        return db.withTransaction {
            val doomed = taskDao.getTasksByTypeOnce(taskType)
            doomed.forEach { recordTombstone(it, now) }
            taskDao.deleteTasksByType(taskType)
        }
    }

    suspend fun countTasksByType(taskType: String): Int = taskDao.countTasksByType(taskType)

    /**
     * 给还没有 `syncUid` 的历史行补上稳定身份。应用启动时调一次。返回补了几条。
     *
     * **`syncUid` 必须是随机 UUID，绝不能由内容派生**：标题和正文用户随时会改，
     * 内容哈希一改就变，于是同一条待办在两台设备上算出两个 uid，
     * 每次跨设备同步都会把它当成两条不同的待办各插一份。
     *
     * `updatedAt` 初值取该行**已有的** `createdAt`：填 0 会让它在任何一次
     * 后写覆盖里都判负，等于历史待办永远被别人导出的文件覆盖。
     *
     * 逐条写而不是一条 UPDATE 全表盖：这里要的是每行一个不同的 UUID。
     */
    suspend fun ensureSyncUids(): Int {
        val pending = taskDao.getMissingSyncUids()
        if (pending.isEmpty()) return 0
        for (task in pending) {
            taskDao.updateTask(
                task.copy(
                    syncUid = UUID.randomUUID().toString(),
                    updatedAt = task.createdAt
                )
            )
        }
        return pending.size
    }

    /**
     * 全部墓碑。**只给导出用**：整机快照与 WebDAV 文件都要把它们写进去，
     * 否则「另一端删掉的待办」在文件里没有任何痕迹。
     */
    suspend fun getTombstonesOnce(): List<TaskTombstoneEntity> = tombstoneDao.getAllOnce()

    /**
     * 清掉过期墓碑，返回清了几条。
     *
     * 由同步侧在导出前调用，而不是在 [getTombstonesOnce] 里顺手做 ——
     * 「读」不该有副作用，而这个动作会真的删行。
     */
    suspend fun pruneTombstones(olderThan: Long): Int = tombstoneDao.pruneBefore(olderThan)

    /**
     * 记一条墓碑。**没有 uid 的行不记**：空 uid 是「还没补齐身份」的占位值，
     * 记下去只会得到一条谁也不认识的墓碑。
     */
    private suspend fun recordTombstone(task: TaskEntity, at: Long) {
        val uid = task.syncUid
        if (uid.isBlank()) return
        val existing = tombstoneDao.getByUid(uid)
        // 重复删同一条（删两次、或两台设备各删一次）取较大的时间：
        // 时间往回拨会让另一端已经收到的墓碑判负，待办就复活了。
        val at2 = maxOf(existing?.deletedAt ?: 0L, at)
        tombstoneDao.insert(
            TaskTombstoneEntity(syncUid = uid, deletedAt = at2, title = task.title)
        )
    }

    private suspend fun clearTombstone(uid: String) {
        if (uid.isNotBlank()) tombstoneDao.deleteByUid(uid)
    }

    /** 补齐同步身份；已有 uid 的原样返回（导入侧拿文件里的 uid 时也走这条）。 */
    private fun TaskEntity.stamped(now: Long): TaskEntity = copy(
        syncUid = syncUid.ifBlank { UUID.randomUUID().toString() },
        updatedAt = now
    )
}