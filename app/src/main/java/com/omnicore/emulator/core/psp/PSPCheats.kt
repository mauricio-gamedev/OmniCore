package com.omnicore.emulator.core.psp

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * CWCheat support for the PSP core, in the same shape PPSSPP uses:
 * a user-imported `cheat.db` database holds one section per game
 * (`_S ULUS-12345`, `_G title`, `_C0/_C1 name`, `_L 0xADDR 0xVALUE`),
 * and the working list for a game is stored as a PPSSPP-compatible
 * `<DISCID>.ini` file. No cheat database is bundled with the app;
 * the user imports their own file, exactly like in PPSSPP.
 *
 * Parsing is defensive: the database is user-supplied text that can be
 * several megabytes with malformed lines, so everything is bounded and
 * bad lines are counted and skipped instead of failing the import.
 */
object PSPCheats {

    data class Cheat(
        val name: String,
        val enabled: Boolean,
        /** Normalized CWCheat lines, each "_L 0xXXXXXXXX 0xXXXXXXXX". */
        val lines: List<String>
    ) {
        /** Code string in the format PPSSPP's libretro cheat API parses. */
        fun codeString(): String = lines.joinToString(" ")
        fun key(): String = name.lowercase() + "|" + lines.joinToString(";")
    }

    data class ImportResult(
        val discId: String,
        val gameTitle: String,
        val cheats: List<Cheat>,
        val sectionsSeen: Int,
        val malformedLines: Int,
        val truncated: Boolean
    )

    const val MAX_DATABASE_BYTES = 32 * 1024 * 1024
    const val MAX_CHEATS = 512
    const val MAX_LINES_PER_CHEAT = 1024
    const val MAX_TOTAL_LINES = 20000
    private const val MAX_NAME_CHARS = 120

    private val DISC_ID = Regex("""^[A-Z]{4}-?\d{5}$""")
    private val HEX_TOKEN = Regex("""^(?:0[xX])?[0-9A-Fa-f]{1,8}$""")

    /** "ulus12345" / "ULUS-12345" -> "ULUS-12345", or null when invalid. */
    fun normalizeDiscId(raw: String?): String? {
        val cleaned = raw?.trim()?.uppercase()?.replace(" ", "") ?: return null
        if (!DISC_ID.matches(cleaned)) return null
        val letters = cleaned.substring(0, 4)
        val digits = cleaned.takeLast(5)
        return "$letters-$digits"
    }

    /** PPSSPP cheat file name for a disc id: "ULUS-12345" -> "ULUS12345.ini". */
    fun iniFileName(discId: String): String =
        (normalizeDiscId(discId)?.replace("-", "") ?: "UNKNOWN") + ".ini"

    fun decodeDatabase(bytes: ByteArray): String {
        // cheat.db files in the wild are UTF-8 or legacy Windows-1252.
        val utf8 = runCatching {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        }.getOrNull()
        return utf8 ?: String(bytes, charset("windows-1252"))
    }

