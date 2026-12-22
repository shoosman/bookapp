import kotlin.test.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioTest {
    @Test fun loadNativeModuleAndProbeWavOnMac() {
        if (!System.getProperty("os.name").startsWith("Mac")) return
        val wav = File.createTempFile("chtets-", ".wav")
        try {
            val pcm = ByteBuffer.allocate(16044).order(ByteOrder.LITTLE_ENDIAN)
            pcm.put("RIFF".toByteArray()).putInt(16036).put("WAVEfmt ".toByteArray()).putInt(16)
            pcm.putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            pcm.put("data".toByteArray()).putInt(16000)
            wav.writeBytes(pcm.array())
            assertEquals(1000L, audio.durationMs(wav.absolutePath))
            assertEquals(-1L, audio.positionMs())
        } finally { wav.delete() }
    }
}
