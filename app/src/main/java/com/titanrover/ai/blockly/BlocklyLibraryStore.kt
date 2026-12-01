package com.titanrover.ai.blockly

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class BlocklyLibraryStore(context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(context.filesDir, "blockly_library.json")

    private val _savedPrograms = MutableStateFlow(load())
    val savedPrograms: StateFlow<List<BlocklyProgram>> = _savedPrograms.asStateFlow()

    fun saveProgram(program: BlocklyProgram) {
        val clean = program.copy(isPremade = false)
        val updated = (_savedPrograms.value.filterNot { it.id == clean.id } + clean)
        _savedPrograms.value = updated
        persist(updated)
    }

    fun deleteProgram(id: String) {
        val updated = _savedPrograms.value.filterNot { it.id == id }
        _savedPrograms.value = updated
        persist(updated)
    }

    private fun persist(list: List<BlocklyProgram>) {
        try {
            file.writeText(json.encodeToString(list))
        } catch (_: Exception) {
        }
    }

    private fun load(): List<BlocklyProgram> {
        return try {
            if (file.exists()) json.decodeFromString<List<BlocklyProgram>>(file.readText()) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }
}
