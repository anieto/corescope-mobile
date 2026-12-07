package org.nodescope.android

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.nodescope.android.core.model.SourceDocument
import org.nodescope.android.core.network.protocolJson
import org.nodescope.android.core.network.decodeSourceRegistryV2
import org.nodescope.android.core.storage.iconCandidates
import org.nodescope.android.core.storage.animationFrameCount
import org.nodescope.android.core.storage.sourceIconPath

class SourceIconsTest {
    @Test fun optionalVariantsFailIndependentlyAndUseTheSelectedTheme() {
        val source = decodeSourceRegistryV2("""{"version":2,"sources":[{"id":"test","name":"Test","host":"test.example","subtitle":"","icon":"icons/legacy.png","iconVariants":{"light":"icons/light.png","dark":17},"iconAnimation":{"light":{"webp":"icons/light.webp?query","gif":"icons/light.gif"},"dark":{"webp":"icons/dark.webp","gif":true}}}]}""").sources.single()
        assertEquals(listOf("icons/light.gif", "icons/light.png", "icons/legacy.png"), source.iconCandidates(false, true))
        assertEquals(listOf("icons/dark.webp", "icons/legacy.png"), source.iconCandidates(true, true))
        assertEquals(listOf("icons/light.png", "icons/legacy.png"), source.iconCandidates(false, false))
        assertNull(sourceIconPath("icons/logo%2e.gif", "gif"))
        assertNull(sourceIconPath("icons/logo.gif", "webp"))
    }

    @Test fun animatedAssetsAreBoundedAndTheBundledCopiesMatch() {
        val registry = File("../../CommunitySources")
        val source = decodeSourceRegistryV2(File(registry, "sources-v2.json").readText()).sources.first { it.id == "meshtexas" }
        for (dark in listOf(false, true)) {
            val paths = source.iconCandidates(dark, true)
            assertEquals(listOf("webp", "gif", "png", "png"), paths.map { it.substringAfterLast('.') })
            for (path in paths.dropLast(1)) {
                val bytes = File(registry, path).readBytes()
                assertArrayEquals(bytes, File("../../shared/analyzer-sources", path).readBytes())
                val format = path.substringAfterLast('.')
                if (format != "png") {
                    assertTrue((animationFrameCount(bytes, format) ?: 0) in 2..120)
                    assertNull(animationFrameCount(bytes.copyOf(20), format))
                    assertNull(animationFrameCount(bytes.copyOf(512 * 1024 + 1), format))
                }
            }
        }
    }

    @Test fun animationPreflightRejectsMoreThan120Frames() {
        // Frame counter only needs the container structure. The native decoder validates pixels.
        val gifHeader = "GIF89a".toByteArray() + ByteArray(7)
        val gifFrame = byteArrayOf(0x2C) + ByteArray(9) + byteArrayOf(2, 0)
        val gif = (0 until 121).fold(gifHeader) { data, _ -> data + gifFrame } + byteArrayOf(0x3B)
        assertNull(animationFrameCount(gif, "gif"))
        val webpHeader = "RIFF".toByteArray() + ByteArray(4) + "WEBP".toByteArray()
        val webpFrame = "ANMF".toByteArray() + ByteArray(4)
        val webp = (0 until 121).fold(webpHeader) { data, _ -> data + webpFrame }
        assertNull(animationFrameCount(webp, "webp"))
    }

    @Test fun onlyRegistryIconPathsAreAccepted() {
        assertEquals("icons/meshtexas.png", sourceIconPath("icons/meshtexas.png"))
        assertEquals("icons/gulf-coast-mesh.png", sourceIconPath(" icons/gulf-coast-mesh.png "))
        listOf(null, "", "https://example.org/logo.png", "//example.org/a.png", "icons/../secret.png", "icons/a/b.png",
            "icons/Logo.png", "icons/logo.svg", "logo.png").forEach { assertNull(it, sourceIconPath(it)) }
    }

    @Test fun everyRegistryIconExistsAndIsAPng() {
        val folder = File("../../CommunitySources")
        val document = protocolJson.decodeFromString<SourceDocument>(File(folder, "us-sources.json").readText())
        assertTrue(document.sources.isNotEmpty())
        document.sources.forEach { source ->
            val path = assertNotNull(source.id, sourceIconPath(source.icon))
            val bytes = File(folder, path!!).readBytes()
            assertArrayEquals(source.id, byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), bytes.copyOf(4))
        }
    }

    @Test fun bundledRegistryMatchesIosAndShipsItsIcons() {
        for (name in listOf("us-sources.json", "sources-v2.json")) {
            val android = File("src/main/assets/$name")
            val ios = File("../../CoreScopeViewer/Resources/$name")
            assertEquals(protocolJson.parseToJsonElement(ios.readText()), protocolJson.parseToJsonElement(android.readText()))
            protocolJson.decodeFromString<SourceDocument>(android.readText()).sources.forEach { source ->
                val path = sourceIconPath(source.icon) ?: return@forEach
                assertArrayEquals(source.id, File("../../CommunitySources", path).readBytes(), File("src/main/assets", path).readBytes())
            }
        }
    }

    @Test fun airportTableMatchesIos() {
        assertArrayEquals(File("../../CoreScopeViewer/Resources/iata-airports.csv").readBytes(),
            File("src/main/assets/iata-airports.csv").readBytes())
    }

    private fun assertNotNull(message: String, value: String?) = value.also { assertTrue(message, it != null) }
}
