package com.wangzan101.mika.voice.ondevice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 只测按 role 拼配置这一段(纯 Kotlin 数据类,不加载原生库)。 */
class SherpaOnnxBackendTest {

    private val catalog = VoicePackCatalog.parse(
        File("src/main/assets/voice-models/catalog.json").readText(),
    ) { _, _ -> true }

    private fun installed(id: String) = InstalledVoicePack(catalog.entry(id)!!, File("/packs/$id/1"))

    @Test
    fun everyBundledPackIsSupported() {
        val backend = SherpaOnnxBackend()
        catalog.packs.forEach {
            assertEquals(it.id, SherpaOnnxBackend.ID, it.backend)
            // kws 家族由 OnDeviceKws 唤醒词引擎负责,不在离线识别后端的 FAMILIES 里。
            if (it.family == OnDeviceKws.FAMILY) return@forEach
            assertTrue(it.id, backend.supports(it.family))
        }
        assertFalse(backend.supports("paraformer"))
    }

    @Test
    fun senseVoiceMapsModelAndTokensByRole() {
        val m = SherpaOnnxBackend.modelConfig(installed("sensevoice-small-int8"), EngineOptions(3))
        // pack.file 用 File.path 拼路径,Windows 分隔符是「\」;按 File 语义比较,与平台无关。
        assertEquals(File("/packs/sensevoice-small-int8/1/model.int8.onnx").path, m.senseVoice.model)
        assertEquals("", m.senseVoice.language)
        assertEquals(File("/packs/sensevoice-small-int8/1/tokens.txt").path, m.tokens)
        assertEquals(3, m.numThreads)
        assertEquals("", m.whisper.encoder)
    }

    @Test
    fun whisperMapsEncoderDecoderAndAutoLanguage() {
        val m = SherpaOnnxBackend.modelConfig(installed("whisper-base-int8"), EngineOptions(2))
        assertEquals(File("/packs/whisper-base-int8/1/base-encoder.int8.onnx").path, m.whisper.encoder)
        assertEquals(File("/packs/whisper-base-int8/1/base-decoder.int8.onnx").path, m.whisper.decoder)
        assertEquals("", m.whisper.language)
        assertEquals("transcribe", m.whisper.task)
        assertEquals(File("/packs/whisper-base-int8/1/base-tokens.txt").path, m.tokens)
    }

    @Test
    fun dolphinMapsModel() {
        val m = SherpaOnnxBackend.modelConfig(installed("dolphin-base-ctc-int8"), EngineOptions(4))
        assertEquals(File("/packs/dolphin-base-ctc-int8/1/model.int8.onnx").path, m.dolphin.model)
        assertEquals(File("/packs/dolphin-base-ctc-int8/1/tokens.txt").path, m.tokens)
        assertEquals("", m.senseVoice.model)
    }

    @Test
    fun unknownFamilyIsUnsupported() {
        val p = installed("dolphin-base-ctc-int8")
        try {
            SherpaOnnxBackend.modelConfig(p.copy(entry = p.entry.copy(family = "paraformer")), EngineOptions(1))
            fail()
        } catch (e: OnDeviceSttException) {
            assertEquals(OnDeviceSttException.Kind.Unsupported, e.kind)
        }
    }

    @Test
    fun pcmToFloatScalesBy32768() {
        val f = SherpaOnnxBackend.toFloat(shortArrayOf(0, 16384, Short.MIN_VALUE, Short.MAX_VALUE))
        assertEquals(0f, f[0])
        assertEquals(0.5f, f[1])
        assertEquals(-1f, f[2])
        assertEquals(32767f / 32768f, f[3])
    }
}
