package com.omnicore.emulator.ui.psp

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.omnicore.emulator.core.psp.PSPCheats
import com.omnicore.emulator.core.psp.PSPContentDetector
import com.omnicore.emulator.core.psp.PSPRomPreparer
import com.omnicore.emulator.model.GameEntry
import com.omnicore.emulator.model.ConsoleSystem
import com.omnicore.emulator.storage.PSPStorage
import com.omnicore.emulator.ui.components.SettingsPage
import com.omnicore.emulator.ui.theme.systemAccent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Per-game CWCheat management outside the game (Alpha 9). The disc id
 * is read from the game content without starting a session (cached
 * image first, manual id as fallback, preparing the cache only when
 * needed); the working list is the same PPSSPP-compatible
 * `psp/cheats/<DISCID>.ini` the runtime applies on game start, so
 * toggles here take effect the next time the game opens.
 */
@Composable
fun PSPCheatsScreen(game: GameEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var discId by remember { mutableStateOf<String?>(null) }
    var gameTitle by remember { mutableStateOf("") }
    var cheats by remember { mutableStateOf<List<PSPCheats.Cheat>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var manualIdInput by remember { mutableStateOf("") }
    var showManualCheat by remember { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<Int?>(null) }

    fun cheatsDir(): File = File(File(context.filesDir, "psp"), "cheats")

    // Alpha 12: serialize saves so rapid toggles cannot interleave
    // writes or lose the newest state; surface failures in the UI.
    val persistDispatcher = remember { Dispatchers.IO.limitedParallelism(1) }

    fun persist(next: List<PSPCheats.Cheat>) {
        val id = discId ?: return
        cheats = next
        val title = gameTitle
        scope.launch(persistDispatcher) {
            val ok = PSPCheats.save(cheatsDir(), id, title, next)
            if (!ok) {
                withContext(Dispatchers.Main) {
                    message = "Não consegui salvar a lista de cheats. Tente de novo."
                }
            }
        }
    }

    LaunchedEffect(game.id) {
        val resolved = withContext(Dispatchers.IO) {
            resolveDiscId(context, game)
        }
        discId = resolved
        if (resolved != null) {
            val loaded = withContext(Dispatchers.IO) {
                val title = readIniTitle(cheatsDir(), resolved)
                title to PSPCheats.load(cheatsDir(), resolved)
            }
            gameTitle = loaded.first
            cheats = loaded.second
        }
        loading = false
    }

    val databasePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val id = discId
        if (uri == null || id == null) return@rememberLauncherForActivityResult
        scope.launch {
            message = "Importando cheat.db…"
            val currentTitle = gameTitle
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(PSPCheats.MAX_DATABASE_BYTES + 1)
                        var total = 0
                        while (total < buffer.size) {
                            val read = input.read(buffer, total, buffer.size - total)
                            if (read < 0) break
                            total += read
                        }
                        require(total <= PSPCheats.MAX_DATABASE_BYTES) {
                            "cheat.db maior que ${PSPCheats.MAX_DATABASE_BYTES / (1024 * 1024)} MB."
                        }
                        buffer.copyOf(total)
                    } ?: error("Não foi possível abrir o arquivo escolhido.")
                    val result = PSPCheats.parseDatabase(PSPCheats.decodeDatabase(bytes), id)
                    if (result.cheats.isEmpty()) {
                        null to "Nenhum cheat para $id nesse arquivo " +
                            "(${result.sectionsSeen} jogos no banco). Confira a região do jogo."
                    } else {
                        withContext(persistDispatcher) {
                            val existing = PSPCheats.load(cheatsDir(), id)
                            val merged = PSPCheats.merge(existing, result.cheats)
                            val title = result.gameTitle.ifBlank { currentTitle }
                            val saved = PSPCheats.save(cheatsDir(), id, title, merged)
                            if (!saved) {
                                null to "Não consegui salvar os cheats importados para $id. Tente de novo."
                            } else {
                                (title to merged) to buildString {
                                    append("${result.cheats.size} cheats importados para $id")
                                    if (result.malformedLines > 0) {
                                        append(" (${result.malformedLines} linhas inválidas ignoradas)")
                                    }
                                    if (result.truncated) append(" — lista truncada no limite de segurança")
                                    append(". Ligue os que quiser; valem na próxima abertura do jogo.")
                                }
                            }
                        }
                    }
                }
            }
            outcome.onSuccess { (loaded, text) ->
                if (loaded != null) {
                    gameTitle = loaded.first
                    cheats = loaded.second
                }
                message = text
            }.onFailure {
                message = it.message ?: "Falha ao importar o cheat.db."
            }
        }
    }

    SettingsPage(
        title = "Cheats (CWCheat)",
        subtitle = game.title,
        accent = systemAccent(ConsoleSystem.PSP),
        badge = "PSP",
        onBack = onBack
    ) {
        when {
            loading -> item {
                Text(
                    "Lendo o ID do jogo no conteúdo… " +
                        "Na primeira vez isso pode preparar o cache do jogo e demorar um pouco."
                )
            }
                discId == null -> item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Não consegui ler o ID deste jogo no conteúdo. " +
                            "Informe o ID exato (com a região certa) para usar cheats."
                    )
                    OutlinedTextField(
                        value = manualIdInput,
                        onValueChange = { manualIdInput = it },
                        singleLine = true,
                        label = { Text("ID do jogo") },
                        placeholder = { Text("Ex.: ULUS-12345") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val normalized = PSPCheats.normalizeDiscId(manualIdInput)
                            if (normalized == null) {
                                message = "ID inválido. Use o formato ULUS-12345."
                            } else {
                                context.getSharedPreferences("psp_cheats", Context.MODE_PRIVATE)
                                    .edit()
                                    .putString("disc_id_${game.id}", normalized)
                                    .apply()
                                discId = normalized
                                scope.launch(Dispatchers.IO) {
                                    val loaded = readIniTitle(cheatsDir(), normalized) to
                                        PSPCheats.load(cheatsDir(), normalized)
                                    withContext(Dispatchers.Main) {
                                        gameTitle = loaded.first
                                        cheats = loaded.second
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Salvar ID") }
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            else -> {
                    item {
                        Text(
                            buildString {
                                append("Jogo: ").append(discId)
                                if (gameTitle.isNotBlank()) append(" • ").append(gameTitle)
                                append("\n")
                                append(
                                    if (cheats.isEmpty()) {
                                        "Nenhum cheat ainda. Importe seu cheat.db ou adicione um manual."
                                    } else {
                                        "${cheats.count { it.enabled }} de ${cheats.size} cheats ligados. " +
                                            "Ligar/desligar vale na próxima abertura do jogo."
                                    }
                                )
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    itemsIndexed(cheats) { index, cheat ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = cheat.enabled,
                                onCheckedChange = { checked ->
                                    persist(
                                        cheats.mapIndexed { i, item ->
                                            if (i == index) item.copy(enabled = checked) else item
                                        }
                                    )
                                }
                            )
                            Text(
                                cheat.name,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            TextButton(onClick = { pendingRemoval = index }) {
                                Text("Remover")
                            }
                        }
                    }
                    item {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 8.dp)
                        ) {
                            Button(
                                onClick = { databasePicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Importar cheat.db") }
                            Button(
                                onClick = { showManualCheat = true },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Adicionar cheat manual") }
                            message?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

    pendingRemoval?.let { index ->
        val cheat = cheats.getOrNull(index)
        if (cheat == null) {
            pendingRemoval = null
        } else {
            AlertDialog(
                onDismissRequest = { pendingRemoval = null },
                title = { Text("Remover cheat?") },
                text = { Text(cheat.name) },
                confirmButton = {
                    TextButton(onClick = {
                        persist(cheats.filterIndexed { i, _ -> i != index })
                        pendingRemoval = null
                    }) { Text("Remover") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingRemoval = null }) { Text("Cancelar") }
                }
            )
        }
    }

    if (showManualCheat) {
        var name by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualCheat = false },
            title = { Text("Cheat manual (CWCheat)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text("Nome do cheat") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("Código") },
                        placeholder = { Text("_L 0x20001000 0x00000001") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cheat = PSPCheats.manualCheat(name, code)
                    if (cheat == null) {
                        message = "Código inválido. Use linhas _L 0xADDR 0xVALOR."
                    } else {
                        persist(cheats + cheat)
                        message = "Cheat adicionado e ligado. Vale na próxima abertura do jogo."
                    }
                    showManualCheat = false
                }) { Text("Adicionar") }
            },
            dismissButton = {
                TextButton(onClick = { showManualCheat = false }) { Text("Cancelar") }
            }
        )
    }
}

/**
 * Disc id without a session: the already-cached image when present,
 * then the id the user typed before, and only then preparing the
 * cache (the same copy the runtime would make on game start).
 */
private fun resolveDiscId(context: Context, game: GameEntry): String? {
    val paths = runCatching { PSPStorage.prepare(context) }.getOrNull() ?: return manualDiscId(context, game)
    val extension = game.fileName.substringAfterLast('.', "").lowercase()
    val cached = File(paths.roms, "${PSPStorage.safeGameKey(game.id)}.$extension")
    if (cached.isFile && cached.length() > 0L) {
        PSPContentDetector.readDiscId(cached)?.let { return it }
    }
    manualDiscId(context, game)?.let { return it }
    val prepared = PSPRomPreparer.prepare(context, game, paths).getOrNull() ?: return null
    return PSPContentDetector.readDiscId(prepared)
}

private fun manualDiscId(context: Context, game: GameEntry): String? =
    context.getSharedPreferences("psp_cheats", Context.MODE_PRIVATE)
        .getString("disc_id_${game.id}", null)
        ?.let { PSPCheats.normalizeDiscId(it) }

/** Keeps the `_G` title from an existing cheat file across saves. */
private fun readIniTitle(cheatsDir: File, discId: String): String {
    val file = File(cheatsDir, PSPCheats.iniFileName(discId))
    if (!file.isFile) return ""
    return runCatching {
        file.bufferedReader().useLines { lines ->
            lines.firstOrNull { it.trimStart().startsWith("_G ") }
                ?.trim()?.substring(3)?.trim().orEmpty()
        }
    }.getOrDefault("")
}
