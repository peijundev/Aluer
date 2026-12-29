package com.aluer.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.ProfileInfo
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.ConfirmDialog
import com.aluer.desktop.ui.DataTable
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.Format
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.MonoTextArea
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.TableColumn
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.EnvironmentProfileJson
import com.aluer.protocol.env.UiConfig
import kotlinx.coroutines.launch

/**
 * 环境页：Environment Profile 脱敏展示、JSON 编辑、本地校验与保存/删除。
 *
 * WHY：Profile 是引擎、工作区、MCP、ACP Agent、Hook 与 UI 偏好的统一配置载体；
 * 直接编辑 JSON 比堆叠几十个表单更贴近真实使用方式，但必须先在本地按协议模型校验，
 * 再由引擎二次校验，避免保存损坏的配置或回显凭据。
 */
@Composable
fun EnvironmentPage(appState: AppState) {
    val profilesState by appState.profiles.collectAsState()
    val selectedId by appState.selectedProfileId.collectAsState()
    val detailState by appState.profileDetail.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    val scope = rememberCoroutineScope()

    val profiles = profilesState.data.orEmpty()
    val detail = detailState.data
    var editorText by remember { mutableStateOf("") }
    var editorError by remember { mutableStateOf<String?>(null) }
    var editorInfo by remember { mutableStateOf<String?>(null) }
    var loadedProfileId by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ProfileInfo?>(null) }

    // 仅在选中 Profile 切换（或首次加载到详情）时覆盖编辑器，避免自动刷新冲掉用户未保存编辑。
    LaunchedEffect(detail?.id) {
        val loaded = detail ?: return@LaunchedEffect
        if (loaded.id != loadedProfileId) {
            loadedProfileId = loaded.id
            editorText = runCatching {
                EnvironmentProfileJson.encodePretty(EnvironmentProfileJson.decodeFromJsonElement(loaded.raw))
            }.getOrElse { loaded.raw.toString() }
            editorError = null
            editorInfo = "已加载 Profile ${loaded.id}（引擎已脱敏敏感字段）"
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Environment Profiles · ${profiles.size} 个",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "GET/POST/DELETE /api/acp/profiles · 敏感字段由引擎 SecretRedactor 脱敏，不显示明文密钥",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { appState.refreshProfiles() }) { Text("刷新列表") }
            OutlinedButton(
                onClick = {
                    loadedProfileId = null
                    editorText = newProfileTemplate()
                    editorError = null
                    editorInfo = "已填入新 Profile 模板，请修改 id/name 后保存"
                },
            ) { Text("新建模板") }
        }

        if (profilesState.error != null && profiles.isNotEmpty()) {
            InlineErrorBanner(
                message = "刷新 Profile 失败（显示上次数据）：${profilesState.error}",
                onRetry = { appState.refreshProfiles() },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            ) {
                SectionCard(
                    title = "Profile 列表",
                    subtitle = "点击选择要查看/编辑的 Profile",
                ) {
                    when {
                        profiles.isEmpty() && profilesState.loading -> LoadingState(text = "正在加载 Profile 列表…")
                        profiles.isEmpty() && profilesState.error != null -> ErrorState(
                            message = profilesState.error ?: "加载失败",
                            onRetry = { appState.refreshProfiles() },
                        )
                        profiles.isEmpty() -> EmptyState(
                            title = "暂无 Environment Profile",
                            description = "点击上方「新建模板」创建并保存第一个 Profile",
                        )
                        else -> DataTable(
                            columns = listOf(
                                TableColumn("ID", 1.2f),
                                TableColumn("名称", 1.1f),
                                TableColumn("版本", 0.55f),
                                TableColumn("描述", 1.5f),
                                TableColumn("ACP Agents", 1f),
                            ),
                            rows = profiles.map { profile ->
                                listOf(
                                    profile.id,
                                    profile.name,
                                    profile.version,
                                    profile.description.ifBlank { "-" },
                                    profile.acpAgentIds.joinToString(", ").ifBlank { "-" },
                                )
                            },
                            selectedIndex = profiles.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 },
                            onRowClick = { appState.selectProfile(profiles[it].id) },
                            emptyText = "暂无 Profile",
                        )
                    }
                }

                SectionCard(
                    title = "脱敏展示",
                    subtitle = if (detail != null) "GET /api/acp/profiles/${detail.id}" else "选择 Profile 查看脱敏字段",
                    actions = {
                        if (detail != null) {
                            SeverityBadge(text = "已脱敏", severityKey = "success")
                        }
                    },
                ) {
                    when {
                        detail == null && detailState.loading -> LoadingState(text = "正在加载 Profile 详情…")
                        detail == null && detailState.error != null -> ErrorState(
                            message = detailState.error ?: "加载详情失败",
                            onRetry = { selectedId?.let { appState.selectProfile(it) } },
                        )
                        detail == null -> EmptyState(title = "未选择 Profile", description = "点击左侧列表中的任意 Profile")
                        else -> {
                            if (detailState.error != null) {
                                InlineErrorBanner(message = "刷新详情失败：${detailState.error}")
                                Spacer(Modifier.height(AluerSpacing.sm))
                            }
                            Text(detail.name.ifBlank { detail.id }, style = MaterialTheme.typography.titleSmall)
                            if (detail.description.isNotBlank()) {
                                Text(
                                    text = detail.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
                                )
                            }
                            KeyValueRow("ID", detail.id, mono = true)
                            KeyValueRow("版本", detail.version)
                            KeyValueRow("引擎地址", detail.baseUrl.ifBlank { "-" }, mono = true)
                            KeyValueRow("认证方式", detail.authMode.ifBlank { "NONE" })
                            KeyValueRow("工作区 cwd", detail.cwd.ifBlank { "-" }, mono = true)
                            KeyValueRow("ACP Agents", detail.acpAgentIds.joinToString(", ").ifBlank { "未配置" })
                            Spacer(Modifier.height(AluerSpacing.md))
                            OutlinedButton(
                                onClick = { deleteTarget = detail },
                                enabled = "profile-delete-${detail.id}" !in busyActions,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) { Text("删除此 Profile") }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1.15f),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            ) {
                SectionCard(
                    title = "JSON 编辑",
                    subtitle = "按 EnvironmentProfile schema 编辑；保存前会本地反序列化校验并自动补全默认字段",
                    actions = {
                        SeverityBadge(
                            text = if (loadedProfileId == null) "新 Profile" else "编辑 $loadedProfileId",
                            severityKey = if (loadedProfileId == null) "info" else "success",
                        )
                    },
                ) {
                    Text(
                        text = "提示：敏感信息只允许填写变量名引用（tokenRef / passwordRef / secretRefs），不要把明文密钥写入 Profile；引擎返回的脱敏占位值请勿直接回填保存。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(AluerSpacing.sm))
                    MonoTextArea(
                        value = editorText,
                        onValueChange = {
                            editorText = it
                            editorError = null
                        },
                        label = "EnvironmentProfile JSON",
                        modifier = Modifier.fillMaxWidth().height(440.dp),
                        minLines = 18,
                        readOnly = saving,
                        placeholder = "{ \"id\": \"...\" }",
                    )
                    if (editorError != null) {
                        Spacer(Modifier.height(AluerSpacing.sm))
                        InlineErrorBanner(message = editorError ?: "")
                    }
                    if (editorInfo != null && editorError == null) {
                        Spacer(Modifier.height(AluerSpacing.sm))
                        Text(
                            text = editorInfo ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(AluerSpacing.md))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                try {
                                    val profile = EnvironmentProfileJson.decode(editorText)
                                    editorText = EnvironmentProfileJson.encodePretty(profile)
                                    editorError = null
                                    editorInfo = "校验通过：id=${profile.id}, acpAgents=${profile.acpAgents.size}, mcpServers=${profile.mcpServers.size}"
                                } catch (e: Exception) {
                                    editorError = "JSON 校验失败：${e.message?.take(300) ?: "格式错误"}"
                                    editorInfo = null
                                }
                            },
                            enabled = !saving,
                        ) { Text("格式化 / 校验") }
                        OutlinedButton(
                            onClick = {
                                val raw = detail?.raw
                                if (raw != null) {
                                    editorText = runCatching {
                                        EnvironmentProfileJson.encodePretty(EnvironmentProfileJson.decodeFromJsonElement(raw))
                                    }.getOrElse { raw.toString() }
                                    editorError = null
                                    editorInfo = "已从引擎响应重新加载 ${detail.id}"
                                } else {
                                    appState.refreshProfiles()
                                    editorInfo = "已请求刷新 Profile 列表"
                                }
                            },
                            enabled = !saving,
                        ) { Text("重新加载") }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                saving = true
                                editorError = null
                                scope.launch {
                                    val result = appState.saveProfileFromJson(editorText)
                                    saving = false
                                    result.onSuccess { info ->
                                        loadedProfileId = info.id
                                        editorInfo = "已保存 Profile ${info.id}"
                                        editorError = null
                                        runCatching {
                                            val canonical = EnvironmentProfileJson.decode(editorText)
                                            editorText = EnvironmentProfileJson.encodePretty(canonical)
                                        }
                                    }.onFailure { error ->
                                        editorError = error.message ?: "保存失败"
                                        editorInfo = null
                                    }
                                }
                            },
                            enabled = !saving && editorText.isNotBlank(),
                        ) { Text(if (saving) "保存中…" else "保存 Profile") }
                    }
                }

                SectionCard(
                    title = "常用字段示例",
                    subtitle = "可直接复制到左侧 JSON 中按需补充",
                ) {
                    Text(
                        text = """
                            {
                              "id": "security-analyst",
                              "name": "安全分析 Agent",
                              "engine": { "baseUrl": "http://127.0.0.1:8080", "authMode": "BEARER", "tokenRef": "ALUER_ENGINE_TOKEN" },
                              "workspaces": { "cwd": "/path/to/workspace", "ruleFiles": ["CLAUDE.md", "AGENTS.md"] },
                              "acpAgents": [
                                { "id": "analyst", "name": "Analyst", "adapterPreset": "CLAUDE_CODE", "permissionMode": "READ_ONLY", "autoStart": false }
                              ],
                              "ui": { "theme": "dark", "density": "comfortable", "refreshIntervalSeconds": 5 }
                            }
                        """.trimIndent(),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    deleteTarget?.let { profile ->
        ConfirmDialog(
            title = "删除 Profile：${profile.id}？",
            message = "将调用 DELETE /api/acp/profiles/${profile.id} 删除用户级 Profile；绑定该 Profile 的 ACP Agent 下次启动会失败。此操作不可撤销。",
            confirmLabel = "删除 Profile",
            danger = true,
            onConfirm = {
                deleteTarget = null
                if (loadedProfileId == profile.id) loadedProfileId = null
                appState.deleteProfile(profile.id)
            },
            onDismiss = { deleteTarget = null },
        )
    }
}

/**
 * 生成一份合法的初始 EnvironmentProfile 模板。
 *
 * WHY：EnvironmentProfile 字段较多且带默认值，给用户可运行的最小模板比空白编辑器更不容易出错。
 */
private fun newProfileTemplate(): String = EnvironmentProfileJson.encodePretty(
    EnvironmentProfile(
        id = "new-profile",
        name = "新 Environment Profile",
        description = "由桌面客户端创建",
        ui = UiConfig(theme = "dark", density = "comfortable", refreshIntervalSeconds = 5),
    ),
)
