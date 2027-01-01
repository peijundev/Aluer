package com.aluer.desktop.ui.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aluer.desktop.about.AboutBuildInfo
import com.aluer.desktop.about.AboutCatalog
import com.aluer.desktop.about.AboutCategory
import com.aluer.desktop.about.AboutComponent
import com.aluer.desktop.about.AboutContact
import com.aluer.desktop.about.AboutPlatform
import com.aluer.desktop.about.AboutPlatforms
import com.aluer.desktop.about.AboutDeveloper
import com.aluer.desktop.about.AboutRepository
import com.aluer.desktop.about.AboutAuthors
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.SectionCard
import kotlinx.coroutines.delay
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/**
 * 关于页：Aluer 品牌、开发者、构建信息与引用组件许可。
 *
 * WHY：页面数据全部来自随包资源（`about/catalog.json`、`about/build-info.json` 与
 * `about/licenses/`），不依赖引擎连接；组件清单由根构建任务根据实际 dist 产物生成并校验，
 * 避免手动抄写依赖导致遗漏或许可过期。
 */
@Composable
fun AboutPage() {
    val catalog = remember { AboutRepository.loadCatalog() }
    val buildInfo = remember { AboutRepository.loadBuildInfo() }
    var selectedId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val detailScroll = rememberScrollState()
    val selected = selectedId?.let { id -> catalog.components.firstOrNull { it.id == id } }

    if (selected != null) {
        LaunchedEffect(selected.id) { detailScroll.scrollTo(0) }
        LicenseDetail(
            component = selected,
            scrollState = detailScroll,
            onBack = { selectedId = null },
        )
    } else {
        AboutCatalogView(
            catalog = catalog,
            buildInfo = buildInfo,
            listState = listState,
            onSelect = { component -> selectedId = component.id },
        )
    }
}

@Composable
private fun AboutCatalogView(
    catalog: AboutCatalog,
    buildInfo: AboutBuildInfo,
    listState: LazyListState,
    onSelect: (AboutComponent) -> Unit,
) {
    val grouped = remember(catalog) { AboutRepository.grouped(catalog) }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
    ) {
        item(key = "about-hero") { AboutHero(buildInfo) }
        item(key = "about-developers") { DeveloperSection() }
        item(key = "about-build") { BuildInfoSection(buildInfo) }
        item(key = "about-platforms") { SupportedPlatformsSection() }
        item(key = "about-components-header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "引用组件",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (catalog.components.isEmpty()) {
                        "组件目录未加载；请重新构建应用以生成关于页资源。"
                    } else {
                        "共 ${catalog.components.size} 个组件。点击任意组件可查看该组件的完整许可证与声明。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (catalog.components.isEmpty()) {
            item(key = "about-empty") {
                EmptyState(
                    title = "没有可显示的组件",
                    description = "请运行 ./gradlew generateAboutCatalog 后重新构建桌面端。",
                )
            }
        } else {
            grouped.forEach { (category, components) ->
                item(key = "about-category-${category.id}") {
                    CategoryHeader(category, components.size)
                }
                items(components, key = { "about-component-${it.id}" }) { component ->
                    ComponentRow(component = component, onClick = { onSelect(component) })
                }
            }
        }
        item(key = "about-footer") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Aluer ServerUtility 以 GPL-3.0 发布；第三方组件的许可与声明见上方各组件详情。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                ExternalLink("项目仓库", AboutRepository.PROJECT_URL)
                ExternalLink("问题反馈", AboutRepository.ISSUES_URL)
            }
        }
    }
}

