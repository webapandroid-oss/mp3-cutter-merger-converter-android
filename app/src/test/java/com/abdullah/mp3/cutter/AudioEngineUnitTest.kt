package com.abdullah.mp3.cutter

import com.abdullah.mp3.cutter.audio.Mp3FrameEngine
import com.abdullah.mp3.cutter.model.Mp3BitrateMode
import com.abdullah.mp3.cutter.model.Mp3EncodingSpecs
import com.abdullah.mp3.cutter.model.OutputFormat
import com.abdullah.mp3.cutter.model.RecordedSplitSegment
import com.abdullah.mp3.cutter.model.SampleRateOption
import com.abdullah.mp3.cutter.model.SplitMode
import com.abdullah.mp3.cutter.model.VbrQualityOption
import com.abdullah.mp3.cutter.model.computeKeptRangesAfterCuts
import com.abdullah.mp3.cutter.model.computeSplitRanges
import com.abdullah.mp3.cutter.model.formatMinSecWords
import com.abdullah.mp3.cutter.model.mergeCutSegments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class AudioEngineUnitTest {

    /**
     * Synthesizes a valid MPEG-1 Layer III 128 kbps 44100 Hz stereo frame (417 bytes, ~26.12 ms).
     */
    private fun buildValidMp3Frame(): ByteArray {
        val frameSize = 417 // ((144 * 128000) / 44100) + 0 = 417
        val frame = ByteArray(frameSize)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte() // MPEG-1, Layer III, no CRC
        frame[2] = 0x90.toByte() // 128 kbps (index 9), 44100 Hz (index 0), padding 0
        frame[3] = 0x00.toByte() // Stereo
        return frame
    }

    @Test
    fun `parseFrameHeader parses MPEG1 Layer3 128kbps 44100Hz`() {
        val frame = buildValidMp3Frame()
        val header = Mp3FrameEngine.parseFrameHeader(frame, 0)
        assertNotNull(header)
        assertEquals(128_000, header!!.bitrateBps)
        assertEquals(44_100, header.sampleRate)
        assertEquals(2, header.channelCount)
        assertEquals(417, header.frameSize)
    }

    @Test
    fun `cutMp3Lossless, cutOutMp3Lossless, and mergeMp3Lossless produce valid frame stream`() {
        val tempDir = createTempDirectory(prefix = "mp3_test").toFile()
        try {
            val frame = buildValidMp3Frame()
            val srcFile = File(tempDir, "source.mp3")
            // 100 frames (~2612 ms)
            srcFile.outputStream().use { out ->
                repeat(100) { out.write(frame) }
            }

            val meta = Mp3FrameEngine.inspectMp3(srcFile)
            assertNotNull(meta)
            assertEquals(100, meta!!.frameCount)

            val cutFile = File(tempDir, "cut.mp3")
            val cutMs = Mp3FrameEngine.cutMp3Lossless(srcFile, cutFile, 500L, 1500L) {}
            val cutMeta = Mp3FrameEngine.inspectMp3(cutFile)
            assertNotNull(cutMeta)
            assertTrue(cutMeta!!.frameCount in 35..42)
            assertTrue(cutMs in 900L..1150L)

            val cleanFile = File(tempDir, "clean.mp3")
            val cleanMs = Mp3FrameEngine.cutOutMp3Lossless(
                inputFile = srcFile,
                outputFile = cleanFile,
                keepRangesMs = listOf(0L to 800L, 1600L to 2612L)
            ) {}
            val cleanMeta = Mp3FrameEngine.inspectMp3(cleanFile)
            assertNotNull(cleanMeta)
            assertTrue(cleanMeta!!.frameCount in 64..74)
            assertTrue(cleanMs in 1600L..1950L)

            val mergedFile = File(tempDir, "merged.mp3")
            Mp3FrameEngine.mergeMp3Lossless(listOf(cutFile, cutFile), mergedFile) {}
            val mergedMeta = Mp3FrameEngine.inspectMp3(mergedFile)
            assertNotNull(mergedMeta)
            assertEquals(cutMeta.frameCount * 2, mergedMeta!!.frameCount)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `mergeCutSegments and computeKeptRangesAfterCuts remove unwanted ranges cleanly`() {
        val cuts = listOf(
            RecordedSplitSegment(25_000L, 32_000L),
            RecordedSplitSegment(31_900L, 40_000L),
            RecordedSplitSegment(80_000L, 90_000L)
        )
        val merged = mergeCutSegments(cuts, durationMs = 120_000L)
        assertEquals(
            listOf(RecordedSplitSegment(25_000L, 40_000L), RecordedSplitSegment(80_000L, 90_000L)),
            merged
        )
        assertEquals(
            listOf(0L to 25_000L, 40_000L to 80_000L, 90_000L to 120_000L),
            computeKeptRangesAfterCuts(120_000L, cuts)
        )
        // Cutting start & end leaves middle cleanly
        assertEquals(
            listOf(10_000L to 100_000L),
            computeKeptRangesAfterCuts(
                120_000L,
                listOf(RecordedSplitSegment(0L, 10_000L), RecordedSplitSegment(100_000L, 120_000L))
            )
        )
    }

    @Test
    fun `splitter computeRanges divides equal parts and custom markers accurately`() {
        assertEquals(
            listOf(0L to 30_000L, 30_000L to 60_000L, 60_000L to 90_000L),
            computeSplitRanges(90_000L, SplitMode.EQUAL_PARTS, equalParts = 3, fixedIntervalSec = 30, customMarkersMs = emptyList())
        )

        assertEquals(
            listOf(0L to 40_000L, 40_000L to 80_000L, 80_000L to 90_000L),
            computeSplitRanges(90_000L, SplitMode.FIXED_INTERVAL, equalParts = 3, fixedIntervalSec = 40, customMarkersMs = emptyList())
        )

        assertEquals(
            listOf(0L to 20_000L, 20_000L to 65_000L, 65_000L to 90_000L),
            computeSplitRanges(90_000L, SplitMode.CUSTOM_MARKERS, equalParts = 3, fixedIntervalSec = 30, customMarkersMs = listOf(20_000L, 65_000L))
        )
    }

    @Test
    fun `formatMinSecWords produces clear human-readable durations`() {
        assertEquals("0 min 0 sec", formatMinSecWords(0L))
        assertEquals("1 min 25 sec", formatMinSecWords(85_000L))
        assertEquals("1 hr 2 min 5 sec", formatMinSecWords(3_725_000L))
    }

    @Test
    fun `mp3 encoding specs cover CBR ABR VBR and all MPEG sample rates`() {
        assertEquals(listOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320), Mp3EncodingSpecs.validCbrBitratesForSampleRate(44_100))
        assertEquals(listOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160), Mp3EncodingSpecs.validCbrBitratesForSampleRate(22_050))
        assertEquals(16..320, Mp3EncodingSpecs.validAbrRangeForSampleRate(0))
        assertEquals(3, Mp3BitrateMode.entries.size)
        assertEquals(10, VbrQualityOption.entries.size)
        assertTrue(SampleRateOption.entries.any { it.hz == 8_000 })
        assertTrue(SampleRateOption.entries.any { it.hz == 22_050 })
        assertTrue(SampleRateOption.entries.any { it.hz == 48_000 })
    }

    @Test
    fun `converterTargets include m4b m4c m4d amrnb amrwb flac ogg opus wma and valid bitrate specs`() {
        val targets = OutputFormat.converterTargets()
        val expected = listOf(
            OutputFormat.MP3,
            OutputFormat.M4A_AAC,
            OutputFormat.M4B_AAC,
            OutputFormat.M4C_AAC,
            OutputFormat.M4D_AAC,
            OutputFormat.FLAC,
            OutputFormat.OGG_VORBIS,
            OutputFormat.OGG_OPUS,
            OutputFormat.OPUS,
            OutputFormat.WMA,
            OutputFormat.AMRNB,
            OutputFormat.AMRWB,
            OutputFormat.WAV_PCM,
            OutputFormat.AC3,
            OutputFormat.EAC3,
            OutputFormat.MP2,
            OutputFormat.ALAC,
            OutputFormat.AIFF,
            OutputFormat.WAVPACK,
            OutputFormat.TTA,
            OutputFormat.MKA,
            OutputFormat.WEBM
        )
        expected.forEach { fmt ->
            assertTrue("Missing converter target $fmt", fmt in targets)
            if (fmt.supportsBitrate) {
                assertTrue(
                    "Default bitrate ${fmt.defaultBitrateKbps} out of range for $fmt",
                    fmt.defaultBitrateKbps in fmt.bitrateRangeKbps
                )
            }
        }
        val inputExts = Mp3EncodingSpecs.supportedInputExtensions
        listOf("M4B", "M4C", "M4D", "AMRNB", "AMRWB", "FLAC", "OGG", "OPUS", "WMA").forEach { ext ->
            assertTrue("Missing input extension $ext", ext in inputExts)
        }
    }
}
