package com.aluer.selfhost

import com.aluer.protocol.server.ServerIconInfoDto
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64

/**
 * Minecraft 服务器图标（`server-icon.png`）读写与校验。
 *
 * <p>Minecraft 仅接受 64x64 的 PNG 图片。本类在写入前校验 PNG 签名与 IHDR 尺寸，
 * 限制文件大小（512 KB），并采用临时文件 + 原子替换，避免写入损坏图标或路径逃逸。</p>
 */
class ServerIconStore {
    data class IconData(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val sha256: String,
    ) {
        fun toDto(): ServerIconInfoDto = ServerIconInfoDto(
            present = true,
            sizeBytes = bytes.size.toLong(),
            width = width,
            height = height,
            sha256 = sha256,
            dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes),
        )
    }

    fun filePath(serverDir: Path): Path =
        ServerPropertiesStore.validateServerDirPath(serverDir).resolve(FILE_NAME)

    /** 读取并校验已有服务器图标；不存在或内容/尺寸非法时返回 null。 */
    fun read(serverDir: Path): IconData? {
        val path = filePath(serverDir)
        if (!Files.isRegularFile(path)) return null
        val bytes = runCatching { Files.readAllBytes(path) }.getOrNull() ?: return null
        val dims = runCatching { validatePng(bytes) }.getOrNull() ?: return null
        return IconData(bytes, dims.first, dims.second, sha256(bytes))
    }

    /** 校验并原子写入 server-icon.png。 */
    fun save(serverDir: Path, bytes: ByteArray): IconData {
        val (width, height) = validatePng(bytes)
        val target = filePath(serverDir)
        val parent = target.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val tmp = target.resolveSibling("${target.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.write(tmp, bytes)
            runCatching {
                Files.setPosixFilePermissions(
                    tmp,
                    setOf(
                        java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                        java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                        java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                        java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
                    ),
                )
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
        return IconData(bytes, width, height, sha256(bytes))
    }

    /** 删除 server-icon.png；返回是否实际删除了文件。 */
    fun delete(serverDir: Path): Boolean {
        val path = filePath(serverDir)
        return runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
    }

    /** 校验 PNG 签名与 IHDR 尺寸，返回 (width, height)。 */
    fun validatePng(bytes: ByteArray): Pair<Int, Int> {
        if (bytes.isEmpty()) throw SetupValidationException("图标内容为空")
        if (bytes.size > MAX_ICON_BYTES) {
            throw SetupValidationException("图标文件过大（${bytes.size} 字节，最多 $MAX_ICON_BYTES 字节）")
        }
        if (bytes.size < MIN_PNG_LENGTH || !PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] }) {
            throw SetupValidationException("图标必须是 PNG 图片")
        }
        // PNG 结构：签名(8) + IHDR 长度(4) + "IHDR"(4) + width(4) + height(4)
        val ihdrTag = String(bytes, 12, 4, Charsets.US_ASCII)
        if (ihdrTag != "IHDR") throw SetupValidationException("PNG 文件结构无效（缺少 IHDR）")
        val width = readIntBigEndian(bytes, 16)
        val height = readIntBigEndian(bytes, 20)
        if (width != ICON_SIZE || height != ICON_SIZE) {
            throw SetupValidationException("服务器图标必须为 ${ICON_SIZE}x$ICON_SIZE 像素（当前 ${width}x$height）")
        }
        if (!bytes.containsIend()) throw SetupValidationException("PNG 文件不完整（缺少 IEND）")
        return width to height
    }

    private fun ByteArray.containsIend(): Boolean {
        if (size < 12) return false
        var i = 8
        while (i + 8 <= size) {
            val length = readIntBigEndian(this, i)
            if (length < 0 || length > size - i - 12) return false
            val tagStart = i + 4
            if (this[tagStart] == 'I'.code.toByte() && this[tagStart + 1] == 'E'.code.toByte() &&
                this[tagStart + 2] == 'N'.code.toByte() && this[tagStart + 3] == 'D'.code.toByte()
            ) {
                return true
            }
            i += 12 + length
        }
        return false
    }

    private fun readIntBigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val FILE_NAME = "server-icon.png"
        const val ICON_SIZE = 64
        const val MAX_ICON_BYTES = 512 * 1024
        private const val MIN_PNG_LENGTH = 8 + 4 + 4 + 4 + 4 + 4
        private val PNG_SIGNATURE = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
    }
}
