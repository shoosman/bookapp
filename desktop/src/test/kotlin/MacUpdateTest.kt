import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.*

class MacUpdateTest {
    private val hash = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val release = MacRelease("1.0.10", 3, hash)
    private fun metadata() = """{"tag_name":"macos","draft":false,"assets":[
        {"name":"Chtets-1.0.9-arm64.dmg","state":"uploaded","size":3,"digest":"$hash"},
        {"name":"Chtets-1.0.10-arm64.dmg","state":"uploaded","size":3,"digest":"$hash"},
        {"name":"Chtets-2.0.1.apk","state":"uploaded"},
        {"name":"Chtets-2.0.1-x86_64.dmg","state":"uploaded"},
        {"name":"Chtets-2.1.1-arm64.dmg","state":"starter"}
    ]}"""

    @Test fun onlyNewerMacVersions() {
        assertEquals(release, MacUpdate.latest(metadata(), "1.0.9"))
        assertNull(MacUpdate.latest(metadata(), "1.0.10"))
        assertNull(MacUpdate.latest(metadata(), "1.1.0"))
        assertFails { MacUpdate.latest(metadata().replace(hash, "bad"), "1.0.0") }
        assertFails { MacUpdate.latest(metadata().replace("macos", "latest"), "1.0.0") }
    }

    @Test fun verifyBytesBeforeOpeningImage() {
        val dst = File.createTempFile("update", ".test")
        try {
            fun save(text: String) = MacUpdate.save(text.byteInputStream(), dst, release) {}
            save("abc")
            assertEquals("abc", dst.readText())
            for (bad in listOf("aba", "ab", "abcd")) assertFails { save(bad) }
        } finally { dst.delete() }
    }

    @Test fun installAndRestart() {
        val dmg = System.getenv("CHTETS_TEST_IMAGE") ?: return
        val root = Files.createTempDirectory("Mac test ").toFile()
        val old = File(root, "Чтец.app").apply { mkdir() }
        val marker = File(old, "old").apply { writeText("original") }
        val next = File(root, "Chtets.app")
        try {
            MacUpdate.stage(File(dmg), next, System.getenv("CHTETS_MAC_VERSION"))
            val failure = assertFails {
                MacUpdate.replace(old, next) { error("Launch failed") }
            }
            assertTrue(failure.message.orEmpty().contains("Launch failed"))
            assertEquals("original", marker.readText())
            val child = MacUpdate.replace(old, next)
            try {
                assertTrue(child.isAlive)
                assertTrue(File(next, "old").exists())
            } finally {
                child.destroy()
                if (!child.waitFor(5, TimeUnit.SECONDS)) child.destroyForcibly().waitFor()
            }
        } finally { MacUpdate.clean(root) }
    }

    @Test fun publishedChannel() {
        val version = System.getenv("CHTETS_TEST_CHANNEL") ?: return
        val latest = assertNotNull(MacUpdate.checkNow("1.0.3"))
        assertEquals(version, latest.version)
        assertNull(MacUpdate.checkNow(version))
        val image = File.createTempFile("channel", ".dmg")
        try {
            MacUpdate.download(latest, image) {}
            assertEquals(latest.size, image.length())
        } finally { image.delete() }
    }
}
