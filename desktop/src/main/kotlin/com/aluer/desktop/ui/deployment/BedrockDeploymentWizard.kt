package com.aluer.desktop.ui.deployment

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.BedrockDeployRequestInfo
import com.aluer.desktop.data.DeploymentCapabilities
import com.aluer.desktop.data.DeploymentRuntimesPayload
import com.aluer.desktop.data.DeploymentTarget
import com.aluer.desktop.data.DeploymentTaskInfo
import com.aluer.desktop.data.RuntimeCandidateInfo
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.DataState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.CanvasProgressBar
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.setup.InstallerConsole
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources

private enum class BedrockStep(val label: String) { TARGET("选择目标"), RUNTIME("运行时"), CONFIGURE("配置"), DEPLOY("部署") }

/**
 * 基岩版部署向导：选择目标 → 系统兼容性提示 → 运行时（系统/托管/源码构建）→ 目标配置 → 部署任务。
 * 所有能力与兼容性均来自后端目标模块，不在桌面端硬编码。
 */
@Composable
fun BedrockDeploymentWizard(
    appState: AppState,
    firstRun: Boolean,
    onBack: () -> Unit,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val targetsState by appState.deploymentTargets.collectAsState()
    val runtimesState by appState.deploymentRuntimes.collectAsState()
    val task by appState.deploymentTask.collectAsState()
    val actionError by appState.deploymentActionError.collectAsState()
    var step by remember { mutableStateOf(BedrockStep.TARGET) }
    var selectedTargetId by remember { mutableStateOf("") }
    var runtimeSource by remember { mutableStateOf("") }
    var selectedSystemPath by remember { mutableStateOf("") }
    var managedVersion by remember { mutableStateOf("") }
    var preparedRuntimePath by remember { mutableStateOf("") }
    var preparedRuntimeVersion by remember { mutableStateOf("") }

    val targetsPayload = targetsState.data
    val target = targetsPayload?.targets?.firstOrNull { it.id == selectedTargetId }

    LaunchedEffect(Unit) {
        if (targetsState.data == null) appState.loadDeploymentTargets()
    }

    fun selectTarget(next: DeploymentTarget) {
        selectedTargetId = next.id
        runtimeSource = ""
        selectedSystemPath = ""
        managedVersion = ""
        preparedRuntimePath = ""
        preparedRuntimeVersion = ""
        appState.clearDeploymentTask()
        if (next.compatibility.isIncompatible) return
        if (next.compatibility.runtimeRequired) {
            step = BedrockStep.RUNTIME
            appState.loadDeploymentRuntimes(next.id)
        } else {
            step = BedrockStep.CONFIGURE
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().widthIn(max = 1120.dp).align(Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Bedrock Edition 部署向导", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "基岩版目标各自独立：不同目标使用不同运行时、能力与配置体系，JE 与 BE 不互通。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (targetsPayload != null && targetsPayload.os.isNotBlank()) {
                    SeverityBadge("主机 ${targetsPayload.os} / ${targetsPayload.arch}", "info")
                }
                TextButton(onClick = onCancel) { Text(if (firstRun) "取消并返回入口" else "取消") }
            }
            Row(
                modifier = Modifier.fillMaxWidth().widthIn(max = 1120.dp).align(Alignment.CenterHorizontally),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BedrockStep.entries.forEachIndexed { index, item ->
                    val active = item == step
                    val done = item.ordinal < step.ordinal
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = when {
                            active -> MaterialTheme.colorScheme.primary
                            done -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ) {
                        Text(
                            text = (if (done) "✓ " else "${index + 1} ") + item.label,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 1120.dp)
                    .align(Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (step) {
                    BedrockStep.TARGET -> TargetStep(
                        targetsState = targetsState,
                        selectedId = selectedTargetId,
                        onSelect = ::selectTarget,
                        onRetry = { appState.loadDeploymentTargets() },
                        onBack = onBack,
                        onNext = { target?.let { selectTarget(it) } },
                    )
                    BedrockStep.RUNTIME -> {
                        val selected = target
                        if (selected == null) {
                            ErrorState(message = "未选择目标", onRetry = { step = BedrockStep.TARGET })
                        } else {
                            RuntimeStep(
                                target = selected,
                                state = runtimesState,
                                task = task?.takeIf { it.kind == "RUNTIME" && it.target == selected.id },
                                actionError = actionError,
                                runtimeSource = runtimeSource,
                                onRuntimeSourceChange = {
                                    runtimeSource = it
                                    preparedRuntimePath = ""
                                    preparedRuntimeVersion = ""
                                    appState.clearDeploymentTask()
                                },
                                selectedSystemPath = selectedSystemPath,
                                onSystemPathChange = {
                                    selectedSystemPath = it
                                    preparedRuntimePath = ""
                                    preparedRuntimeVersion = ""
                                    appState.clearDeploymentTask()
                                },
                                managedVersion = managedVersion,
                                onManagedVersionChange = {
                                    managedVersion = it
                                    preparedRuntimePath = ""
                                    preparedRuntimeVersion = ""
                                },
                                onPrepare = {
                                    val payload = runtimesState.data
                                    val version = when (runtimeSource) {
                                        "SOURCE_BUILD" -> payload?.recipe?.version.orEmpty()
                                        "MANAGED" -> managedVersion.ifBlank { payload?.defaultVersion.orEmpty() }
                                        else -> payload?.system?.firstOrNull { it.path == selectedSystemPath }?.version.orEmpty()
                                    }
                                    appState.prepareDeploymentRuntime(
                                        target = selected.id,
                                        source = runtimeSource,
                                        version = version,
                                        path = if (runtimeSource == "SYSTEM") selectedSystemPath else "",
                                    )
                                },
                                onRetryLoad = { appState.loadDeploymentRuntimes(selected.id) },
                                onBack = {
                                    appState.clearDeploymentTask()
                                    step = BedrockStep.TARGET
                                },
                                onNext = {
                                    val doneTask = task?.takeIf { it.succeeded && it.kind == "RUNTIME" }
                                    val payload = runtimesState.data
                                    if (doneTask != null) {
                                        preparedRuntimePath = doneTask.runtimePath
                                        preparedRuntimeVersion = doneTask.runtimeVersion
                                    } else if (runtimeSource == "SYSTEM") {
                                        val candidate = payload?.system?.firstOrNull { it.path == selectedSystemPath }
                                        preparedRuntimePath = candidate?.path ?: selectedSystemPath
                                        preparedRuntimeVersion = candidate?.version.orEmpty()
                                    } else if (runtimeSource == "MANAGED") {
                                        preparedRuntimePath = ""
                                        preparedRuntimeVersion = managedVersion.ifBlank { payload?.defaultVersion.orEmpty() }
                                    } else if (runtimeSource == "SOURCE_BUILD") {
                                        preparedRuntimePath = ""
                                        preparedRuntimeVersion = payload?.recipe?.version.orEmpty()
                                    }
                                    appState.clearDeploymentTask()
                                    step = BedrockStep.CONFIGURE
                                },
                                onCancelTask = { appState.cancelDeploymentTask() },
                            )
                        }
                    }
                    BedrockStep.CONFIGURE -> {
                        val selected = target
                        if (selected == null) {
                            ErrorState(message = "未选择目标", onRetry = { step = BedrockStep.TARGET })
                        } else {
                            ConfigureStep(
                                key = selected.id,
                                target = selected,
                                runtimeSource = runtimeSource,
                                selectedSystemPath = selectedSystemPath,
                                preparedRuntimePath = preparedRuntimePath,
                                preparedRuntimeVersion = preparedRuntimeVersion,
                                initialManagedVersion = managedVersion,
                                onBack = {
                                    step = if (selected.compatibility.runtimeRequired) BedrockStep.RUNTIME else BedrockStep.TARGET
                                },
                                onDeploy = { request ->
                                    appState.clearDeploymentTask()
                                    appState.startBedrockDeploy(request)
                                    step = BedrockStep.DEPLOY
                                },
                            )
                        }
                    }
                    BedrockStep.DEPLOY -> {
                        DeployStep(
                            target = target,
                            task = task,
                            actionError = actionError,
                            onCancelTask = { appState.cancelDeploymentTask() },
                            onBackToConfigure = {
                                appState.clearDeploymentTask()
                                step = BedrockStep.CONFIGURE
                            },
                            onDone = { instanceId -> onDone(instanceId) },
                            onCancel = onCancel,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetStep(
    targetsState: DataState<com.aluer.desktop.data.DeploymentTargetsPayload>,
    selectedId: String,
    onSelect: (DeploymentTarget) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    val payload = targetsState.data
    val targets = payload?.targets.orEmpty()
    val selected = targets.firstOrNull { it.id == selectedId }
    when {
        targetsState.loading && targets.isEmpty() -> LoadingState(text = "正在检测系统兼容性与基岩版目标…", modifier = Modifier.fillMaxWidth())
        targetsState.error != null && targets.isEmpty() -> ErrorState(
            message = "读取部署目标失败，请检查引擎连接后重试。",
            details = targetsState.error,
            modifier = Modifier.fillMaxWidth(),
            onRetry = onRetry,
        )
        targets.isEmpty() -> SectionCard(title = "没有可用目标", subtitle = "引擎未返回任何基岩版目标模块。") {
            OutlinedButton(onClick = onRetry) { Text("重试") }
        }
        else -> {
            SectionCard(
                title = "选择基岩版目标",
                subtitle = "系统兼容性由后端目标模块实时检测；状态为“不兼容”的目标无法继续。",
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    targets.chunked(2).forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { item ->
                                TargetCard(
                                    target = item,
                                    selected = item.id == selectedId,
                                    onClick = { onSelect(item) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onBack) { Text("返回 JE / BE 入口") }
                Button(
                    enabled = selected != null && !selected.compatibility.isIncompatible,
                    onClick = onNext,
                ) {
                    Text(
                        when {
                            selected == null -> "下一步"
                            selected.compatibility.isIncompatible -> "当前系统不兼容"
                            else -> "下一步：${if (selected.compatibility.runtimeRequired) "准备运行时" else "配置"} "
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TargetCard(
    target: DeploymentTarget,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val compat = target.compatibility
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = !compat.isIncompatible, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = when {
            selected -> MaterialTheme.colorScheme.secondaryContainer
            compat.isIncompatible -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(target.displayName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (target.isEol) SeverityBadge("EOL 已归档", "critical")
                if (target.isProxy) SeverityBadge("代理", "info")
                SeverityBadge(compat.statusLabel(), compat.severityKey())
            }
            Text(target.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "能力：" + target.capabilities.summaryLabels().joinToString(" · ").ifBlank { "无扩展能力" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "兼容性：${compat.summary}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            compat.issues.forEach { issue ->
                val prefix = when (issue.severity.uppercase()) {
                    "BLOCKER" -> "阻止"
                    "WARNING" -> "注意"
                    else -> "说明"
                }
                Text(
                    "· [$prefix] ${issue.message}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (issue.severity.equals("BLOCKER", true)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RuntimeStep(
    target: DeploymentTarget,
    state: DataState<DeploymentRuntimesPayload>,
    task: DeploymentTaskInfo?,
    actionError: String?,
    runtimeSource: String,
    onRuntimeSourceChange: (String) -> Unit,
    selectedSystemPath: String,
    onSystemPathChange: (String) -> Unit,
    managedVersion: String,
    onManagedVersionChange: (String) -> Unit,
    onPrepare: () -> Unit,
    onRetryLoad: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onCancelTask: () -> Unit,
) {
    val payload = state.data?.takeIf { it.target.equals(target.id, ignoreCase = true) }
    LaunchedEffect(payload?.target, payload?.defaultVersion) {
        if (payload != null && managedVersion.isBlank()) {
            onManagedVersionChange(payload.defaultVersion)
        }
    }
    LaunchedEffect(payload?.target, payload?.system) {
        if (payload != null && selectedSystemPath.isBlank()) {
            payload.system.firstOrNull { it.usable }?.path?.let(onSystemPathChange)
        }
    }
    LaunchedEffect(payload?.target, payload?.system, runtimeSource) {
        if (payload != null && runtimeSource.isBlank()) {
            onRuntimeSourceChange(if (payload.system.any { it.usable }) "SYSTEM" else "MANAGED")
        }
    }
    val recipe = payload?.recipe
    val sources = target.compatibility.runtimeSources
    val systemCandidates = payload?.system.orEmpty()
    val managedCandidates = payload?.managed.orEmpty()
    val running = task?.running == true
    val taskFailed = task != null && !task.running && !task.succeeded
    val runtimeValid = when (runtimeSource) {
        "SYSTEM" -> systemCandidates.any { it.usable && it.path == selectedSystemPath }
        "MANAGED" -> true
        "SOURCE_BUILD" -> recipe?.supported == true && recipe.ready
        else -> false
    }
    val canNext = payload != null && runtimeValid && !running && !taskFailed

    SectionCard(
        title = "${target.displayName} · 运行时准备",
        subtitle = "需要 ${target.compatibility.runtimeKind} ${target.compatibility.runtimeMinVersion.plus("+").takeIf { target.compatibility.runtimeMinVersion.isNotBlank() } ?: ""}；可选择系统运行时、受管下载或源码构建。",
    ) {
        when {
            state.loading && payload == null -> LoadingState(text = "正在探测系统与受管运行时…", modifier = Modifier.fillMaxWidth())
            state.error != null && payload == null -> ErrorState(
                message = "读取运行时信息失败。",
                details = state.error,
                modifier = Modifier.fillMaxWidth(),
                onRetry = onRetryLoad,
            )
            payload == null -> LoadingState(text = "等待运行时信息…", modifier = Modifier.fillMaxWidth())
            else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuntimeSourceChip("SYSTEM", "系统运行时", runtimeSource, sources, onRuntimeSourceChange)
                    RuntimeSourceChip("MANAGED", "托管运行时", runtimeSource, sources, onRuntimeSourceChange)
                    RuntimeSourceChip("SOURCE_BUILD", "源码构建", runtimeSource, sources, onRuntimeSourceChange)
                }
                when (runtimeSource) {
                    "SYSTEM" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("系统检测结果", style = MaterialTheme.typography.titleSmall)
                        if (systemCandidates.isEmpty()) {
                            Text(
                                "未检测到 ${target.compatibility.runtimeKind} 运行时；可改用托管运行时或源码构建。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        systemCandidates.forEach { candidate ->
                            RuntimeCandidateRow(
                                candidate = candidate,
                                selected = candidate.path == selectedSystemPath,
                                onClick = { if (candidate.usable) onSystemPathChange(candidate.path) },
                            )
                        }
                        payload.runtimeStorePath.takeIf { it.isNotBlank() }?.let {
                            Text("运行时缓存目录：$it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    "MANAGED" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("受管运行时", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "由 Aluer 下载并校验上游构建，缓存到 ${payload.runtimeStorePath.ifBlank { "data/runtimes" }}；部署时若缺失会自动准备。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = managedVersion,
                                onValueChange = onManagedVersionChange,
                                label = { Text("版本（留空使用默认 ${payload.defaultVersion}）") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(enabled = !running, onClick = onPrepare) { Text("下载并准备") }
                        }
                        if (managedCandidates.isNotEmpty()) {
                            Text("已安装的受管运行时", style = MaterialTheme.typography.labelLarge)
                            managedCandidates.forEach { candidate ->
                                RuntimeCandidateRow(candidate = candidate, selected = false, onClick = {})
                            }
                        }
                    }
                    "SOURCE_BUILD" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val info = recipe ?: com.aluer.desktop.data.RuntimeRecipeInfo()
                        Text(info.label.ifBlank { "源码构建" }, style = MaterialTheme.typography.titleSmall)
                        Text(
                            info.description.ifBlank { "没有可用的源码构建配方。" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!info.supported) {
                            Text(
                                info.unavailableReason.ifBlank { "当前系统不支持该运行时的源码构建。" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("目标版本：${info.version}", style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(enabled = !running && info.ready, onClick = onPrepare) { Text("开始源码构建") }
                            }
                            if (!info.ready) {
                                Text(
                                    "构建依赖不完整，无法开始源码构建：",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            info.dependencies.forEach { dep ->
                                val ok = dep.found || !dep.required
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SeverityBadge(if (dep.found) "已就绪" else if (dep.required) "缺失" else "可选", if (ok) "success" else "warning")
                                    Text(
                                        buildString {
                                            append(dep.name)
                                            if (dep.version.isNotBlank()) append(" · ${dep.version}")
                                            if (!dep.found && dep.hint.isNotBlank()) append(" — ${dep.hint}")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    else -> Text("请选择运行时来源。", style = MaterialTheme.typography.bodySmall)
                }
                actionError?.takeIf { it.isNotBlank() }?.let { InlineErrorBanner(message = "运行时操作失败。", details = it) }
                task?.let {
                    DeploymentTaskPanel(task = it, onCancel = onCancelTask)
                    if (it.succeeded && it.runtimePath.isNotBlank()) {
                        Text(
                            "已准备：${it.runtimeSource} ${it.runtimeVersion} · ${it.runtimePath}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                if (runtimeSource == "SOURCE_BUILD" && recipe?.supported == true && recipe.ready) {
                    Text(
                        "源码构建耗时较长，可在任务面板查看日志并取消；成功后结果会按 runtime/version/os/arch 缓存复用。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onBack, enabled = !running) { Text("返回目标选择") }
        Button(enabled = canNext, onClick = onNext) { Text("下一步：配置 ${target.displayName}") }
        if (taskFailed) {
            Text("运行时准备失败，可修改选项后重试", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun RowScope.RuntimeSourceChip(
    value: String,
    label: String,
    current: String,
    allowed: List<String>,
    onSelect: (String) -> Unit,
) {
    val enabled = allowed.isEmpty() || allowed.contains(value)
    val selected = current == value
    val modifier = Modifier.weight(1f)
    val text = label + if (!enabled) "（不可用）" else ""
    if (selected) {
        Button(onClick = { onSelect(value) }, enabled = enabled, modifier = modifier) { Text(text) }
    } else {
        OutlinedButton(onClick = { onSelect(value) }, enabled = enabled, modifier = modifier) { Text(text) }
    }
}

@Composable
private fun RuntimeCandidateRow(candidate: RuntimeCandidateInfo, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = candidate.usable, onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(candidate.summary.ifBlank { "${candidate.kind} ${candidate.version}" }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                SeverityBadge(if (candidate.usable) "可用" else "不可用", if (candidate.usable) "success" else "critical")
                if (selected) Text("✓", color = MaterialTheme.colorScheme.primary)
            }
            Text(
                "${candidate.source} · ${candidate.path}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
            candidate.issues.forEach { issue ->
                Text("· $issue", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ConfigureStep(
    key: String,
    target: DeploymentTarget,
    runtimeSource: String,
    selectedSystemPath: String,
    preparedRuntimePath: String,
    preparedRuntimeVersion: String,
    initialManagedVersion: String,
    onBack: () -> Unit,
    onDeploy: (BedrockDeployRequestInfo) -> Unit,
) {
    var name by remember(key) { mutableStateOf("") }
    var selectedVersion by remember(key) { mutableStateOf(target.recommendedVersion.ifBlank { target.versions.firstOrNull()?.version.orEmpty() }) }
    var serverPortText by remember(key) { mutableStateOf("19132") }
    var rconPortText by remember(key) { mutableStateOf("25575") }
    var extraPortText by remember(key) { mutableStateOf("19133") }
    var memoryText by remember(key) { mutableStateOf("2048") }
    var backendHost by remember(key) { mutableStateOf("127.0.0.1") }
    var autoStart by remember(key) { mutableStateOf(true) }
    var accepted by remember(key) { mutableStateOf(!target.requiresLicenseAcceptance) }
    var formError by remember(key) { mutableStateOf<String?>(null) }
    val caps = target.capabilities
    val needMemory = target.compatibility.runtimeKind == "JAVA"

    SectionCard(
        title = "${target.displayName} · 部署配置",
        subtitle = "仅显示该目标实际声明并支持的能力与配置项。",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "支持能力：" + caps.summaryLabels().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; formError = null },
                label = { Text("实例名称") },
                placeholder = { Text("例如：基岩生存服 / 主代理") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("目标版本", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (target.versions.isEmpty()) {
                    OutlinedTextField(
                        value = selectedVersion,
                        onValueChange = { selectedVersion = it },
                        label = { Text("版本") },
                        singleLine = true,
                        modifier = Modifier.widthIn(min = 220.dp),
                    )
                } else {
                    target.versions.forEach { v ->
                        val selected = v.version == selectedVersion
                        OutlinedButton(
                            onClick = { selectedVersion = v.version },
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Text(
                                buildString {
                                    append(v.label.ifBlank { v.version })
                                    if (v.note.isNotBlank()) append(" · ${v.note}")
                                },
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = serverPortText,
                    onValueChange = { serverPortText = it.filter(Char::isDigit); formError = null },
                    label = { Text(if (target.isProxy) "代理监听端口（UDP/TCP）" else "服务端口（UDP）") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                if (caps.rcon) {
                    OutlinedTextField(
                        value = rconPortText,
                        onValueChange = { rconPortText = it.filter(Char::isDigit); formError = null },
                        label = { Text("RCON 端口") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (caps.proxyBackends) {
                    OutlinedTextField(
                        value = extraPortText,
                        onValueChange = { extraPortText = it.filter(Char::isDigit); formError = null },
                        label = { Text("后端端口") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (needMemory) {
                    OutlinedTextField(
                        value = memoryText,
                        onValueChange = { memoryText = it.filter(Char::isDigit); formError = null },
                        label = { Text("内存 MB") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (caps.proxyBackends) {
                OutlinedTextField(
                    value = backendHost,
                    onValueChange = { backendHost = it.trim(); formError = null },
                    label = { Text("默认后端地址（必须私有/离线）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "NetherNet 还会占用同一端口的 TCP 信令与默认端口+8 的 UDP 媒体端口；请按实际网络放行。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Checkbox(checked = autoStart, onCheckedChange = { autoStart = it })
                Text("部署完成后自动启动实例", style = MaterialTheme.typography.bodySmall)
            }
            if (target.requiresLicenseAcceptance) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(target.licenseTitle, style = MaterialTheme.typography.titleSmall)
                        Text(target.licenseSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(checked = accepted, onCheckedChange = { accepted = it; formError = null })
                            Text("我已阅读并同意上述许可", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            target.securityNotice.takeIf { it.isNotBlank() }?.let { notice ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            if (target.notes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    target.notes.forEach { note ->
                        Text("· $note", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            target.installHint.takeIf { it.isNotBlank() }?.let {
                Text("安装流程：$it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            formError?.let { InlineErrorBanner(message = it) }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onBack) { Text("返回") }
        Button(
            onClick = {
                val serverPort = serverPortText.toIntOrNull()
                val rconPort = rconPortText.toIntOrNull()
                val extraPort = extraPortText.toIntOrNull()
                val memory = memoryText.toIntOrNull()
                val types = target.versions.map { it.version }
                when {
                    target.requiresLicenseAcceptance && !accepted -> formError = "请先阅读并同意 ${target.licenseTitle}"
                    selectedVersion.isBlank() -> formError = "请选择目标版本"
                    types.isNotEmpty() && selectedVersion !in types -> formError = "当前目标模块不支持版本 $selectedVersion"
                    serverPort == null || serverPort !in 1..65535 -> formError = "服务端口必须在 1–65535 之间"
                    caps.rcon && (rconPort == null || rconPort !in 1..65535) -> formError = "RCON 端口必须在 1–65535 之间"
                    caps.rcon && serverPort == rconPort -> formError = "服务端口与 RCON 端口不能相同"
                    caps.proxyBackends && (extraPort == null || extraPort !in 1..65535) -> formError = "后端端口必须在 1–65535 之间"
                    caps.proxyBackends && serverPort == extraPort -> formError = "后端端口不能与代理监听端口相同"
                    needMemory && (memory == null || memory < 128) -> formError = "内存至少 128 MB"
                    else -> {
                        val properties = LinkedHashMap<String, String>()
                        if (caps.proxyBackends) {
                            properties["backend.host"] = backendHost.ifBlank { "127.0.0.1" }
                            properties["backend.port"] = extraPort.toString()
                        }
                        val runtimePath = when (runtimeSource) {
                            "SYSTEM" -> preparedRuntimePath.ifBlank { selectedSystemPath }
                            else -> ""
                        }
                        val runtimeVersion = when (runtimeSource) {
                            "MANAGED" -> preparedRuntimeVersion.ifBlank { initialManagedVersion }
                            else -> preparedRuntimeVersion
                        }
                        formError = null
                        onDeploy(
                            BedrockDeployRequestInfo(
                                name = name.trim(),
                                target = target.id,
                                version = selectedVersion,
                                runtimeSource = if (target.compatibility.runtimeRequired) runtimeSource else "SYSTEM",
                                runtimePath = runtimePath,
                                runtimeVersion = runtimeVersion,
                                serverPort = serverPort,
                                rconPort = if (caps.rcon) rconPort else null,
                                extraPort = if (caps.proxyBackends) extraPort else null,
                                memoryMb = if (needMemory) memory else null,
                                autoStart = autoStart,
                                acceptLicense = accepted,
                                properties = properties,
                            ),
                        )
                    }
                }
            },
        ) { Text("开始部署 ${target.displayName}") }
    }
}

@Composable
private fun DeployStep(
    target: DeploymentTarget?,
    task: DeploymentTaskInfo?,
    actionError: String?,
    onCancelTask: () -> Unit,
    onBackToConfigure: () -> Unit,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val running = task?.running == true
    SectionCard(
        title = "部署任务 · ${target?.displayName ?: task?.target ?: "基岩版目标"}",
        subtitle = if (task != null) "任务 ${task.id} · ${task.phase} · ${task.message}" else "正在提交部署任务…",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                task == null && actionError.isNullOrBlank() -> LoadingState(text = "正在创建部署任务…", modifier = Modifier.fillMaxWidth())
                task == null && !actionError.isNullOrBlank() -> InlineErrorBanner(message = "无法启动部署。", details = actionError)
                else -> {
                    val current = task!!
                    CanvasProgressBar(progress = current.progressPercent / 100f)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SeverityBadge(
                            when {
                                current.succeeded -> "已完成"
                                current.failed -> "失败"
                                current.cancelled -> "已中断"
                                else -> "进行中"
                            },
                            when {
                                current.succeeded -> "success"
                                current.failed -> "critical"
                                current.cancelled -> "warning"
                                else -> "info"
                            },
                        )
                        Text(
                            "${current.progressPercent}% · ${current.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (current.running) {
                            OutlinedButton(onClick = onCancelTask) { Text("中断部署") }
                        }
                    }
                    if (current.error.isNotBlank()) {
                        InlineErrorBanner(message = "部署未完成。", details = current.error)
                    }
                    if (current.succeeded && current.instanceId.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("实例已创建：${current.instanceId}", style = MaterialTheme.typography.titleSmall)
                                if (current.runtimeVersion.isNotBlank()) {
                                    Text(
                                        "运行时：${current.runtimeSource} ${current.runtimeVersion} · ${current.runtimePath}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }
                    }
                    DeploymentTaskPanel(task = current, onCancel = onCancelTask)
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val current = task
        when {
            current == null -> OutlinedButton(onClick = onCancel) { Text("取消") }
            current.running -> Text("部署进行中，中断会清理未完成的实例与目录。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            current.succeeded -> {
                Button(enabled = current.instanceId.isNotBlank(), onClick = { onDone(current.instanceId) }) { Text("进入实例") }
            }
            else -> {
                OutlinedButton(onClick = onBackToConfigure) { Text("返回配置") }
                OutlinedButton(onClick = onCancel) { Text("关闭向导") }
            }
        }
    }
}

@Composable
fun DeploymentTaskPanel(task: DeploymentTaskInfo, onCancel: () -> Unit) {
    val entries = remember(task.logs, task.id) {
        task.logs.mapIndexed { index, line ->
            LogEntry(
                seq = index.toLong(),
                timestamp = task.startedAt,
                level = LogLevels.INFO,
                source = LogSources.INSTALLER,
                logger = "deployment",
                thread = "deployment",
                message = line,
                fields = mapOf("taskId" to task.id),
            )
        }
    }
    val job = com.aluer.desktop.data.SetupJob(
        jobId = task.id,
        phase = task.phase,
        status = task.status,
        progress = task.progressPercent / 100.0,
        progressPercent = task.progressPercent,
        message = task.message,
        error = task.error,
    )
    InstallerConsole(
        entries = entries,
        title = "Aluer Deployment · ${task.target.ifBlank { "target" }}",
        job = job,
        height = 280.dp,
        emptyText = if (task.running) "等待任务输出…" else "任务没有输出日志",
    )
    if (task.running) {
        TextButton(onClick = onCancel) { Text("中断任务") }
    }
}
