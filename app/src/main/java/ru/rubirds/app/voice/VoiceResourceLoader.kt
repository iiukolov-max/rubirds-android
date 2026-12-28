package ru.rubirds.app.voice

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Loads editable voice dictionary resources from app/src/main/assets/voice/.
 */
object VoiceResourceLoader {

    private val json = Json { ignoreUnknownKeys = true }

    fun loadAliases(context: Context): Map<String, List<String>> = runCatching {
        val raw = context.assets.open("voice/voice_species_aliases.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val obj = json.parseToJsonElement(raw).jsonObject
        obj.entries.associate { (k, v) ->
            k to v.jsonArray.mapNotNull { el -> el.jsonPrimitive.content.takeIf { it.isNotBlank() } }
        }
    }.getOrDefault(emptyMap())

    fun loadRecognitionErrors(context: Context): Map<String, String> = runCatching {
        val raw = context.assets.open("voice/voice_recognition_errors.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val obj = json.parseToJsonElement(raw).jsonObject
        obj.entries.associate { (k, v) -> k to v.jsonPrimitive.content }
    }.getOrDefault(emptyMap())
}
