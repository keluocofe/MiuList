package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一条待办的**删除墓碑**。
 *
 * ## 为什么非要这张表
 *
 * 跨设备合并靠 `syncUid` 认人，判定靠 `updatedAt` 后写覆盖。但「删除」在
 * 快照里没有位置：一条待办被删掉之后，它在这个文件里**什么都不留下**，
 * 另一台设备读到的只是「文件里没有这一条」。而「文件里没有」与「这条我还没同步过」
 * 在数据上完全一样，于是另一端只能两个选择：
 *
 * - 当成「本地多出来的」保留 → **删掉的待办每次同步都会复活**；
 * - 当成「文件里没有就是该删」→ **离线期间新加的待办会被别人的旧文件抹掉**。
 *
 * 两个都不能接受，所以删除必须留下一条**比同名记录更晚的时间戳**。
 * 这就是这张表的全部职责：让「删掉」这件事在文件里有话说。
 *
 * ## 为什么不做成 `tasks` 上的一列
 *
 * `tasks.deletedAt` 看着更省事，代价却是**所有读路径都要加 `WHERE deletedAt = 0`**：
 * 清单、总览、课程卡计数、周课表徽标、自动生成去重、提醒快照 —— 漏一处就是
 * 「删掉的待办还在某个页面上出现」。而这张独立表只在两处被读：导出与合并。
 * 现有查询一行都不用改。
 *
 * ## 保留多久
 *
 * [WebDavSyncService] 在每次导出时顺手清掉 90 天前的墓碑。留太长会让文件越来越胖，
 * 留太短则「三个月没打开过平板的用户」一开机就把删掉的东西拉回来 ——
 * 90 天是这两件事之间的折中，也是这类文件同步工具的常见口径。
 */
@Entity(tableName = "task_tombstones")
data class TaskTombstoneEntity(
    /** 被删那条待办的跨设备身份，与 [TaskEntity.syncUid] 同一套值。 */
    @PrimaryKey
    val syncUid: String,
    /** 删除发生的时刻。合并时与对方的 `updatedAt` 比大小。 */
    @ColumnInfo(defaultValue = "0")
    val deletedAt: Long = 0L,
    /**
     * 删除前的标题。**只为了文件可读**：这份 JSON 是给人看、也给人改的，
     * 一条只剩 UUID 的墓碑谁也认不出是什么。合并逻辑不看它。
     */
    @ColumnInfo(defaultValue = "")
    val title: String = ""
)
