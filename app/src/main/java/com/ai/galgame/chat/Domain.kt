package com.ai.galgame.chat

import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()
fun now(): Long = System.currentTimeMillis()

enum class Role { USER, ASSISTANT }
enum class MessageState { COMPLETE, GENERATING, STOPPED, FAILED }
enum class OptionState { NONE, GENERATING, COMPLETE, FAILED, STOPPED }
enum class Protocol { OPENAI, GEMINI, ANTHROPIC }
enum class SearchService { TAVILY, BRAVE, EXA }

data class Character(
    val id: String = newId(),
    val name: String,
    val prompt: String,
    val proactive: Boolean = false,
    val time: String = "19:00",
    val contextual: Boolean = false,
    val created: Long = now(),
    val updated: Long = now(),
)

data class Conversation(
    val id: String = newId(),
    val characterId: String,
    val title: String,
    val messages: List<Message> = emptyList(),
    val summary: String = "",
    val summarizedCount: Int = 0,
    val sourceId: String? = null,
    val branchMessageId: String? = null,
    val providerId: String? = null,
    val optionsProviderId: String? = null,
    val created: Long = now(),
    val updated: Long = now(),
)

data class Message(
    val id: String = newId(),
    val role: Role,
    val text: String = "",
    val attachments: List<Attachment> = emptyList(),
    val state: MessageState = MessageState.COMPLETE,
    val options: List<String> = emptyList(),
    val optionState: OptionState = OptionState.NONE,
    val sources: List<Source> = emptyList(),
    val error: String = "",
    val proactive: Boolean = false,
    val time: Long = now(),
    val optionError: String = "",
    val reasoningSummary: String? = null,
    val reasoningDurationMs: Long? = null,
)

data class CharacterMemory(
    val id: String = newId(),
    val characterId: String,
    val text: String,
    val category: String = "",
    val source: String = "",
    val pending: Boolean = false,
    val updated: Long = now(),
)

data class Provider(
    val id: String = newId(),
    val name: String,
    val protocol: Protocol,
    val endpoint: String,
    val model: String,
    val params: ModelParams = ModelParams(),
    val modalities: Set<String> = setOf("image"),
    val contextLimit: Int = 32000,
    val reasoningEffort: String? = null,
)

data class ModelCapability(
    val vendor: String,
    val displayName: String,
    val apiId: String,
    val inputModalities: Set<String>,
    val outputModalities: Set<String>,
    val reasoningSupported: Boolean,
    val efforts: List<String>,
    val defaultEffort: String?,
    val adjustable: Boolean,
    val canDisable: Boolean,
    val parameter: String?,
)

data class ReasoningConfig(val parameter: String, val effort: String)
data class RemoteModel(val id: String, val displayName: String = id)

data class ModelParams(
    val temperature: Double? = null,
    val topP: Double? = null,
    val maxTokens: Int? = null,
    val frequencyPenalty: Double? = null,
    val presencePenalty: Double? = null,
    val stop: List<String> = emptyList(),
    val seed: Int? = null,
    val extra: String = "{}",
)

data class SearchConfig(
    val service: SearchService,
    val endpoint: String,
    val extra: String = "{}",
    val enabled: Boolean = true,
)

data class Settings(
    val defaultProviderId: String? = null,
    val optionsProviderId: String? = null,
    val preferredSearch: SearchService? = null,
    val searchEnabled: Boolean = false,
    val proactive: Boolean = false,
    val extractMemories: Boolean = true,
)

data class Attachment(val id: String, val name: String, val mime: String, val size: Long)
data class Source(val title: String, val url: String, val snippet: String)

data class Library(
    val characters: List<Character> = emptyList(),
    val conversations: List<Conversation> = emptyList(),
    val memories: List<CharacterMemory> = emptyList(),
    val providers: List<Provider> = emptyList(),
    val searches: List<SearchConfig> = emptyList(),
    val settings: Settings = Settings(),
) {
    private fun provider(id: String?) = providers.firstOrNull { it.id == id }

    fun providerFor(conversation: Conversation): Provider? = provider(conversation.providerId)
        ?: provider(settings.defaultProviderId) ?: providers.firstOrNull()

    fun optionsFor(conversation: Conversation): Provider? = provider(conversation.optionsProviderId)
        ?: provider(settings.optionsProviderId) ?: providerFor(conversation)
}

data class Generation(
    val conversationId: String,
    val messageId: String,
    val stage: String,
    val preview: String = "",
)