@Composable
private fun AboutHero(buildInfo: AboutBuildInfo) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(132.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Image(
                        painter = painterResource("logo.png"),
                        contentDescription = "Aluer 徽标",
                        contentScale = ContentScale.Fit,
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimaryContainer),
                        modifier = Modifier.size(88.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Aluer ServerUtility",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "版本 ${buildInfo.appVersion.ifBlank { "-" }}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "Aluer 维护者 Peijun Zhao (PeijunDev) · 灵感来源 Uimyora",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "使用 Gradle 与 Spring 构建",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DeveloperSection() {
    Column(verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
        Text(
            text = "开发者与灵感来源",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth >= 720.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                    verticalAlignment = Alignment.Top,
                ) {
                    DeveloperCard(AboutAuthors.peijun, Modifier.weight(1f))
                    DeveloperCard(AboutAuthors.uimyora, Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(AluerSpacing.md)) {
                    DeveloperCard(AboutAuthors.peijun)
                    DeveloperCard(AboutAuthors.uimyora)
                }
            }
        }
    }
}

@Composable
private fun DeveloperCard(developer: AboutDeveloper, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DeveloperAvatar(developer)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = developer.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    developer.handle?.let { handle ->
                        Text(
                            text = handle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = developer.role.ifBlank { "开发者" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (developer.bio.isNotBlank()) {
                Spacer(Modifier.height(AluerSpacing.sm))
                Text(
                    text = developer.bio,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (developer.contacts.isNotEmpty()) {
                Spacer(Modifier.height(AluerSpacing.sm))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Spacer(Modifier.height(AluerSpacing.xs))
                ContactList(developer.contacts)
            }
        }
    }
}

@Composable
private fun DeveloperAvatar(developer: AboutDeveloper) {
    val avatar = developer.avatar?.takeIf { AboutRepository.resourceExists(it) }
    if (avatar != null) {
        Image(
            painter = painterResource(avatar),
            contentDescription = "${developer.name} 的头像",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = developer.name.trim().take(1).uppercase().ifBlank { "?" },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun ContactList(contacts: List<AboutContact>) {
    val uriHandler = LocalUriHandler.current
    var feedback by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(2500)
            feedback = null
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        contacts.forEach { contact ->
            val clickable = contact.copyable || contact.uri != null
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .then(
                        if (clickable) {
                            Modifier.clickable {
                                when {
                                    contact.copyable -> {
                                        feedback = if (copyToClipboard(contact.value)) {
                                            "已复制${contact.label}：${contact.value}"
                                        } else {
                                            "复制失败，请手动选择文本"
                                        }
                                    }
                                    contact.uri != null -> {
                                        runCatching { uriHandler.openUri(contact.uri) }
                                            .onFailure { feedback = "无法打开 ${contact.label} 链接" }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ContactIcon(contact)
                Text(
                    text = contact.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(68.dp),
                )
                Text(
                    text = contact.value,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (clickable) {
                    Text(
                        text = if (contact.copyable) "复制" else "打开 ↗",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        feedback?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
        }
    }
}

@Composable
private fun ContactIcon(contact: AboutContact) {
    val icon = contact.icon?.takeIf { AboutRepository.resourceExists(it) }
    if (icon != null) {
        Image(
            painter = painterResource(icon),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(18.dp),
        )
    } else {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "@",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun copyToClipboard(text: String): Boolean =
    runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        true
    }.getOrDefault(false)

@Composable
private fun BuildInfoSection(buildInfo: AboutBuildInfo) {
    SectionCard(
        title = "构建信息",
        subtitle = "使用 Gradle 与 Spring 构建",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            BuildBadge(
                name = "Gradle",
                version = buildInfo.gradleVersion,
                icon = "about/icons/gradle.png",
                url = "https://gradle.org/",
                modifier = Modifier.weight(1f),
            )
            BuildBadge(
                name = "Spring Boot",
                version = buildInfo.springBootVersion,
                icon = "about/icons/springboot.png",
                url = "https://spring.io/projects/spring-boot",
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(AluerSpacing.sm))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            BuildBadge(
                name = "Kotlin",
                version = buildInfo.kotlinVersion,
                icon = "about/icons/kotlin.png",
                url = "https://kotlinlang.org/",
                modifier = Modifier.weight(1f),
            )
            BuildBadge(
                name = "Compose Multiplatform",
                version = buildInfo.composeVersion,
                icon = "about/icons/jetbrains.png",
                url = "https://www.jetbrains.com/lp/compose-multiplatform/",
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(AluerSpacing.sm))
        KeyValueRow("Aluer ServerUtility", buildInfo.appVersion)
        Spacer(Modifier.height(AluerSpacing.xs))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ExternalLink("Gradle", "https://gradle.org/")
            ExternalLink("Spring", "https://spring.io/")
            ExternalLink("Kotlin", "https://kotlinlang.org/")
        }
    }
}

@Composable
private fun BuildBadge(
    name: String,
    version: String,
    icon: String,
    url: String,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    Surface(
        modifier = modifier.clip(RoundedCornerShape(10.dp)).clickable {
            runCatching { uriHandler.openUri(url) }
        },
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (AboutRepository.resourceExists(icon)) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFFF7F9FC),
                    modifier = Modifier.size(26.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize().padding(3.dp), contentAlignment = Alignment.Center) {
                        Image(
                            painter = painterResource(icon),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = version.ifBlank { "-" },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "↗",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SupportedPlatformsSection() {
    var linkError by remember { mutableStateOf<String?>(null) }
    SectionCard(
        title = "支持的 Minecraft 平台",
        subtitle = "Java Edition、Bedrock Edition 与基岩互通；点击平台可打开官网或上游项目页",
    ) {
        PlatformGroup("Java Edition", AboutPlatforms.java) { linkError = it }
        Spacer(Modifier.height(AluerSpacing.sm))
        PlatformGroup("Bedrock Edition", AboutPlatforms.bedrock) { linkError = it }
        Spacer(Modifier.height(AluerSpacing.sm))
        PlatformGroup("基岩版互通", AboutPlatforms.interop) { linkError = it }
        linkError?.let { error ->
            Spacer(Modifier.height(AluerSpacing.xs))
            Text(
                text = error,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(AluerSpacing.xs))
        Text(
            text = "BDS 为 Minecraft 官方 Bedrock Dedicated Server；PocketMine-MP 已归档（EOL），仅保留兼容托管。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformGroup(
    title: String,
    platforms: List<AboutPlatform>,
    onLinkError: (String) -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    Text(
        text = "$title · ${platforms.size}",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(6.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
    ) {
        platforms.forEach { platform ->
            PlatformChip(
                platform = platform,
                onClick = {
                    runCatching { uriHandler.openUri(platform.url) }
                        .onFailure { onLinkError("无法打开 ${platform.name} 链接：${platform.url}") }
                },
            )
        }
    }
}

@Composable
private fun PlatformChip(platform: AboutPlatform, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .widthIn(min = 210.dp, max = 290.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClickLabel = "打开 ${platform.name} 主页", onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            val icon = platform.icon?.takeIf { AboutRepository.resourceExists(it) }
            if (icon != null) {
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = Color(0xFFF7F9FC),
                    modifier = Modifier.size(30.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize().padding(4.dp), contentAlignment = Alignment.Center) {
                        Image(
                            painter = painterResource(icon),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = platform.name.trim().firstOrNull { it.isLetter() }?.uppercaseChar()?.toString() ?: "?",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = platform.name,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = platform.summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "↗",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ExternalLink(
    label: String,
    url: String,
    modifier: Modifier = Modifier,
    leadingLabel: String? = null,
    showArrow: Boolean = true,
) {
    val uriHandler = LocalUriHandler.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = "打开 $label") { runCatching { uriHandler.openUri(url) } }
            .padding(horizontal = 2.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!leadingLabel.isNullOrBlank()) {
            Text(
                text = leadingLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showArrow) {
            Text(
                text = "↗",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun CategoryHeader(category: AboutCategory, count: Int) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = category.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "$count",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (category.description.isNotBlank()) {
            Text(
                text = category.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ComponentRow(component: AboutComponent, onClick: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    Surface(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ComponentIcon(component, 44.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = component.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (component.summary.isNotBlank()) {
                    Text(
                        text = component.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (component.version.isNotBlank()) {
                        Text(
                            text = component.version,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = component.licenseIds.joinToString(" · ") { AboutRepository.shortLicenseName(it) },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
            component.homepage?.takeIf { it.isNotBlank() }?.let { homepage ->
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable(
                            onClickLabel = "打开 ${component.name} 主页",
                        ) { runCatching { uriHandler.openUri(homepage) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "↗",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = "›",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ComponentIcon(component: AboutComponent, size: Dp = 44.dp) {
    val icon = component.icon?.takeIf { AboutRepository.resourceExists(it) }
    if (icon != null) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFFF7F9FC),
            modifier = Modifier.size(size),
        ) {
            Box(modifier = Modifier.fillMaxSize().padding(7.dp), contentAlignment = Alignment.Center) {
                Image(
                    painter = painterResource(icon),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = component.name.trim().firstOrNull { it.isLetter() }?.uppercaseChar()?.toString() ?: "?",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun LicenseDetail(
    component: AboutComponent,
    scrollState: androidx.compose.foundation.ScrollState,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
    ) {
        TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
            Text("← 返回引用组件")
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ComponentIcon(component, 56.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = component.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (component.version.isNotBlank()) {
                            Text(
                                text = "版本 ${component.version}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = component.licenseIds.joinToString(" · ") { AboutRepository.shortLicenseName(it) },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (component.summary.isNotBlank()) {
                    Text(
                        text = component.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                component.homepage?.takeIf { it.isNotBlank() }?.let { homepage ->
                    ExternalLink(homepage, homepage, leadingLabel = "项目主页：")
                }
            }
        }
        component.notice?.takeIf { it.isNotBlank() }?.let { notice ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "声明",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    SelectionContainer {
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        component.licenseIds.forEach { licenseId ->
            val licenseText = AboutRepository.licenseText(licenseId)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = AboutRepository.licenseName(licenseId),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = licenseId,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    AboutRepository.licenseUrl(licenseId)?.let { url ->
                        ExternalLink(url, url, leadingLabel = "许可原文：")
                    }
                    if (licenseText.isNullOrBlank()) {
                        Text(
                            text = "未找到该许可证的完整文本，请检查安装包中的 licenses 资源。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        SelectionContainer {
                            Text(
                                text = licenseText.trim(),
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}
