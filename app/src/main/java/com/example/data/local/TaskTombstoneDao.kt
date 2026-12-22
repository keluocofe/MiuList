package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface TaskTombstoneDao {

    /**
     * 记一条删除。同一 uid 重复记时**取更大的时间**：第二次删除同一 id 不该
     * 把时间往回拨，往回拨会让另一端已经收到的那条墓碑判负、把待办又放回来。
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: TaskTombstoneEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<TaskTombstoneEntity>)

    @Query("SELECT * FROM task_tombstones ORDER BY deletedAt DESC")
    suspend fun getAllOnce(): List<TaskTombstoneEntity>

    @Query("SELECT * FROM task_tombstones WHERE syncUid = :syncUid LIMIT 1")
    suspend fun getByUid(syncUid: String): TaskTombstoneEntity?

    /**
     * 撤销一条墓碑。**新建/编辑待办时必须调** —— 否则「删了又新建一条同 uid 的」
     * 会被自己留下的墓碑再删一次（合并侧看到墓碑比记录新）。
     */
    @Query("DELETE FROM task_tombstones WHERE syncUid = :syncUid")
    suspend fun deleteByUid(syncUid: String)

    /** 清理过期墓碑。`deleteBefore` 之前的不再参与合并。 */
    @Query("DELETE FROM task_tombstones WHERE deletedAt < :deleteBefore")
    suspend fun pruneBefore(deleteBefore: Long): Int

    @Query("DELETE FROM task_tombstones")
    suspend fun clear()
}
