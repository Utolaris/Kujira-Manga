package com.par9uet.jm.core

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.MainThread

/**
 * 应用内统一触觉反馈。ViewModel 也可直接调用（Application 启动时 install）。
 * 统一遵循系统「触摸震动 / 触觉反馈」开关，系统关闭时直接 no-op。
 */
object AppHaptics {
    @Volatile
    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }

    private fun vibratorOrNull(): Vibrator? {
        val context = appContext ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(VibratorManager::class.java)
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun isSystemHapticEnabled(context: Context): Boolean {
        return runCatching {
            @Suppress("DEPRECATION")
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1,
            ) != 0
        }.getOrDefault(true)
    }

    private fun canVibrate(): Boolean {
        val context = appContext ?: return false
        if (!isSystemHapticEnabled(context)) return false
        val vibrator = vibratorOrNull() ?: return false
        return vibrator.hasVibrator()
    }

    /** 轻脆刻度触感：页码快调、离散滑块、取消收藏等。Android 10+ 优先走硬件 EFFECT_TICK。 */
    @MainThread
    fun tick() {
        if (!canVibrate()) return
        val vibrator = vibratorOrNull() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(12L, 48))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(12L)
        }
    }

    /** 收藏成功：短促双拍确认震动。 */
    @MainThread
    fun success() {
        if (!canVibrate()) return
        val vibrator = vibratorOrNull() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(
                VibrationEffect.createWaveform(
                    longArrayOf(0L, 18L, 28L, 22L),
                    intArrayOf(0, 90, 0, 160),
                    -1,
                ),
            )
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(40L)
        }
    }

    /** 删除漫画：由轻到重的多层次震动。 */
    @MainThread
    fun deleteMulti() {
        if (!canVibrate()) return
        val vibrator = vibratorOrNull() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(
                VibrationEffect.createWaveform(
                    longArrayOf(0L, 16L, 28L, 24L, 40L, 36L),
                    intArrayOf(0, 70, 0, 140, 0, 220),
                    -1,
                ),
            )
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(longArrayOf(0L, 16L, 28L, 24L, 40L, 36L), -1)
        }
    }
}

/** 轻脆刻度反馈：底栏点击/拖拽过刻度、多选条目勾选、筛选芯片点选。 */
fun View.performTickHaptic() {
    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
}

/** 顶部下拉菜单轻点反馈（替代过重的 LongPress）。 */
fun View.performMenuOpenHaptic() {
    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
}

/** 开关切换反馈：Android 14+ 区分开/关语义，低版本回退 CLOCK_TICK。 */
fun View.performToggleHaptic(checked: Boolean) {
    val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        if (checked) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
    } else {
        HapticFeedbackConstants.CLOCK_TICK
    }
    performHapticFeedback(constant)
}

/** 长按进入多选编辑等重触感反馈。 */
fun View.performLongPressHaptic() {
    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
}
