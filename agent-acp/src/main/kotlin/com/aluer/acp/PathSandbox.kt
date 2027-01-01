package com.aluer.acp

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * 工作区路径沙箱。
 *
 * 所有 Agent 发起的 fs/read_text_file、fs/write_text_file 以及 terminal/create 的 cwd
 * 都必须经过本类校验，确保不会读取/写入工作区根目录之外的文件。
 *
 * 防护层级：
 * 1. 空路径/空字符/非法路径直接拒绝；
 * 2. 相对路径相对 [root] 解析后做 normalize，再检查是否位于 root 前缀内，拦截 `../` 路径穿越；
 * 3. 解析符号链接后的真实路径，防止通过工作区内的软链接逃逸到外部目录；
 * 4. 读取/写入内容受 [maxFileSizeBytes] 限制，防止 Agent 一次读写超大文件耗尽内存或磁盘。
 *
 * WHY 同时检查词法路径与真实路径：
 * 仅检查 normalize 后的词法路径无法阻止“工作区内软链接 -> /etc/passwd”这类逃逸；
 * 而仅检查真实路径又无法处理尚不存在的新建文件（需要解析其最近存在的上级目录）。
 *
 * @property root 工作区根目录（绝对、规范化）
 * @property maxFileSizeBytes 单次读取/写入允许的最大字节数
 */
