package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.calendar.AppZone
import com.example.data.webdav.WebDavPreferences
import com.example.data.webdav.WebDavStatus
import com.example.ui.theme.TextSecondary

/**
 * 「WebDAV 同步」弹层。
 *
 * ## 这个弹层要回答的三个问题
 *
 * 1. **它在做什么** —— 一句话：把待办和课程写进你指定的那个 JSON 文件，
 *    另一台设备读同一个文件就同步了。
 * 2. **安全边界在哪** —— 文件**不加密**（用户的明确要求），所以谁能读到这个文件，
 *    谁就能看到全部待办。这句话必须写在弹层里，而不是只写在文档里。
 * 3. **现在到底通不通** —— 上次同步时间 / 上次错误 / 目标地址，三个读数都摆出来。
 *    同步类功能最怕的就是"看着在转，其实一直在失败"。
 *
 * ## 密码留空 = 不改
 *
 * 打开弹层时密码框是空的（**不回显**已存的口令）。用户只想改地址或文件名时，
 * 不该被逼着重新输一遍 —— 但空着提交也不能把已存的口令清掉，所以这里
 * 明确写着「留空则不修改」，并且「清除」是另一个动作（把地址清空即关闭同步）。
 */
@Composable
fun WebDavDialog(
    initialUrl: String,
    initialUsername: String,
    initialFileName: String,
    initialAutoSync: Boolean,
    /** 本机是否已经存了口令。true 时密码框的占位文案要说清"留空不改"。 */
    hasSavedPassword: Boolean,
    status: WebDavStatus,
    running: Boolean,
    message: String?,
    messageIsError: Boolean,
    onSaveAndTest: (url: String, username: String, password: String, autoSync: Boolean, fileName: String) -> Unit,
    onSyncNow: () -> Unit,
    onAutoSyncChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var url by remember { mutableStateOf(initialUrl) }
    var username by remember { mutableStateOf(initialUsername) }
    var fileName by remember { mutableStateOf(initialFileName) }
    var password by remember { mutableStateOf("") }
    var autoSync by remember { mutableStateOf(initialAutoSync) }

    GlassOverlayHost(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "WebDAV 同步",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("webdav_dialog_content"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "本机与云端各存一份（内容相同）。每次保存都会先把云端这份读下来，" +
                        "和本机这份按条自动合并，再把合并结果写回两边 —— 任一边新增、修改或删除的" +
                        "待办与课程都不会丢。文件中「配置」与「日程/待办」分块，其他协同软件读日程部分即可。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = TextSecondary
                )

                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("WebDAV 地址") },
                    placeholder = { Text("https://dav.jianguoyun.com/dav/MiuList") },
                    modifier = Modifier.fillMaxWidth().testTag("webdav_url_field"),
                    singleLine = true
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("账号") },
                    modifier = Modifier.fillMaxWidth().testTag("webdav_user_field"),
                    singleLine = true
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码 / 应用密码") },
                    placeholder = {
                        Text(if (hasSavedPassword) "已保存，留空则不修改" else "坚果云要用「应用密码」")
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("webdav_password_field"),
                    singleLine = true
                )

                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("文件名") },
                    placeholder = { Text(WebDavPreferences.DEFAULT_FILE_NAME) },
                    modifier = Modifier.fillMaxWidth().testTag("webdav_file_field"),
                    singleLine = true
                )

                // 自动保存开关。默认开：填了地址就是要它自己跑，
                // 否则"同步"这件事就变成每改一条待办都要记得来点一次。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "自动保存",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "改完 3 秒后与云端合并并保存；另外每 15 分钟取一次别人的改动",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = TextSecondary
                        )
                    }
                    CompactSwitch(
                        checked = autoSync,
                        onCheckedChange = {
                            autoSync = it
                            onAutoSyncChange(it)
                        },
                        modifier = Modifier.testTag("webdav_auto_sync_switch")
                    )
                }

                // 三个读数：一句话说清"现在是什么状态"。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusRow("云端文件", status.targetUrl.ifBlank { "还没填地址" })
                    StatusRow(
                        "上次同步",
                        if (status.lastSyncedAt <= 0L) "还没同步过" else
                            AppZone.format("M月d日 HH:mm", status.lastSyncedAt)
                    )
                    StatusRow(
                        "本地副本",
                        if (status.localCopySavedAt <= 0L) "还没生成" else
                            AppZone.format("M月d日 HH:mm", status.localCopySavedAt)
                    )
                    if (status.lastTaskCount >= 0) {
                        StatusRow("待办数", "${status.lastTaskCount} 条")
                    }
                    status.lastError?.let { error ->
                        Text(
                            text = error,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                // 安全边界。不加密是用户明确要的，那就必须在这里说清楚代价。
                Text(
                    text = "两个文件都不加密：任何能读到它的人都能看到你的全部待办与课程。" +
                        "口令本身不会写进文件，只保存在本机的系统密钥库里。本地副本在应用内部存储，" +
                        "即使云端暂时连不上也会先落盘。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = TextSecondary
                )

                if (message != null) {
                    Text(
                        text = message,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = if (messageIsError) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary
                    )
                }

                if (running) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(16.dp).height(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在和服务器通信…", fontSize = 11.5.sp, color = TextSecondary)
                    }
                }

                // 「立即同步」放在内容里而不是按钮行：按钮行留给"保存并测试"
                // 这一个**主操作**，两者语义不同，不该并排成同一种重量。
                Row {
                    TextButton(
                        onClick = onSyncNow,
                        enabled = !running && initialUrl.isNotBlank(),
                        modifier = Modifier.testTag("webdav_sync_now_button")
                    ) {
                        Text("立即同步一次", fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSaveAndTest(url, username, password, autoSync, fileName)
                },
                enabled = !running,
                modifier = Modifier.testTag("webdav_save_button")
            ) {
                Text("保存并测试")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("webdav_close_button")) {
                Text("关闭")
            }
        }
    )
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = TextSecondary,
            modifier = Modifier.width(64.dp)
        )
        Text(
            text = value,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
