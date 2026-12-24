package com.par9uet.jm.storage

/** Distinguishes “no value” from “value exists but cannot be read right now”. */
sealed class StorageReadResult<out T> {
    data class Success<T>(val value: T) : StorageReadResult<T>()
    data object Missing : StorageReadResult<Nothing>()
    data object TemporaryUnavailable : StorageReadResult<Nothing>()
    data object Corrupted : StorageReadResult<Nothing>()
}

sealed class StorageWriteResult {
    data object Success : StorageWriteResult()
    data object TemporaryUnavailable : StorageWriteResult()
}
