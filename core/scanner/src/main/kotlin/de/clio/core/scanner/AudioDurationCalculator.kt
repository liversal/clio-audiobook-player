package de.clio.core.scanner

import android.content.Context
import android.net.Uri
import de.clio.core.logging.api.Logger
import dev.zacsweers.metro.Inject
import java.io.File
import java.io.InputStream
import kotlin.math.abs

@Inject
internal class AudioDurationCalculator(
  private val context: Context,
) {

  fun calculateMp3DurationMs(
    uri: Uri,
    expectedFileSize: Long = -1L,
  ): Long? {
    if (uri.isRemote()) return null
    val fileSize = resolveFileSize(uri, expectedFileSize)
    return try {
      openInputStream(uri)?.use { stream ->
        calculateMp3DurationMs(stream, fileSize)
      }
    } catch (e: Exception) {
      Logger.w(e, "Failed to calculate exact MP3 duration for $uri")
      null
    }
  }

  fun calculateAdtsDurationMs(uri: Uri): Long? {
    if (uri.isRemote()) return null
    return try {
      openInputStream(uri)?.use { stream ->
        calculateAdtsDurationMs(stream)
      }
    } catch (e: Exception) {
      Logger.w(e, "Failed to calculate exact ADTS duration for $uri")
      null
    }
  }

  internal fun calculateMp3DurationMs(
    stream: InputStream,
    fileSize: Long = -1L,
  ): Long? {
    val reader = BufferedByteReader(stream)
    skipId3v2Tags(reader)

    val firstFrame = findNextSyncedMp3Frame(reader, expected = null, maxSearchBytes = MAX_INITIAL_SYNC_SEARCH_BYTES)
      ?: return null
    val firstFrameOffset = reader.position

    if (reader.ensureAvailable(firstFrame.frameSize)) {
      val headerResult = parseVbrHeader(reader, firstFrame)
      if (headerResult != null) {
        if (headerResult.frames > 0L &&
          headerResult.bytes > 0L &&
          isHeaderSizeConsistent(headerResult.bytes, fileSize, firstFrameOffset)
        ) {
          return (headerResult.frames * firstFrame.samplesPerFrame * 1000L) / firstFrame.sampleRate
        }
        // Header is missing frame/byte info or inconsistent with file size (e.g. concatenated MP3).
        // Skip the silent metadata frame and count all audio frames in the file.
        if (!reader.skip(firstFrame.frameSize.toLong())) {
          return null
        }
        return scanRemainingMp3Frames(
          reader = reader,
          streamTemplate = firstFrame,
          initialSamples = 0L,
          initialSampleRate = firstFrame.sampleRate,
          initialFrameCount = 0,
        )
      }
    }

    if (!reader.skip(firstFrame.frameSize.toLong())) {
      return (firstFrame.samplesPerFrame * 1000L) / firstFrame.sampleRate
    }
    return scanRemainingMp3Frames(
      reader = reader,
      streamTemplate = firstFrame,
      initialSamples = firstFrame.samplesPerFrame.toLong(),
      initialSampleRate = firstFrame.sampleRate,
      initialFrameCount = 1,
    )
  }

  internal fun calculateAdtsDurationMs(stream: InputStream): Long? {
    val reader = BufferedByteReader(stream)
    skipId3v2Tags(reader)

    val firstFrame = findNextSyncedAdtsFrame(reader, maxSearchBytes = MAX_INITIAL_SYNC_SEARCH_BYTES)
      ?: return null

    var totalDurationUs = 0L
    var currentSampleRate = firstFrame.sampleRate
    var samplesAtCurrentRate = firstFrame.samples.toLong()
    var frameCount = 1

    if (!reader.skip(firstFrame.frameSize.toLong())) {
      return (samplesAtCurrentRate * 1000L) / currentSampleRate
    }

    while (reader.ensureAvailable(ADTS_MIN_HEADER_SIZE)) {
      if (skipId3v2Tags(reader)) {
        continue
      }
      val frame = parseAdtsFrameHeader(reader, offset = 0)
      if (frame != null) {
        if (frame.sampleRate != currentSampleRate) {
          totalDurationUs += (samplesAtCurrentRate * 1_000_000L) / currentSampleRate
          currentSampleRate = frame.sampleRate
          samplesAtCurrentRate = 0L
        }
        samplesAtCurrentRate += frame.samples
        frameCount++
        if (!reader.skip(frame.frameSize.toLong())) {
          break
        }
      } else {
        val resynced = findNextSyncedAdtsFrame(reader, maxSearchBytes = MAX_RESYNC_SEARCH_BYTES)
          ?: break
        if (resynced.sampleRate != currentSampleRate) {
          totalDurationUs += (samplesAtCurrentRate * 1_000_000L) / currentSampleRate
          currentSampleRate = resynced.sampleRate
          samplesAtCurrentRate = 0L
        }
        samplesAtCurrentRate += resynced.samples
        frameCount++
        if (!reader.skip(resynced.frameSize.toLong())) {
          break
        }
      }
    }

    totalDurationUs += (samplesAtCurrentRate * 1_000_000L) / currentSampleRate
    val totalMs = totalDurationUs / 1000L
    return totalMs.takeIf { frameCount > 0 && it > 0L }
  }

  private fun scanRemainingMp3Frames(
    reader: BufferedByteReader,
    streamTemplate: Mp3FrameHeader,
    initialSamples: Long,
    initialSampleRate: Int,
    initialFrameCount: Int,
  ): Long? {
    var totalDurationUs = 0L
    var currentSampleRate = initialSampleRate
    var samplesAtCurrentRate = initialSamples
    var frameCount = initialFrameCount

    while (reader.ensureAvailable(MP3_HEADER_SIZE)) {
      if (skipId3v2Tags(reader)) {
        continue
      }
      if (isTrailingTag(reader)) {
        break
      }

      val header = parseMp3FrameHeader(reader.peekInt(0))
      if (header != null && header.isCompatibleWith(streamTemplate)) {
        val isEmbeddedVbrMetadataFrame = reader.ensureAvailable(header.frameSize) &&
          parseVbrHeader(reader, header) != null
        if (!isEmbeddedVbrMetadataFrame) {
          if (header.sampleRate != currentSampleRate) {
            totalDurationUs += (samplesAtCurrentRate * 1_000_000L) / currentSampleRate
            currentSampleRate = header.sampleRate
            samplesAtCurrentRate = 0L
          }
          samplesAtCurrentRate += header.samplesPerFrame
          frameCount++
        }
        if (!reader.skip(header.frameSize.toLong())) {
          break
        }
      } else {
        val resynced = findNextSyncedMp3Frame(
          reader = reader,
          expected = streamTemplate,
          maxSearchBytes = MAX_RESYNC_SEARCH_BYTES,
        ) ?: break
        val isEmbeddedVbrMetadataFrame = reader.ensureAvailable(resynced.frameSize) &&
          parseVbrHeader(reader, resynced) != null
        if (!isEmbeddedVbrMetadataFrame) {
          if (resynced.sampleRate != currentSampleRate) {
            totalDurationUs += (samplesAtCurrentRate * 1_000_000L) / currentSampleRate
            currentSampleRate = resynced.sampleRate
            samplesAtCurrentRate = 0L
          }
          samplesAtCurrentRate += resynced.samplesPerFrame
          frameCount++
        }
        if (!reader.skip(resynced.frameSize.toLong())) {
          break
        }
      }
    }

    totalDurationUs += (samplesAtCurrentRate * 1_000_000L) / currentSampleRate
    val totalMs = totalDurationUs / 1000L
    return totalMs.takeIf { frameCount > 0 && it > 0L }
  }

  private fun findNextSyncedMp3Frame(
    reader: BufferedByteReader,
    expected: Mp3FrameHeader?,
    maxSearchBytes: Int,
  ): Mp3FrameHeader? {
    var searched = 0
    while (searched <= maxSearchBytes && reader.ensureAvailable(MP3_HEADER_SIZE)) {
      if (skipId3v2Tags(reader)) {
        continue
      }
      if (expected != null && isTrailingTag(reader)) {
        return null
      }
      val candidate = parseMp3FrameHeader(reader.peekInt(0))
      if (candidate != null && (expected == null || candidate.isCompatibleWith(expected))) {
        val nextHeaderOffset = candidate.frameSize
        if (reader.ensureAvailable(nextHeaderOffset + MP3_HEADER_SIZE)) {
          val nextHeader = parseMp3FrameHeader(reader.peekInt(nextHeaderOffset))
          if (nextHeader != null && nextHeader.isCompatibleWith(candidate)) {
            return candidate
          }
          if (isId3v2HeaderAt(reader, nextHeaderOffset) || isTrailingTagAt(reader, nextHeaderOffset)) {
            return candidate
          }
        } else if (reader.ensureAvailable(nextHeaderOffset) && !reader.ensureAvailable(nextHeaderOffset + 1)) {
          // Last frame right at EOF.
          return candidate
        }
      }
      if (!reader.skip(1L)) return null
      searched++
    }
    return null
  }

  private fun findNextSyncedAdtsFrame(
    reader: BufferedByteReader,
    maxSearchBytes: Int,
  ): AdtsFrameHeader? {
    var searched = 0
    while (searched <= maxSearchBytes && reader.ensureAvailable(ADTS_MIN_HEADER_SIZE)) {
      if (skipId3v2Tags(reader)) {
        continue
      }
      val candidate = parseAdtsFrameHeader(reader, offset = 0)
      if (candidate != null) {
        val nextOffset = candidate.frameSize
        if (reader.ensureAvailable(nextOffset + ADTS_MIN_HEADER_SIZE)) {
          val nextFrame = parseAdtsFrameHeader(reader, offset = nextOffset)
          if (nextFrame != null && nextFrame.sampleRate == candidate.sampleRate) {
            return candidate
          }
        } else if (reader.ensureAvailable(nextOffset) && !reader.ensureAvailable(nextOffset + 1)) {
          return candidate
        }
      }
      if (!reader.skip(1L)) return null
      searched++
    }
    return null
  }

  @IgnorableReturnValue
  private fun skipId3v2Tags(reader: BufferedByteReader): Boolean {
    var skippedAny = false
    while (isId3v2HeaderAt(reader, 0)) {
      val flags = reader.peekByte(5)
      val tagSize = ((reader.peekByte(6) and 0x7F) shl 21) or
        ((reader.peekByte(7) and 0x7F) shl 14) or
        ((reader.peekByte(8) and 0x7F) shl 7) or
        (reader.peekByte(9) and 0x7F)
      val footerSize = if ((flags and 0x10) != 0) 10 else 0
      val totalSize = 10L + tagSize.toLong() + footerSize.toLong()
      if (!reader.skip(totalSize)) {
        break
      }
      skippedAny = true
    }
    return skippedAny
  }

  private fun isId3v2HeaderAt(
    reader: BufferedByteReader,
    offset: Int,
  ): Boolean {
    if (!reader.ensureAvailable(offset + ID3V2_HEADER_SIZE)) return false
    if (!reader.peekBytesEqual(offset, "ID3")) return false
    if (reader.peekByte(offset + 3) == 0xFF || reader.peekByte(offset + 4) == 0xFF) return false
    return (reader.peekByte(offset + 6) and 0x80) == 0 &&
      (reader.peekByte(offset + 7) and 0x80) == 0 &&
      (reader.peekByte(offset + 8) and 0x80) == 0 &&
      (reader.peekByte(offset + 9) and 0x80) == 0
  }

  private fun isTrailingTag(reader: BufferedByteReader): Boolean = isTrailingTagAt(reader, 0)

  private fun isTrailingTagAt(
    reader: BufferedByteReader,
    offset: Int,
  ): Boolean {
    if (reader.ensureAvailable(offset + 8) && reader.peekBytesEqual(offset, "APETAGEX")) {
      return true
    }
    if (reader.ensureAvailable(offset + 3) && reader.peekBytesEqual(offset, "TAG")) {
      // ID3v1 tag is always 128 bytes at the end of the file.
      if (reader.ensureAvailable(offset + 128) && !reader.ensureAvailable(offset + 129)) {
        return true
      }
    }
    return false
  }

  private fun parseVbrHeader(
    reader: BufferedByteReader,
    frame: Mp3FrameHeader,
  ): VbrHeader? {
    val sideInfoSize = if (frame.versionBits == MPEG_VERSION_1) {
      if (frame.channelMode == CHANNEL_MODE_MONO) 17 else 32
    } else {
      if (frame.channelMode == CHANNEL_MODE_MONO) 9 else 17
    }
    val xingOffset = MP3_HEADER_SIZE + sideInfoSize
    if (frame.frameSize >= xingOffset + 8 &&
      (reader.peekBytesEqual(xingOffset, "Xing") || reader.peekBytesEqual(xingOffset, "Info"))
    ) {
      val flags = reader.peekInt(xingOffset + 4)
      var cursor = xingOffset + 8
      val frames = if ((flags and XING_FLAG_FRAMES) != 0 && cursor + 4 <= frame.frameSize) {
        val value = reader.peekInt(cursor).toLong() and 0xFFFFFFFFL
        cursor += 4
        value
      } else {
        -1L
      }
      val bytes = if ((flags and XING_FLAG_BYTES) != 0 && cursor + 4 <= frame.frameSize) {
        reader.peekInt(cursor).toLong() and 0xFFFFFFFFL
      } else {
        -1L
      }
      return VbrHeader(frames = frames, bytes = bytes)
    }

    val vbriOffset = MP3_HEADER_SIZE + 32
    if (frame.frameSize >= vbriOffset + 18 && reader.peekBytesEqual(vbriOffset, "VBRI")) {
      val bytes = reader.peekInt(vbriOffset + 10).toLong() and 0xFFFFFFFFL
      val frames = reader.peekInt(vbriOffset + 14).toLong() and 0xFFFFFFFFL
      return VbrHeader(frames = frames, bytes = bytes)
    }

    return null
  }

  private fun isHeaderSizeConsistent(
    headerBytes: Long,
    fileSize: Long,
    firstFrameOffset: Long,
  ): Boolean {
    if (fileSize <= 0L || firstFrameOffset < 0L || firstFrameOffset >= fileSize) return false
    val remainingBytes = fileSize - firstFrameOffset
    val diff = abs(remainingBytes - headerBytes)
    val tolerance = maxOf(XING_SIZE_TOLERANCE_BYTES, remainingBytes / 50L)
    return diff <= tolerance
  }

  private fun parseMp3FrameHeader(header: Int): Mp3FrameHeader? {
    if ((header and 0xFFE00000.toInt()) != 0xFFE00000.toInt()) return null
    val versionBits = (header ushr 19) and 0x3
    if (versionBits == 1) return null
    val layerBits = (header ushr 17) and 0x3
    if (layerBits == 0) return null
    val bitrateIndex = (header ushr 12) and 0xF
    if (bitrateIndex == 0 || bitrateIndex == 15) return null
    val sampleRateIndex = (header ushr 10) and 0x3
    if (sampleRateIndex == 3) return null
    val padding = (header ushr 9) and 0x1
    val channelMode = (header ushr 6) and 0x3

    val sampleRate = when (versionBits) {
      MPEG_VERSION_1 -> MPEG1_SAMPLE_RATES[sampleRateIndex]
      MPEG_VERSION_2 -> MPEG2_SAMPLE_RATES[sampleRateIndex]
      MPEG_VERSION_2_5 -> MPEG25_SAMPLE_RATES[sampleRateIndex]
      else -> return null
    }
    val bitrate = when (versionBits) {
      MPEG_VERSION_1 -> when (layerBits) {
        LAYER_1 -> MPEG1_L1_BITRATES[bitrateIndex]
        LAYER_2 -> MPEG1_L2_BITRATES[bitrateIndex]
        LAYER_3 -> MPEG1_L3_BITRATES[bitrateIndex]
        else -> return null
      }
      MPEG_VERSION_2, MPEG_VERSION_2_5 -> when (layerBits) {
        LAYER_1 -> MPEG2_L1_BITRATES[bitrateIndex]
        LAYER_2, LAYER_3 -> MPEG2_L23_BITRATES[bitrateIndex]
        else -> return null
      }
      else -> return null
    } * 1000

    val samplesPerFrame = when (layerBits) {
      LAYER_1 -> 384
      LAYER_2 -> 1152
      LAYER_3 -> if (versionBits == MPEG_VERSION_1) 1152 else 576
      else -> return null
    }
    val frameSize = when (layerBits) {
      LAYER_1 -> ((12 * bitrate) / sampleRate + padding) * 4
      LAYER_2 -> (144 * bitrate) / sampleRate + padding
      LAYER_3 -> {
        val coefficient = if (versionBits == MPEG_VERSION_1) 144 else 72
        (coefficient * bitrate) / sampleRate + padding
      }
      else -> return null
    }
    if (frameSize < MP3_HEADER_SIZE) return null

    return Mp3FrameHeader(
      versionBits = versionBits,
      layerBits = layerBits,
      sampleRateIndex = sampleRateIndex,
      sampleRate = sampleRate,
      frameSize = frameSize,
      samplesPerFrame = samplesPerFrame,
      channelMode = channelMode,
    )
  }

  private fun parseAdtsFrameHeader(
    reader: BufferedByteReader,
    offset: Int,
  ): AdtsFrameHeader? {
    if (!reader.ensureAvailable(offset + ADTS_MIN_HEADER_SIZE)) return null
    val b0 = reader.peekByte(offset)
    val b1 = reader.peekByte(offset + 1)
    if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return null

    val b2 = reader.peekByte(offset + 2)
    val sampleRateIndex = (b2 ushr 2) and 0x0F
    if (sampleRateIndex >= ADTS_SAMPLE_RATES.size) return null

    val b3 = reader.peekByte(offset + 3)
    val b4 = reader.peekByte(offset + 4)
    val b5 = reader.peekByte(offset + 5)
    val b6 = reader.peekByte(offset + 6)
    val frameLength = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 and 0xE0) ushr 5)
    val minHeaderSize = if ((b1 and 0x01) == 0) 9 else 7
    if (frameLength < minHeaderSize) return null

    val rawDataBlocks = b6 and 0x03
    return AdtsFrameHeader(
      sampleRate = ADTS_SAMPLE_RATES[sampleRateIndex],
      frameSize = frameLength,
      samples = (rawDataBlocks + 1) * 1024,
    )
  }

  private fun openInputStream(uri: Uri): InputStream? {
    return if (uri.scheme == "file") {
      val path = uri.path ?: return null
      val file = File(path)
      if (file.isFile) file.inputStream() else null
    } else {
      context.contentResolver.openInputStream(uri)
    }
  }

  private fun resolveFileSize(
    uri: Uri,
    expectedFileSize: Long,
  ): Long {
    if (expectedFileSize > 0L) return expectedFileSize
    if (uri.scheme == "file") {
      val path = uri.path ?: return -1L
      val length = File(path).length()
      return if (length > 0L) length else -1L
    }
    return runCatching {
      context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
    }.getOrNull()?.takeIf { it > 0L } ?: -1L
  }

  private fun Uri.isRemote(): Boolean {
    val scheme = scheme?.lowercase()
    return scheme == "http" || scheme == "https"
  }

  private data class Mp3FrameHeader(
    val versionBits: Int,
    val layerBits: Int,
    val sampleRateIndex: Int,
    val sampleRate: Int,
    val frameSize: Int,
    val samplesPerFrame: Int,
    val channelMode: Int,
  ) {
    fun isCompatibleWith(other: Mp3FrameHeader): Boolean {
      return versionBits == other.versionBits &&
        layerBits == other.layerBits &&
        sampleRateIndex == other.sampleRateIndex
    }
  }

  private data class AdtsFrameHeader(
    val sampleRate: Int,
    val frameSize: Int,
    val samples: Int,
  )

  private data class VbrHeader(
    val frames: Long,
    val bytes: Long,
  )

  private class BufferedByteReader(
    private val input: InputStream,
  ) {
    private val buffer = ByteArray(BUFFER_SIZE)
    private var bufferPos = 0
    private var bufferLimit = 0
    private var reachedEof = false

    var position: Long = 0L
      private set

    fun ensureAvailable(count: Int): Boolean {
      if (bufferLimit - bufferPos >= count) return true
      if (reachedEof || count > buffer.size) return false

      val remaining = bufferLimit - bufferPos
      if (remaining > 0 && bufferPos > 0) {
        System.arraycopy(buffer, bufferPos, buffer, 0, remaining)
      }
      bufferPos = 0
      bufferLimit = remaining

      while (bufferLimit < count) {
        val read = input.read(buffer, bufferLimit, buffer.size - bufferLimit)
        if (read < 0) {
          reachedEof = true
          break
        }
        bufferLimit += read
      }
      return bufferLimit - bufferPos >= count
    }

    fun peekByte(offset: Int): Int {
      return buffer[bufferPos + offset].toInt() and 0xFF
    }

    fun peekInt(offset: Int): Int {
      val base = bufferPos + offset
      return ((buffer[base].toInt() and 0xFF) shl 24) or
        ((buffer[base + 1].toInt() and 0xFF) shl 16) or
        ((buffer[base + 2].toInt() and 0xFF) shl 8) or
        (buffer[base + 3].toInt() and 0xFF)
    }

    fun peekBytesEqual(
      offset: Int,
      ascii: String,
    ): Boolean {
      val base = bufferPos + offset
      for (i in ascii.indices) {
        if ((buffer[base + i].toInt() and 0xFF) != ascii[i].code) {
          return false
        }
      }
      return true
    }

    fun skip(count: Long): Boolean {
      if (count <= 0L) return true
      val inBuffer = (bufferLimit - bufferPos).toLong()
      if (count <= inBuffer) {
        bufferPos += count.toInt()
        position += count
        return true
      }

      var remaining = count - inBuffer
      position += inBuffer
      bufferPos = 0
      bufferLimit = 0

      if (reachedEof) return false

      while (remaining > 0L) {
        val skipped = input.skip(remaining)
        if (skipped > 0L) {
          remaining -= skipped
          position += skipped
        } else {
          val toRead = minOf(remaining, buffer.size.toLong()).toInt()
          val read = input.read(buffer, 0, toRead)
          if (read < 0) {
            reachedEof = true
            return false
          }
          remaining -= read
          position += read
        }
      }
      return true
    }
  }

  private companion object {
    const val BUFFER_SIZE = 65_536
    const val ID3V2_HEADER_SIZE = 10
    const val MP3_HEADER_SIZE = 4
    const val ADTS_MIN_HEADER_SIZE = 7
    const val MAX_INITIAL_SYNC_SEARCH_BYTES = 131_072
    const val MAX_RESYNC_SEARCH_BYTES = 65_536
    const val XING_SIZE_TOLERANCE_BYTES = 65_536L

    const val MPEG_VERSION_2_5 = 0
    const val MPEG_VERSION_2 = 2
    const val MPEG_VERSION_1 = 3

    const val LAYER_3 = 1
    const val LAYER_2 = 2
    const val LAYER_1 = 3

    const val CHANNEL_MODE_MONO = 3

    const val XING_FLAG_FRAMES = 0x01
    const val XING_FLAG_BYTES = 0x02

    val MPEG1_SAMPLE_RATES = intArrayOf(44_100, 48_000, 32_000)
    val MPEG2_SAMPLE_RATES = intArrayOf(22_050, 24_000, 16_000)
    val MPEG25_SAMPLE_RATES = intArrayOf(11_025, 12_000, 8_000)

    val MPEG1_L1_BITRATES = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
    val MPEG1_L2_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
    val MPEG1_L3_BITRATES = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    val MPEG2_L1_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
    val MPEG2_L23_BITRATES = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

    val ADTS_SAMPLE_RATES = intArrayOf(
      96_000,
      88_200,
      64_000,
      48_000,
      44_100,
      32_000,
      24_000,
      22_050,
      16_000,
      12_000,
      11_025,
      8_000,
      7_350,
    )
  }
}
