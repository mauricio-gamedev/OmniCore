package com.omnicore.emulator.core.psp

import android.content.Context
import android.net.Uri
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Inflater
import kotlin.math.min

/**
 * Bounded content probe that identifies PlayStation Portable disc images for
 * automatic library classification. The file extension alone never proves the
 * console: ISO and CSO containers are shared with other systems, so this
 * detector only returns true after validating the ISO9660 volume inside.
 *
 * A PSP UMD image carries a `PSP_GAME` directory and/or a `UMD_DATA.BIN`
 * file in the ISO9660 root. Neither marker exists on PS1/PS2 media, which is
 * what makes the check safe to run in automatic mode.
 *
 * CSO (CISO) images are validated by decompressing only the blocks that hold
 * the ISO9660 primary volume descriptor and the root directory. All reads and
 * decompression are size-bounded; the image is never copied or fully inflated.
 *
 * PBP is intentionally NOT auto-detected here: the `\0PBP` container is also
 * used by PS1 classics, and this probe has no reliable, bounded proof that
 * separates the two. PBP stays an explicit "Import as PSP" choice.
 */
object PSPContentDetector {
    private const val SECTOR = 2048L
    private const val PVD_LBA = 16L
    private const val PVD_ROOT_RECORD_OFFSET = 156
    private const val PVD_LOGICAL_BLOCK_SIZE_OFFSET = 128
    private const val MAX_ROOT_BYTES = 256 * 1024

    private const val CSO_HEADER_BYTES = 24
    private const val CSO_MIN_BLOCK_BYTES = 2048
    private const val CSO_MAX_BLOCK_BYTES = 64 * 1024
    private const val CSO_MAX_TOTAL_BYTES = 16L * 1024L * 1024L * 1024L
    private const val CSO_UNCOMPRESSED_FLAG = 0x8000_0000L

