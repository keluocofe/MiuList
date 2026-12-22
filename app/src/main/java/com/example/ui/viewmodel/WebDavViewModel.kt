package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.di.AppContainer
import com.example.data.webdav.WebDavStatus
import com.example.data.webdav.WebDavSyncService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 「WebDAV 同步」那一屏的状态与动作。
 *
 * 和 [WebSyncViewModel] 同一个理由不并进 [MainViewModel]：它只服务一个弹层，
 * 而主状态机已经够大了 —— 这里的状态变化（每 3 秒一次自动保存的结果）
 * 也不该让整个主界面重组。
 */
data class WebDavUiMessage(val text: String, val isError: Boolean)

class WebDavViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val service: WebDavSyncService get() = container.webDavSync
    private val prefs get() = container.webDavPreferences

    val status: StateFlow<WebDavStatus> = service.status

    private val _message = MutableStateFlow<WebDavUiMessage?>(null)
    val message: StateFlow<WebDavUiMessage?> = _message.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** 当前配置的原值，弹层打开时用它填表单。**密码不回显**，只告诉界面有没有。 */
    val url: String get() = prefs.url
    val username: String get() = prefs.username
    val fileName: String get() = prefs.fileName
    val autoSync: Boolean get() = prefs.autoSync
    val hasPassword: Boolean get() = prefs.hasPassword()

    fun refresh() {
        service.refreshStatus()
        _message.value = null
    }

    /**
     * 保存配置并**顺手测一次连接**。
     *
     * 「保存」与「测试」不拆成两个按钮：用户填完一定会想知道对不对，
     * 而一个只保存不验证的按钮，等于把一个必然的疑问留到下一步。
     */
    fun saveAndTest(url: String, username: String, password: String, autoSync: Boolean, fileName: String) {
        viewModelScope.launch {
            _running.value = true
            try {
                // 密码留空 = 不改，见 WebDavSyncService.saveConfig
                service.saveConfig(url, username, password, autoSync, fileName)
                val outcome = service.testConnection()
                _message.value = WebDavUiMessage(outcome.message, isError = !outcome.ok)
            } finally {
                _running.value = false
            }
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            _running.value = true
            try {
                val outcome = service.syncNow()
                _message.value = WebDavUiMessage(outcome.message, isError = !outcome.ok)
            } finally {
                _running.value = false
            }
        }
    }

    /** 开关单独一个入口：用户只想暂停/恢复自动同步时不该被逼着重填一遍地址。 */
    fun setAutoSync(enabled: Boolean) {
        service.setAutoSync(enabled)
        // 关掉就把后台作业摘掉，别每 15 分钟醒一次什么都不干；打开则重新挂上。
        val context = container.appContext
        if (enabled && prefs.isConfigured()) {
            com.example.data.webdav.WebDavSyncJobScheduler.ensure(context)
        } else {
            com.example.data.webdav.WebDavSyncJobScheduler.cancel(context)
        }
    }

    fun consumeMessage() {
        _message.value = null
    }
}

class WebDavViewModelFactory(
    private val container: AppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(WebDavViewModel::class.java)) {
            "Unknown ViewModel class: ${modelClass.name}"
        }
        return WebDavViewModel(container) as T
    }
}
