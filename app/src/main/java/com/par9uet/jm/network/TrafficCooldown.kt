package com.par9uet.jm.network

import android.content.Context

internal interface CooldownStore {
    var deadlineMillis: Long
}

internal fun installTrafficCooldowns(context: Context) {
    // Read lazily on the first HTTP worker. Persist only the two expiry times, never URLs or account data.
    val preferences by lazy { context.getSharedPreferences("traffic_cooldowns", Context.MODE_PRIVATE) }
    fun store(key: String) = object : CooldownStore {
        override var deadlineMillis: Long
            get() = preferences.getLong(key, 0)
            set(value) {
                // A force-stop immediately after a rate limit must not discard the deadline.
                preferences.edit().putLong(key, value).commit()
            }
    }
    apiTraffic.installStore(store("api"))
    imageTraffic.installStore(store("images"))
}
