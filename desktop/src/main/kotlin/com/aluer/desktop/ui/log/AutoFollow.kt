package com.aluer.desktop.ui.log

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate

/**
 * 日志列表的节流自动跟随。
 *
 * WHY：日志按批到达（约 120ms 一次）。若每次条目数变化都立即 `scrollToItem`，
 * LazyColumn 会持续重排造成卡顿；这里用 `snapshotFlow` + `conflate` 合并更新，
 * 并在两次滚动之间加入节流间隔，只在当前不在末尾时滚动。
 *
 * @param itemCount 列表条目数
 * @param lastItemKey 末尾条目标识（变化才代表有新内容）
 * @param autoFollow 是否跟随最新
 * @param throttleMillis 两次自动滚动之间的最小间隔
 */
@Composable
fun AutoFollowEffect(
    listState: LazyListState,
    itemCount: Int,
    lastItemKey: Any?,
    autoFollow: Boolean,
    throttleMillis: Long = 150L,
) {
    val countState = rememberUpdatedState(itemCount)
    val keyState = rememberUpdatedState(lastItemKey)
    LaunchedEffect(listState, autoFollow) {
        if (!autoFollow) return@LaunchedEffect
        snapshotFlow { keyState.value to countState.value }
            .conflate()
            .collect { (key, count) ->
                if (key == null || count <= 0) return@collect
                val target = count - 1
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                if (lastVisible != target) {
                    listState.scrollToItem(target)
                }
                delay(throttleMillis)
            }
    }
}