    fun isPlayStationPortableImage(context: Context, uri: Uri, fileName: String): Boolean {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        if (extension != "iso" && extension != "cso") return false
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).channel.use { channel ->
                    val reader = when (extension) {
                        "iso" -> SectorReader { lba -> readAt(channel, lba * SECTOR, SECTOR.toInt()) }
                        else -> csoSectorReader(channel) ?: return@use false
                    }
                    hasPspRootMarkers(reader)
                }
            } ?: false
        }.getOrDefault(false)
    }

    private fun interface SectorReader {
        /** Returns exactly one 2048-byte sector, or null when unavailable. */
        fun readSector(lba: Long): ByteArray?
    }

    private fun hasPspRootMarkers(reader: SectorReader): Boolean {
        val pvd = reader.readSector(PVD_LBA) ?: return false
        if (!hasIso9660Pvd(pvd)) return false

        val root = directoryRecord(pvd, PVD_ROOT_RECORD_OFFSET) ?: return false
        if (root.extentLba <= 0L || root.dataLength <= 0) return false

        val wantedBytes = min(root.dataLength, MAX_ROOT_BYTES)
        val rootBytes = ByteArray(wantedBytes)
        var copied = 0
        var lba = root.extentLba
        while (copied < wantedBytes) {
            val sector = reader.readSector(lba) ?: return false
            val chunk = min(sector.size, wantedBytes - copied)
            sector.copyInto(rootBytes, copied, 0, chunk)
            copied += chunk
            lba++
        }

        return rootEntryNames(rootBytes).any { (name, isDirectory) ->
            (isDirectory && name == "PSP_GAME") || name == "UMD_DATA.BIN"
        }
    }

    private fun hasIso9660Pvd(bytes: ByteArray): Boolean {
        if (bytes.size < SECTOR.toInt()) return false
        if (bytes[0].toInt() != 1) return false
        if (bytes.copyOfRange(1, 6).toString(Charsets.US_ASCII) != "CD001") return false
        if (bytes[6].toInt() != 1) return false
        val logicalBlockSize = littleEndianUInt16(bytes, PVD_LOGICAL_BLOCK_SIZE_OFFSET)
        return logicalBlockSize == SECTOR.toInt()
    }

    /** Names in the root directory, normalized (no `;version`, upper case). */
    private fun rootEntryNames(bytes: ByteArray): List<Pair<String, Boolean>> {
        val names = mutableListOf<Pair<String, Boolean>>()
        var offset = 0
        while (offset < bytes.size) {
            val recordLength = bytes[offset].toInt() and 0xFF
            if (recordLength == 0) {
                val nextSector = ((offset / SECTOR.toInt()) + 1) * SECTOR.toInt()
                if (nextSector <= offset) break
                offset = nextSector
                continue
            }
            if (offset + recordLength > bytes.size) break
            val record = directoryRecord(bytes, offset)
            if (record != null) {
                names += record.name.substringBefore(';').uppercase() to record.isDirectory
            }
            offset += recordLength
        }
        return names
    }

    private data class IsoRecord(
        val extentLba: Long,
        val dataLength: Int,
        val name: String,
        val isDirectory: Boolean
    )

    private fun directoryRecord(bytes: ByteArray, offset: Int): IsoRecord? {
        if (offset < 0 || offset + 34 > bytes.size) return null
        val recordLength = bytes[offset].toInt() and 0xFF
        if (recordLength < 34 || offset + recordLength > bytes.size) return null
        val nameLength = bytes[offset + 32].toInt() and 0xFF
        if (nameLength <= 0 || offset + 33 + nameLength > bytes.size) return null

        val extent = littleEndianUInt32(bytes, offset + 2)
        val dataLength = littleEndianUInt32(bytes, offset + 10)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val fileFlags = bytes[offset + 25].toInt() and 0xFF
        val nameBytes = bytes.copyOfRange(offset + 33, offset + 33 + nameLength)
        val name = if (nameLength == 1 && (nameBytes[0].toInt() == 0 || nameBytes[0].toInt() == 1)) {
            if (nameBytes[0].toInt() == 0) "." else ".."
        } else {
            nameBytes.toString(Charsets.US_ASCII)
        }
        return IsoRecord(extent, dataLength, name, isDirectory = fileFlags and 0x02 != 0)
    }

    /**
     * Builds a sector reader over a CISO v1 image, or null when the header is
     * not a layout this probe can validate safely (unknown version, block
     * smaller than a sector, implausible sizes). Returning null keeps such
     * files explicit-only instead of guessing.
     */
    private fun csoSectorReader(channel: FileChannel): SectorReader? {
        val header = readAt(channel, 0L, CSO_HEADER_BYTES) ?: return null
        if (header.size < CSO_HEADER_BYTES) return null
        if (header.copyOfRange(0, 4).toString(Charsets.US_ASCII) != "CISO") return null

        val headerBytes = littleEndianUInt32(header, 4)
        val totalBytes = littleEndianUInt64(header, 8)
        val blockBytes = littleEndianUInt32(header, 16)
        val version = header[20].toInt() and 0xFF
        val align = header[21].toInt() and 0xFF

        if (headerBytes != CSO_HEADER_BYTES.toLong()) return null
        if (version != 1) return null
        if (align > 15) return null
        if (blockBytes < CSO_MIN_BLOCK_BYTES || blockBytes > CSO_MAX_BLOCK_BYTES) return null
        if (blockBytes and (blockBytes - 1) != 0L) return null // power of two only
        if (totalBytes <= (PVD_LBA + 1) * SECTOR || totalBytes > CSO_MAX_TOTAL_BYTES) return null

        val fileBytes = runCatching { channel.size() }.getOrDefault(0L)
        if (fileBytes <= CSO_HEADER_BYTES) return null

        val blockSize = blockBytes.toInt()
        val blockCount = (totalBytes + blockBytes - 1) / blockBytes
        // The index (blockCount + 1 entries) must fit inside the file.
        if (CSO_HEADER_BYTES + (blockCount + 1) * 4L > fileBytes) return null

        var cachedBlockIndex = -1L
        var cachedBlock: ByteArray? = null

        fun readBlock(blockIndex: Long): ByteArray? {
            if (blockIndex < 0L || blockIndex >= blockCount) return null
            if (blockIndex == cachedBlockIndex) return cachedBlock
            val expected = min(blockBytes, totalBytes - blockIndex * blockBytes).toInt()
            val decoded = decodeCsoBlock(channel, blockIndex, align, blockSize, expected, fileBytes)
            cachedBlockIndex = blockIndex
            cachedBlock = decoded
            return decoded
        }

        return SectorReader { lba ->
            if (lba < 0L) return@SectorReader null
            val byteOffset = lba * SECTOR
            if (byteOffset + SECTOR > totalBytes) return@SectorReader null
            val block = readBlock(byteOffset / blockBytes) ?: return@SectorReader null
            val withinBlock = (byteOffset % blockBytes).toInt()
            if (withinBlock + SECTOR.toInt() > block.size) return@SectorReader null
            block.copyOfRange(withinBlock, withinBlock + SECTOR.toInt())
        }
    }

    private fun decodeCsoBlock(
        channel: FileChannel,
        blockIndex: Long,
        align: Int,
        blockSize: Int,
        expectedBytes: Int,
        fileBytes: Long
    ): ByteArray? {
        val rawOffset = csoIndexEntry(channel, blockIndex) ?: return null
        val rawNextOffset = csoIndexEntry(channel, blockIndex + 1) ?: return null
        val storedUncompressed = rawOffset and CSO_UNCOMPRESSED_FLAG != 0L
        val offset = (rawOffset and CSO_UNCOMPRESSED_FLAG.inv()) shl align
        val nextOffset = (rawNextOffset and CSO_UNCOMPRESSED_FLAG.inv()) shl align
        if (offset <= 0L || nextOffset <= offset || nextOffset > fileBytes) return null

        val storedBytes = nextOffset - offset
        // A deflate stream for one block cannot legitimately balloon far past
        // the block size; reject anything larger instead of inflating it.
        if (storedBytes > blockSize * 2L + 1024L) return null
        val stored = readAt(channel, offset, storedBytes.toInt()) ?: return null
        if (stored.size.toLong() != storedBytes) return null

        if (storedUncompressed) {
            if (stored.size < expectedBytes) return null
            return stored.copyOf(expectedBytes)
        }
        return inflateBounded(stored, expectedBytes)
    }

    private fun csoIndexEntry(channel: FileChannel, blockIndex: Long): Long? {
        val bytes = readAt(channel, CSO_HEADER_BYTES + blockIndex * 4L, 4) ?: return null
        if (bytes.size < 4) return null
        return littleEndianUInt32(bytes, 0)
    }

    /** Inflates into a fixed-size buffer; CSO blocks use raw deflate. */
    private fun inflateBounded(stored: ByteArray, expectedBytes: Int): ByteArray? {
        for (nowrap in booleanArrayOf(true, false)) {
            val inflater = Inflater(nowrap)
            try {
                inflater.setInput(stored)
                val output = ByteArray(expectedBytes)
                var produced = 0
                while (produced < expectedBytes) {
                    val count = inflater.inflate(output, produced, expectedBytes - produced)
                    if (count <= 0) break
                    produced += count
                }
                if (produced == expectedBytes) return output
            } catch (_: Exception) {
                // Fall through to the other wrapper mode / explicit-only.
            } finally {
                inflater.end()
            }
        }
        return null
    }

    private fun readAt(channel: FileChannel, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        val buffer = ByteBuffer.allocate(length)
        channel.position(offset)
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer)
            if (read <= 0) break
        }
        if (buffer.position() == 0) return null
        return buffer.array().copyOf(buffer.position())
    }

    private fun littleEndianUInt16(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun littleEndianUInt32(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) return 0L
        return ByteBuffer.wrap(bytes, offset, 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .int
            .toLong() and 0xFFFF_FFFFL
    }

    private fun littleEndianUInt64(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 8 > bytes.size) return 0L
        return ByteBuffer.wrap(bytes, offset, 8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .long
    }
}
