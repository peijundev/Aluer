package com.aluer.desktop.ui

/** 判定 EULA 滚动容器是否已到达底部（容忍末尾最后一行的少量像素误差）。 */
fun isEulaScrolledToBottom(scrollValue: Int, maxValue: Int): Boolean {
    // Compose ScrollState 测量前 maxValue 为 Int.MAX_VALUE，此时不能误判为已读到底部。
    if (maxValue == Int.MAX_VALUE) return false
    if (maxValue <= 0) return true
    return scrollValue >= maxValue - 4
}

/** 只有协议文本非空且已阅读至底部时，才允许勾选并同意 EULA。 */
fun canAcceptEula(text: String, reachedBottom: Boolean): Boolean = text.isNotBlank() && reachedBottom