    /**
     * Extracts only the section for [discId] from a cheat.db text.
     * A different region's section never matches: ids must be equal.
     */
    fun parseDatabase(text: String, discId: String): ImportResult {
        val wanted = normalizeDiscId(discId)
            ?: return ImportResult(discId, "", emptyList(), 0, 0, false)
        var sections = 0
        var malformed = 0
        var inSection = false
        var title = ""
        var totalLines = 0
        var truncated = false
        val cheats = mutableListOf<Cheat>()
        var currentName: String? = null
        var currentEnabled = false
        var currentLines = mutableListOf<String>()

        fun flush() {
            val name = currentName ?: return
            if (currentLines.isNotEmpty()) {
                if (cheats.size < MAX_CHEATS) {
                    cheats += Cheat(name, currentEnabled, currentLines.toList())
                } else {
                    truncated = true
                }
            } else {
                malformed++
            }
            currentName = null
            currentLines = mutableListOf()
        }

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            when {
                line.startsWith("_S ") || line == "_S" -> {
                    if (inSection) flush()
                    sections++
                    inSection = normalizeDiscId(line.substring(2).trim()) == wanted
                }
                !inSection -> continue
                line.startsWith("_G ") -> title = line.substring(3).trim().take(MAX_NAME_CHARS)
                line.startsWith("_C0") || line.startsWith("_C1") || line.startsWith("_C2") -> {
                    flush()
                    currentEnabled = line[2] != '0'
                    currentName = line.substring(3).trim()
                        .ifBlank { "Cheat ${cheats.size + 1}" }
                        .take(MAX_NAME_CHARS)
                }
                line.startsWith("_L ") || line.startsWith("_L\t") -> {
                    if (currentName == null) { malformed++; continue }
                    val normalized = normalizeCodeLine(line.substring(3))
                    if (normalized == null) { malformed++; continue }
                    if (currentLines.size >= MAX_LINES_PER_CHEAT ||
                        totalLines >= MAX_TOTAL_LINES
                    ) {
                        truncated = true
                        continue
                    }
                    currentLines += normalized
                    totalLines++
                }
                // _M master lines and comments are not executable CWCheat
                // writes in this format; count them as skipped, not fatal.
                else -> malformed++
            }
        }
        if (inSection) flush()
        return ImportResult(wanted, title, cheats, sections, malformed, truncated)
    }

    /** Parses a PPSSPP per-game cheat .ini (same CWCheat line format). */
    fun parseIni(text: String, discId: String): List<Cheat> {
        // An .ini holds a single game; accept it with or without the _S
        // header by synthesizing the section when it is missing.
        val hasSection = text.lineSequence().any { it.trimStart().startsWith("_S ") }
        val effective = if (hasSection) text else "_S $discId\n$text"
        return parseDatabase(effective, discId).cheats
    }

    fun serializeIni(discId: String, gameTitle: String, cheats: List<Cheat>): String =
        buildString {
            append("_S ").append(normalizeDiscId(discId) ?: discId).append('\n')
            if (gameTitle.isNotBlank()) append("_G ").append(gameTitle).append('\n')
            cheats.take(MAX_CHEATS).forEach { cheat ->
                append(if (cheat.enabled) "_C1 " else "_C0 ").append(cheat.name).append('\n')
                cheat.lines.take(MAX_LINES_PER_CHEAT).forEach { append(it).append('\n') }
            }
        }

    /**
     * Re-import merge: imported cheats replace same-name/same-code ones,
     * the user's on/off choices survive, and manual cheats that are not
     * in the database are kept. Nothing is duplicated.
     */
    fun merge(existing: List<Cheat>, imported: List<Cheat>): List<Cheat> {
        val existingByKey = existing.associateBy { it.key() }
        val importedKeys = imported.map { it.key() }.toSet()
        val merged = imported.map { cheat ->
            existingByKey[cheat.key()]?.let { cheat.copy(enabled = it.enabled) } ?: cheat
        }
        val manual = existing.filter { it.key() !in importedKeys }
        return (merged + manual).take(MAX_CHEATS)
    }

    /** Manual cheat from pasted CWCheat lines; null when no valid line. */
    fun manualCheat(name: String, codeText: String): Cheat? {
        val lines = mutableListOf<String>()
        for (rawLine in codeText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val body = if (line.startsWith("_L ")) line.substring(3) else line
            val normalized = normalizeCodeLine(body) ?: return null
            lines += normalized
            if (lines.size > MAX_LINES_PER_CHEAT) return null
        }
        if (lines.isEmpty()) return null
        return Cheat(
            name.trim().ifBlank { "Cheat manual" }.take(MAX_NAME_CHARS),
            enabled = true,
            lines = lines
        )
    }

    /** "0x20001000 0x00000001" -> "_L 0x20001000 0x00000001", or null. */
    fun normalizeCodeLine(body: String): String? {
        val parts = body.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (parts.size != 2) return null
        val address = normalizeHex(parts[0]) ?: return null
        val value = normalizeHex(parts[1]) ?: return null
        return "_L $address $value"
    }

    private fun normalizeHex(token: String): String? {
        if (!HEX_TOKEN.matches(token)) return null
        val digits = token.removePrefix("0x").removePrefix("0X")
            .uppercase().padStart(8, '0')
        return "0x$digits"
    }

    // ---- per-game storage -------------------------------------------------

    fun load(cheatsDir: File, discId: String): List<Cheat> {
        val file = File(cheatsDir, iniFileName(discId))
        if (!file.isFile || file.length() > MAX_DATABASE_BYTES) return emptyList()
        return runCatching {
            parseIni(decodeDatabase(file.readBytes()), discId)
        }.getOrDefault(emptyList())
    }

    /** Atomic write so a crash mid-save never corrupts the cheat list. */
    fun save(cheatsDir: File, discId: String, gameTitle: String, cheats: List<Cheat>): Boolean =
        runCatching {
            if (!cheatsDir.isDirectory && !cheatsDir.mkdirs()) return false
            val target = File(cheatsDir, iniFileName(discId))
            val temp = File(cheatsDir, iniFileName(discId) + "." + System.nanoTime() + ".tmp")
            temp.writeText(serializeIni(discId, gameTitle, cheats), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            true
        }.getOrDefault(false)
}
