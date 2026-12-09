package com.par9uet.jm.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 引用计数的玻璃背景采样冻结租约。
 * 任意弹窗完全遮挡或转场飞行期间持有租约，暂停重录共享 RenderNode（保留上一帧有效模糊），
 * 所有租约释放后若有积压失效再一次性补录。
 * 设计参考 Hyper-PiliPlus `NativeNavigationOcclusion`。
 */
internal class GlassBackdropFreezeLeaseRegistry(
    private val onFreezeChanged: (Boolean) -> Unit = {},
) {
    private val owners = CopyOnWriteArraySet<Any>()

    val isFrozen: Boolean get() = owners.isNotEmpty()

    fun acquire(): () -> Unit {
        val owner = Any()
        val becameFrozen = synchronized(owners) {
            val wasEmpty = owners.isEmpty()
            owners.add(owner)
            wasEmpty
        }
        if (becameFrozen) onFreezeChanged(true)
        return {
            val becameActive = synchronized(owners) {
                owners.remove(owner) && owners.isEmpty()
            }
            if (becameActive) onFreezeChanged(false)
        }
    }
}

internal val LocalGlassBackdropFreeze =
    staticCompositionLocalOf<GlassBackdropFreezeLeaseRegistry?> { null }

/** 当 [active] 为 true 时持有当前 GlassCaptureHost 的背景冻结租约，离开组合或变为 false 自动释放。 */
@Composable
internal fun GlassBackdropFreezeEffect(active: Boolean) {
    val registry = LocalGlassBackdropFreeze.current ?: return
    DisposableEffect(registry, active) {
        if (!active) return@DisposableEffect onDispose {}
        val release = registry.acquire()
        onDispose { release() }
    }
}
