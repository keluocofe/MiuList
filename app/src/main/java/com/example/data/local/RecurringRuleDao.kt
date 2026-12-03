package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface RecurringRuleDao {

    /** 只有启用的规则参与生成。扫描很频繁（每次回到前台），走的就是这一条。 */
    @Query("SELECT * FROM recurring_rules WHERE enabled = 1 ORDER BY id")
    suspend fun enabledRulesOnce(): List<RecurringRuleEntity>

    @Query("SELECT * FROM recurring_rules WHERE id = :id")
    suspend fun ruleOnce(id: Long): RecurringRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: RecurringRuleEntity): Long

    /**
     * 单独记一次「哪天生成过」。
     *
     * 不复用 [upsert] 整行覆盖：生成时只关心这个标记，整行写回会把用户在另一处
     * 刚改过的内容用旧快照盖掉。
     */
    @Query("UPDATE recurring_rules SET lastGeneratedEpochDay = :epochDay WHERE id = :id")
    suspend fun markGenerated(id: Long, epochDay: Long)

    @Query("DELETE FROM recurring_rules WHERE id = :id")
    suspend fun delete(id: Long)
}
