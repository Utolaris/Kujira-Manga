package com.par9uet.jm.database.converter

import androidx.room.TypeConverter
import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import com.google.gson.reflect.TypeToken
import com.par9uet.jm.database.model.DownloadStatus

class ListStringToStringConverter {
    private val gson = GsonBuilder().setStrictness(Strictness.LENIENT).serializeNulls().create()
    private val listType = object : TypeToken<List<String>>() {}.type

    @TypeConverter
    fun fromList(list: List<String>): String {
        return gson.toJson(list)
    }

    @TypeConverter
    fun toList(value: String): List<String> {
        return gson.fromJson(value, listType) ?: emptyList()
    }

    @TypeConverter
    fun fromDownloadStatus(status: DownloadStatus): String = status.persistedValue

    @TypeConverter
    fun toDownloadStatus(value: String): DownloadStatus = DownloadStatus.fromPersistedValue(value)
}
