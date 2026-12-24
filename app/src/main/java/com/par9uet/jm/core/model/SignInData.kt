package com.par9uet.jm.core.model

data class SignInData(
    val dailyId: Int,
    val threeDaysCoin: Int,
    val threeDaysExp: Int,
    val sevenDaysCoin: Int,
    val sevenDaysExp: Int,
    val eventName: String,
    val currentProgress: String,
    val dateMap: Map<Int, SignInDataDateMapValue>
) {
    fun signedOn(day: Int): Boolean = dateMap[day]?.isSign == true

    fun longestStreak(): Int {
        var longest = 0
        var current = 0
        for (day in 1..31) {
            current = if (signedOn(day)) current + 1 else 0
            longest = maxOf(longest, current)
        }
        return longest
    }

    data class SignInDataDateMapValue(
        val isSign: Boolean,
        val hasExtraBonus: Boolean,
    )
}