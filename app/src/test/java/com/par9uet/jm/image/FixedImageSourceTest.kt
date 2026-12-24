package com.par9uet.jm.image

import com.par9uet.jm.coil.CoverImageHostResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FixedImageSourceTest {
    @Test fun upstreamImageHostCatalogIsAccepted() {
        for (host in listOf(
            "cdn-msp2.jmdanjonproxy.vip",
            "cdn-msp12.jmdanjonproxy.xyz",
            "tencent.jmdanjonproxy.xyz",
            "cdn-msp3.jmapiproxy1.cc",
        )) {
            org.junit.Assert.assertTrue(host, isJmImageHost(host))
        }
    }

    @Test fun readerAndCoversStayOnOneSourceUntilManualChange() = runTest {
        val selected = MutableStateFlow("https://selected.test/")
        val route = FixedImageSource(selected, backgroundScope)
        val covers = CoverImageHostResolver(route)
        val path = "/media/photos/12/01.webp?token=a%2Fb"
        val original = "https://cdn-msp3.jmapiproxy2.cc$path"
        val expected = "https://selected.test$path"
        route.recordLatencySample(expected, 300)
        route.recordLatencySample(original, 1)
        assertEquals(300L, route.latencyMillis)
        route.onNetworkChanged()
        assertEquals(expected, route.pageUrl(original))
        assertEquals(expected, covers.articleUrl(original, null))
        assertEquals("https://selected.test/media/albums/12_3x4.jpg", covers.coverUrl(12))

        val generation = route.networkGeneration.value
        selected.value = "next.test"
        yield()
        assertEquals(generation + 1, route.networkGeneration.value)
        assertNull(route.latencyMillis)
        assertEquals("https://next.test$path", route.pageUrl(original))
        assertEquals("https://next.test/media/albums/12_3x4.jpg", covers.coverUrl(12))
        val external = "https://external.test$path"
        assertEquals(external, route.pageUrl(external))
        assertEquals("file:///local.jpg", route.pageUrl("file:///local.jpg"))
    }
}
