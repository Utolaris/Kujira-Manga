package com.par9uet.jm.database.converter

import com.par9uet.jm.database.model.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ListStringToStringConverterTest {
    @Test fun `Room reads historical lists and download states without a running DI container`() {
        val converter = ListStringToStringConverter()
        val names = listOf("a,b", "匿名", "引号\"")
        assertEquals(names, converter.toList(converter.fromList(names)))
        assertEquals(listOf("old"), converter.toList("['old']"))
        assertEquals(emptyList<String>(), converter.toList("null"))
        assertEquals(DownloadStatus.COMPLETE, converter.toDownloadStatus("complete"))
        assertEquals("pending", converter.fromDownloadStatus(DownloadStatus.PENDING))
    }
}
