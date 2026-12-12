package com.par9uet.jm.reader

/** 固定设备能力和动态预取设置分开计算。可见请求预留至少一个高速设备网络槽位。 */
internal class ReaderConcurrencyPolicy(lowRamDevice: Boolean, val memoryClassMb: Int) {
    val decodeSlots = if (lowRamDevice || memoryClassMb < 384) 1 else 2
    val networkSlots = if (decodeSlots > 1 && memoryClassMb >= 512) 3 else decodeSlots

    fun backgroundSlots(prefetchCount: Int): Int =
        if (networkSlots == 3 && prefetchCount >= 5) 2 else 1
}
