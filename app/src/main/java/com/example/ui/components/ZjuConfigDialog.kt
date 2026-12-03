package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LimeGreenTileFaint
import com.example.ui.theme.TextSecondary

/**
 * 「学在浙大」配置弹层。
 *
 * 抽屉里原来那颗只指向教务账号登录的「ZJU」行，合并成这里的一个入口：
 * 账号绑定仍在本弹层内进入；两个界面开关（抑制登录提示、总览卡片显隐）也收在这里。
 *
 * ## 这一层只动偏好，不碰数据
 *
 * - 账号绑定走 [onOpenAccount]（既有云端账号弹层）；
 * - 「不再提示登录」写偏好 [com.example.data.repository.ZjuPreference.suppressLoginPrompt]；
 * - 「在总览显示待办」写 [com.example.data.repository.ZjuPreference.showDashboardCard]。
 *
 * 开关改的都是界面表现，不会删掉已经同步下来的待办，也不会注销凭据。
 */
@Composable
fun ZjuConfigDialog(
    boundStudentId: String?,
    loginPromptSuppressed: Boolean,
    dashboardCardVisible: Boolean,
    onDismiss: () -> Unit,
    onOpenAccount: () -> Unit,
    onLoginPromptSuppressedChange: (Boolean) -> Unit,
    onDashboardCardVisibleChange: (Boolean) -> Unit
) {
    GlassOverlayHost(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "学在浙大",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("zju_config_content")
            ) {
                AccountRow(
                    boundStudentId = boundStudentId,
                    onClick = onOpenAccount
                )

                Spacer(modifier = Modifier.height(12.dp))

                ConfigToggleRow(
                    title = "不再提示登录",
                    hint = "未绑定凭据时刷新待办，只给文字提示，不再弹出登录窗口",
                    checked = loginPromptSuppressed,
                    onCheckedChange = onLoginPromptSuppressedChange,
                    switchTestTag = "zju_config_suppress_login_switch"
                )

                Spacer(modifier = Modifier.height(12.dp))

                ConfigToggleRow(
                    title = "在总览显示待办",
                    hint = "总览主卡背面的「学在浙大待交作业」那一列",
                    checked = dashboardCardVisible,
                    onCheckedChange = onDashboardCardVisibleChange,
                    switchTestTag = "zju_config_dashboard_card_switch"
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag("zju_config_done_button")
            ) {
                Text(
                    "完成",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    )
}

@Composable
private fun AccountRow(
    boundStudentId: String?,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .testTag("zju_config_account_row")
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(LimeGreenTileFaint),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudSync,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "浙大教务账号",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = boundStudentId ?: "未绑定 · 点此登录",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (boundStudentId == null) TextSecondary else MaterialTheme.colorScheme.onSurface
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun ConfigToggleRow(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        CompactSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTestTag)
        )
    }
}
