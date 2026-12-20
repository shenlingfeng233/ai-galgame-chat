package com.ai.galgame.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object ModelCatalog {
    @Volatile private var cached: List<ModelCapability>? = null

    fun load(context: Context): List<ModelCapability> = cached ?: synchronized(this) {
        cached ?: context.assets.open("reasoning_effort_models.json").bufferedReader(Charsets.UTF_8).use { reader ->
            JSONArray(reader.readText()).let { array ->
                buildList {
                    for (index in 0 until array.length()) {
                        val model = array.optJSONObject(index) ?: continue
                        val apiId = model.optString("api_id").trim()
                        if (apiId.isBlank()) continue
                        add(ModelCapability(
                            vendor = model.optString("vendor").trim(),
                            displayName = model.optString("model").ifBlank { apiId },
                            apiId = apiId,
                            inputModalities = model.stringSet("input_modalities"),
                            outputModalities = model.stringSet("output_modalities"),
                            reasoningSupported = model.optBoolean("reasoning_supported"),
                            efforts = model.stringList("efforts"),
                            defaultEffort = model.optString("default").takeIf { model.has("default") && it != "null" },
                            adjustable = model.optBoolean("adjustable"),
                            canDisable = model.optBoolean("can_disable"),
                            parameter = model.optString("param").takeIf { model.has("param") && it != "null" },
                        ))
                    }
                }.distinctBy { it.vendor.lowercase() to it.apiId.lowercase() }.also { cached = it }
            }
        }
    }

    fun find(models: List<ModelCapability>, model: String): ModelCapability? {
        val id = model.trim()
        if (id.isBlank()) return null

        val matches = models.filter { id.contains(it.apiId, ignoreCase = true) }
        val longestMatchLength = matches.maxOfOrNull { it.apiId.length } ?: return null
        return matches.singleOrNull { it.apiId.length == longestMatchLength }
    }

    fun capability(provider: Provider): ModelCapability? = find(cached.orEmpty(), provider.model)

    fun attachmentModalities(capability: ModelCapability): Set<String> = capability.inputModalities.mapNotNullTo(mutableSetOf()) {
        when (it.lowercase()) {
            "image" -> "image"
            "file", "pdf" -> "pdf"
            "audio" -> "audio"
            "video" -> "video"
            else -> null
        }
    }

    fun reasoningConfig(provider: Provider, capability: ModelCapability? = capability(provider)): ReasoningConfig? {
        capability ?: return null
        val parameter = capability.parameter ?: return null
        if (!capability.reasoningSupported) return null
        val effort = provider.reasoningEffort?.takeIf { it in capability.selectableEfforts }
            ?: return capability.defaultEffort?.takeIf { capability.adjustable && it in capability.selectableEfforts }
                ?.let { ReasoningConfig(parameter, it) }
        return ReasoningConfig(parameter, effort)
    }

    private fun JSONObject.stringList(name: String): List<String> = optJSONArray(name)?.let { array ->
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.orEmpty()

    private fun JSONObject.stringSet(name: String) = stringList(name).toSet()
}

internal val ModelCapability.selectableEfforts: List<String>
    get() = if (!reasoningSupported || parameter.isNullOrBlank()) emptyList() else buildList {
        if (canDisable) add("none")
        if (adjustable) addAll(efforts.filterNot { it == "none" })
        else if (canDisable) addAll(listOf(efforts.firstOrNull { it != "none" } ?: "enabled"))
    }