class PathSandbox(
    root: Path,
    val maxFileSizeBytes: Long = DEFAULT_MAX_FILE_SIZE_BYTES
) {
    init {
        require(maxFileSizeBytes > 0) { "maxFileSizeBytes 必须大于 0" }
    }

    /** 工作区根目录，保证为绝对规范化路径。 */
    val root: Path = root.toAbsolutePath().normalize()

    /**
     * 构造时确定的根目录真实位置基准。
     *
     * WHY：根目录可能在沙箱创建后才被创建或被替换为符号链接。构造时先算出「根目录应有的真实位置」
     * （尚不存在时由最近存在的祖先真实路径拼回剩余段得到），每次校验再比对当前真实位置，位置变化即拒绝。
     */
    private val expectedRealRoot: Path = resolveRootRealPath(root)

    /** 解析路径当前的 `real` 位置；不存在时用最近存在祖先的真实路径拼回剩余段。 */
    private fun resolveRootRealPath(path: Path): Path {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return try {
                path.toRealPath()
            } catch (e: IOException) {
                throw PathSandboxException("无法解析工作区根目录真实位置: '$path' (${e.message})")
            }
        }
        val tail = ArrayDeque<Path>()
        var cursor: Path? = path
        while (cursor != null && !Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
            cursor.fileName?.let { tail.addFirst(it) }
            cursor = cursor.parent
        }
        if (cursor == null) return path
        val ancestorReal = try {
            cursor.toRealPath()
        } catch (e: IOException) {
            throw PathSandboxException("无法解析工作区根目录父级真实位置: '$cursor' (${e.message})")
        }
        var resolved = ancestorReal
        for (segment in tail) {
            resolved = resolved.resolve(segment)
        }
        return resolved.normalize()
    }

    /** 校验根目录真实位置未在构造后发生变化，并返回当前真实根。 */
    private fun resolveRealRoot(): Path {
        val current = resolveRootRealPath(root)
        if (current != expectedRealRoot) {
            throw PathSandboxException("工作区根目录真实位置发生变化: '$root' -> $current（基准: $expectedRealRoot）")
        }
        return current
    }

    /**
     * 校验并解析 Agent 传入的路径。
     *
     * @param rawPath 绝对路径或相对工作区根目录的路径
     * @return 规范化后的绝对路径（位于工作区内）
     * @throws PathSandboxException 路径穿越、符号链接逃逸或非法路径时抛出
     */
    fun resolve(rawPath: String): Path {
        if (rawPath.isBlank()) throw PathSandboxException("路径不能为空")
        if (rawPath.indexOf('\u0000') >= 0) throw PathSandboxException("路径包含非法空字符")
        val provided = try {
            Path.of(rawPath)
        } catch (e: InvalidPathException) {
            throw PathSandboxException("非法路径 '$rawPath': ${e.message}")
        }
        val candidate = (if (provided.isAbsolute) provided else root.resolve(provided))
            .normalize()
            .toAbsolutePath()
        if (!candidate.startsWith(root)) {
            throw PathSandboxException("路径越出工作区沙箱: '$rawPath' -> $candidate（工作区根目录: $root）")
        }
        verifyRealPathInsideRoot(candidate, rawPath)
        return candidate
    }

    /**
     * 解析符号链接后的真实位置校验。
     *
     * 对已存在路径直接 toRealPath 并检查前缀；对尚不存在的新文件，向上找到最近存在的祖先，
     * 解析祖先真实路径后拼回剩余路径段再检查，从而覆盖“软链接父目录 + 新文件名”的逃逸方式。
     */
    private fun verifyRealPathInsideRoot(candidate: Path, rawPath: String) {
        val realRoot = resolveRealRoot()
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            val real = try {
                candidate.toRealPath()
            } catch (e: IOException) {
                // 悬空软链接无法解析真实目标，可能是逃逸尝试，直接拒绝
                throw PathSandboxException("无法解析路径真实位置（可能是无效符号链接）: '$rawPath' -> $candidate (${e.message})")
            }
            if (!real.startsWith(realRoot)) {
                throw PathSandboxException("路径通过符号链接越出工作区沙箱: '$rawPath' -> $real（工作区真实根目录: $realRoot）")
            }
            return
        }
        val tail = ArrayDeque<Path>()
        var cursor: Path? = candidate
        while (cursor != null && !Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
            cursor.fileName?.let { tail.addFirst(it) }
            cursor = cursor.parent
        }
        if (cursor == null) {
            throw PathSandboxException("无法定位路径的已存在父目录: '$rawPath'")
        }
        val ancestorReal = try {
            cursor.toRealPath()
        } catch (e: IOException) {
            throw PathSandboxException("无法解析父目录真实位置（可能是无效符号链接）: $cursor (${e.message})")
        }
        var resolved = ancestorReal
        for (segment in tail) {
            resolved = resolved.resolve(segment)
        }
        resolved = resolved.normalize()
        if (!resolved.startsWith(realRoot)) {
            throw PathSandboxException("路径通过符号链接越出工作区沙箱: '$rawPath' -> $resolved（工作区真实根目录: $realRoot）")
        }
    }

    /**
     * 读取工作区内的文本文件。
     *
     * @param rawPath 相对或绝对路径
     * @param line 可选起始行号（1-based）
     * @param limit 可选最大行数
     * @return 文件文本；指定 line/limit 时返回对应行的子集（以 \n 连接）
     */
    fun readText(rawPath: String, line: Int? = null, limit: Int? = null): String {
        val path = resolve(rawPath)
        if (!Files.exists(path)) throw NoSuchFileException(path.toString())
        if (!Files.isRegularFile(path)) throw PathSandboxException("目标不是普通文件: $path")
        val size = try {
            Files.size(path)
        } catch (e: IOException) {
            throw e
        }
        if (size > maxFileSizeBytes) {
            throw PathSandboxException("文件大小 $size 字节超过沙箱上限 $maxFileSizeBytes 字节: $path")
        }
        if (line != null && line < 1) throw PathSandboxException("line 必须大于等于 1，实际为 $line")
        if (limit != null && limit < 0) throw PathSandboxException("limit 不能为负数，实际为 $limit")
        val raw = Files.readString(path, Charsets.UTF_8)
        if (line == null && limit == null) return raw
        val allLines = raw.lines()
        val startIndex = ((line ?: 1) - 1).coerceAtMost(allLines.size)
        val count = limit ?: (allLines.size - startIndex)
        if (count == 0) return ""
        val endIndex = (startIndex + count).coerceAtMost(allLines.size)
        return allLines.subList(startIndex, endIndex).joinToString("\n")
    }

    /**
     * 写入工作区内的文本文件（覆盖语义，必要时在工作区内创建父目录）。
     *
     * @throws PathSandboxException 目标越界、目标是目录或内容超过大小上限时抛出
     */
    fun writeText(rawPath: String, content: String) {
        val path = resolve(rawPath)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > maxFileSizeBytes) {
            throw PathSandboxException("写入内容大小 ${bytes.size} 字节超过沙箱上限 $maxFileSizeBytes 字节: $path")
        }
        if (Files.exists(path) && Files.isDirectory(path)) {
            throw PathSandboxException("目标路径是目录，无法写入文件: $path")
        }
        val parent = path.parent ?: throw PathSandboxException("目标路径没有父目录: $path")
        if (!Files.exists(parent)) {
            // 再次经过 resolve 校验，防止父目录创建过程中跨越沙箱边界
            val checkedParent = resolve(parent.toString())
            Files.createDirectories(checkedParent)
        }
        // 写入前再次校验真实路径，缩小检查与写入之间的软链接替换风险
        verifyRealPathInsideRoot(path, rawPath)
        Files.writeString(
            path,
            content,
            Charsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE
        )
    }

    /** 判断给定路径是否位于沙箱内（仅词法判断，供内部日志/测试使用）。 */
    fun contains(path: Path): Boolean = path.toAbsolutePath().normalize().startsWith(root)

    companion object {
        /** 默认单文件大小上限：1 MiB，避免 Agent 回调触发大内存分配。 */
        const val DEFAULT_MAX_FILE_SIZE_BYTES: Long = 1L * 1024L * 1024L
    }
}
