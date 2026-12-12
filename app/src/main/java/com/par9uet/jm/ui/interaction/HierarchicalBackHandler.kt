package com.par9uet.jm.ui.interaction

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import kotlinx.coroutines.CancellationException

/**
 * 清单全局关闭预测性返回。AndroidX 仍会派发普通返回，事件流正常结束后执行 [onBack]。
 * 收到合成的手势进度时仅消费事件，取消时保留当前页面或弹层状态。
 */
@Composable
fun HierarchicalBackHandler(
    enabled: Boolean = true,
    onBack: () -> Unit,
) {
    PredictiveBackHandler(enabled = enabled) { progress ->
        try {
            progress.collect { /* 页面保持完整，不跟随系统缩放淡出 */ }
            onBack()
        } catch (_: CancellationException) {
            // 手势取消：页内状态不变
        }
    }
}
