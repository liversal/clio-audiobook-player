package de.clio.core.scanner

import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.clio.core.documentfile.FileBasedDocumentFile
import de.clio.core.scanner.matroska.MatroskaMetaDataExtractor
import de.clio.core.scanner.mp4.ChapterTrackProcessor
import de.clio.core.scanner.mp4.Mp4BoxParser
import de.clio.core.scanner.mp4.Mp4ChapterExtractor
import de.clio.core.scanner.mp4.visitor.ChapVisitor
import de.clio.core.scanner.mp4.visitor.ChplVisitor
import de.clio.core.scanner.mp4.visitor.MdhdVisitor
import de.clio.core.scanner.mp4.visitor.StcoVisitor
import de.clio.core.scanner.mp4.visitor.StscVisitor
import de.clio.core.scanner.mp4.visitor.SttsVisitor
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(AndroidJUnit4::class)
internal class AudioDurationCalculatorTest {

  @Rule
  @JvmField
  val tempFolder = TemporaryFolder()

  private val calculator = AudioDurationCalculator(
    context = ApplicationProvider.getApplicationContext(),
  )

  private val analyzer = MediaAnalyzer(
    context = ApplicationProvider.getApplicationContext(),
    mp4ChapterExtractor = Mp4ChapterExtractor(
      context = ApplicationProvider.getApplicationContext(),
      boxParser = Mp4BoxParser(
        stscVisitor = StscVisitor(),
        mdhdVisitor = MdhdVisitor(),
        sttsVisitor = SttsVisitor(),
        stcoVisitor = StcoVisitor(),
        chplVisitor = ChplVisitor(),
        chapVisitor = ChapVisitor(),
      ),
      chapterTrackProcessor = ChapterTrackProcessor(),
    ),
    matroskaExtractorFactory = MatroskaMetaDataExtractor.Factory(
      context = ApplicationProvider.getApplicationContext(),
    ),
    audioDurationCalculator = calculator,
  )

  @Test
  fun `vbr mp3 without xing header computes exact full duration instead of first-frame cbr estimate`() {
    // 100 frames at 192 kbps followed by 900 frames at 128 kbps (MPEG1 Layer III, 44.1 kHz).
    // Constant-bitrate estimation from the 192 kbps first frame would underreport duration (~70%),
    // whereas exact frame counting yields 1000 * 1152 / 44100 = 26_122 ms.
    val mp3File = tempFolder.newFile("vbr_no_xing.mp3")
    val bytes = ByteArrayOutputStream().apply {
      repeat(100) { write(mpeg1Layer3Frame(bitrateIndex = 11)) } // 192 kbps
      repeat(900) { write(mpeg1Layer3Frame(bitrateIndex = 9)) } // 128 kbps
    }.toByteArray()
    mp3File.writeBytes(bytes)

    val expectedDurationMs = (1000L * 1152L * 1000L) / 44_100L

    val calculated = calculator.calculateMp3DurationMs(mp3File.toUri(), mp3File.length())
    assertEquals(expected = expectedDurationMs, actual = calculated)

    val metadata = assertNotNull(runBlocking { analyzer.analyze(FileBasedDocumentFile(mp3File)) })
    assertEquals(expected = expectedDurationMs, actual = metadata.duration)
  }

  @Test
  fun `concatenated mp3 with partial xing header counts all frames across segments`() {
    val firstSegmentFrames = 400
    val secondSegmentFrames = 200
    val totalAudioFrames = firstSegmentFrames + secondSegmentFrames

    val audioFrame128 = mpeg1Layer3Frame(bitrateIndex = 9)
    val firstSegmentBytes = audioFrame128.size * (firstSegmentFrames + 1)
    val xingFrame = mpeg1Layer3XingFrame(
      bitrateIndex = 9,
      frameCount = firstSegmentFrames,
      byteCount = firstSegmentBytes,
    )

    val mp3File = tempFolder.newFile("concatenated.mp3")
    val bytes = ByteArrayOutputStream().apply {
      write(id3v2Tag(payloadSize = 64))
      write(xingFrame)
      repeat(firstSegmentFrames) { write(audioFrame128) }
      write(id3v2Tag(payloadSize = 32))
      repeat(secondSegmentFrames) { write(audioFrame128) }
      write(id3v1Tag())
    }.toByteArray()
    mp3File.writeBytes(bytes)

    val expectedDurationMs = (totalAudioFrames.toLong() * 1152L * 1000L) / 44_100L
    val calculated = calculator.calculateMp3DurationMs(mp3File.toUri(), mp3File.length())
    assertEquals(expected = expectedDurationMs, actual = calculated)
  }

