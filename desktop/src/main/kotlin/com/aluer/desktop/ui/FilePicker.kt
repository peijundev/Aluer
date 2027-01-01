package com.aluer.desktop.ui

import java.awt.KeyboardFocusManager
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/** 桌面端本地文件/目录选择器：调用文件管理器弹窗而不是要求手工输入路径。 */
object LocalFilePicker {
    fun chooseFile(
        title: String = "选择文件",
        extensions: List<String> = emptyList(),
        description: String = "文件",
        initialPath: String = "",
    ): String? = choose(
        title = title,
        directory = false,
        extensions = extensions,
        description = description,
        initialPath = initialPath,
    )

    fun chooseDirectory(
        title: String = "选择目录",
        initialPath: String = "",
    ): String? = choose(
        title = title,
        directory = true,
        extensions = emptyList(),
        description = "目录",
        initialPath = initialPath,
    )

    private fun choose(
        title: String,
        directory: Boolean,
        extensions: List<String>,
        description: String,
        initialPath: String,
    ): String? {
        val chooser = JFileChooser()
        chooser.dialogTitle = title
        chooser.fileSelectionMode = if (directory) JFileChooser.DIRECTORIES_ONLY else JFileChooser.FILES_ONLY
        chooser.isMultiSelectionEnabled = false

        val normalizedExtensions = extensions
            .map { it.trim().removePrefix(".").lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (!directory && normalizedExtensions.isNotEmpty()) {
            val label = normalizedExtensions.joinToString(" / ") { ".$it" }
            chooser.isAcceptAllFileFilterUsed = false
            chooser.fileFilter = FileNameExtensionFilter("$description（$label）", *normalizedExtensions.toTypedArray())
        }

        val initial = initialPath.trim()
        if (initial.isNotEmpty()) {
            val path = runCatching { Path.of(initial).toAbsolutePath().normalize() }.getOrNull()
            if (path != null) {
                if (Files.isDirectory(path)) {
                    chooser.currentDirectory = path.toFile()
                } else {
                    path.parent?.let { chooser.currentDirectory = it.toFile() }
                    runCatching { chooser.selectedFile = File(path.toString()) }
                }
            }
        }

        val parent = runCatching {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        }.getOrNull()
        val result = chooser.showOpenDialog(parent)
        if (result != JFileChooser.APPROVE_OPTION) return null
        return chooser.selectedFile?.absolutePath
    }
}
