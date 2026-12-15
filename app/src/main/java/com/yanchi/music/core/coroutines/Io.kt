package com.yanchi.music.core.coroutines

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 全应用唯一的 IO 线程入口。
 *
 * B9 收口口径：除了这里和 [com.yanchi.music.data.source.HttpSource] 的等价实现，
 * 代码里不再出现裸的 `withContext(Dispatchers.IO)`。
 */
suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