  @Test
  fun `mp3 with consistent xing header returns exact xing duration`() {
    val audioFrames = 500
    val audioFrame128 = mpeg1Layer3Frame(bitrateIndex = 9)
    val totalAudioBytes = audioFrame128.size * (audioFrames + 1)
    val xingFrame = mpeg1Layer3XingFrame(
      bitrateIndex = 9,
      frameCount = audioFrames,
      byteCount = totalAudioBytes,
    )

    val mp3File = tempFolder.newFile("valid_xing.mp3")
    val bytes = ByteArrayOutputStream().apply {
      write(id3v2Tag(payloadSize = 128))
      write(xingFrame)
      repeat(audioFrames) { write(audioFrame128) }
      write(id3v1Tag())
    }.toByteArray()
    mp3File.writeBytes(bytes)

    val expectedDurationMs = (audioFrames.toLong() * 1152L * 1000L) / 44_100L
    val calculated = calculator.calculateMp3DurationMs(mp3File.toUri(), mp3File.length())
    assertEquals(expected = expectedDurationMs, actual = calculated)
  }

  @Test
  fun `vbr adts file computes exact duration across varying frame sizes`() {
    val aacFile = tempFolder.newFile("vbr.aac")
    val bytes = ByteArrayOutputStream().apply {
      write(id3v2Tag(payloadSize = 40))
      repeat(100) { write(adtsFrame(frameLength = 420, sampleRateIndex = 4)) } // 44.1 kHz
      repeat(300) { write(adtsFrame(frameLength = 240, sampleRateIndex = 4)) } // 44.1 kHz
    }.toByteArray()
    aacFile.writeBytes(bytes)

    val expectedDurationMs = (400L * 1024L * 1000L) / 44_100L
    val calculated = calculator.calculateAdtsDurationMs(aacFile.toUri())
    assertEquals(expected = expectedDurationMs, actual = calculated)
  }

  private fun mpeg1Layer3Frame(bitrateIndex: Int): ByteArray {
    // Sync=0x7FF, MPEG1 (3), Layer III (1), no CRC (1) -> 0xFF 0xFB
    // bitrateIndex in high nibble, sampleRateIndex=0 (44.1kHz), padding=0, private=0
    // channelMode=0 (stereo)
    val bitratesKbps = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    val frameSize = (144 * bitratesKbps[bitrateIndex] * 1000) / 44_100
    val frame = ByteArray(frameSize)
    frame[0] = 0xFF.toByte()
    frame[1] = 0xFB.toByte()
    frame[2] = ((bitrateIndex shl 4) and 0xF0).toByte()
    frame[3] = 0x00
    return frame
  }

  private fun mpeg1Layer3XingFrame(
    bitrateIndex: Int,
    frameCount: Int,
    byteCount: Int,
  ): ByteArray {
    val frame = mpeg1Layer3Frame(bitrateIndex)
    val offset = 4 + 32 // MPEG1 stereo side info
    frame[offset] = 'X'.code.toByte()
    frame[offset + 1] = 'i'.code.toByte()
    frame[offset + 2] = 'n'.code.toByte()
    frame[offset + 3] = 'g'.code.toByte()
    writeInt(frame, offset + 4, 0x03) // FRAMES_FLAG | BYTES_FLAG
    writeInt(frame, offset + 8, frameCount)
    writeInt(frame, offset + 12, byteCount)
    return frame
  }

  private fun adtsFrame(
    frameLength: Int,
    sampleRateIndex: Int,
  ): ByteArray {
    val frame = ByteArray(frameLength)
    frame[0] = 0xFF.toByte()
    frame[1] = 0xF1.toByte() // MPEG-4, layer 0, protection absent
    frame[2] = ((1 shl 6) or (sampleRateIndex shl 2)).toByte() // AAC-LC
    frame[3] = ((2 shl 6) or ((frameLength ushr 11) and 0x03)).toByte() // stereo + high length bits
    frame[4] = ((frameLength ushr 3) and 0xFF).toByte()
    frame[5] = (((frameLength and 0x07) shl 5) or 0x1F).toByte()
    frame[6] = 0xFC.toByte() // 0 additional raw data blocks -> 1024 samples
    return frame
  }

  private fun id3v2Tag(payloadSize: Int): ByteArray {
    val tag = ByteArray(10 + payloadSize)
    tag[0] = 'I'.code.toByte()
    tag[1] = 'D'.code.toByte()
    tag[2] = '3'.code.toByte()
    tag[3] = 3 // ID3v2.3
    tag[4] = 0
    tag[5] = 0
    tag[6] = ((payloadSize ushr 21) and 0x7F).toByte()
    tag[7] = ((payloadSize ushr 14) and 0x7F).toByte()
    tag[8] = ((payloadSize ushr 7) and 0x7F).toByte()
    tag[9] = (payloadSize and 0x7F).toByte()
    return tag
  }

  private fun id3v1Tag(): ByteArray {
    val tag = ByteArray(128)
    tag[0] = 'T'.code.toByte()
    tag[1] = 'A'.code.toByte()
    tag[2] = 'G'.code.toByte()
    return tag
  }

  private fun writeInt(
    target: ByteArray,
    offset: Int,
    value: Int,
  ) {
    target[offset] = ((value ushr 24) and 0xFF).toByte()
    target[offset + 1] = ((value ushr 16) and 0xFF).toByte()
    target[offset + 2] = ((value ushr 8) and 0xFF).toByte()
    target[offset + 3] = (value and 0xFF).toByte()
  }
}
