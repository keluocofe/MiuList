package com.example.data.repository

import com.example.data.local.RecurringRuleDao
import com.example.data.local.RecurringRuleEntity

/**
 * 循环规则的读写。
 *
 * 只有三个动作，所以没有像别的仓库那样带 Flow —— 规则不需要被观察，
 * 它只在「打开某条待办的编辑弹层」和「保存时写回」这两个时刻被读一次。
 */
class RecurringRuleRepository(private val dao: RecurringRuleDao) {

    suspend fun once(id: Long): RecurringRuleEntity? = dao.ruleOnce(id)

    /** id = 0 时插入并返回新主键；否则整行更新。 */
    suspend fun save(rule: RecurringRuleEntity): Long = dao.upsert(rule)

    suspend fun delete(id: Long) = dao.delete(id)
}
