package com.zenread.data.ai.settings

import com.zenread.data.ai.chat.ModelRef
import com.zenread.data.ai.provider.ProviderConfig
import com.zenread.data.ai.provider.ProviderKind
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiSettingsTest {
    private val deepSeek = ProviderConfig("ds", "DeepSeek", ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1", models = listOf("deepseek-chat"))
    private val siliconFlow = ProviderConfig(
        "sf", "SiliconFlow", ProviderKind.OPENAI_COMPATIBLE, "https://api.siliconflow.cn/v1",
        embeddingModels = listOf("BAAI/bge-m3"),
    )
    private val anthropic = ProviderConfig("an", "Anthropic", ProviderKind.ANTHROPIC, "https://api.anthropic.com", models = listOf("claude"))
    private val base = AiSettings(providers = listOf(deepSeek, siliconFlow, anthropic))

    @Test
    fun `chat and embedding models can come from different providers`() {
        val settings = base
            .withModel(ModelRole.CHAT, ModelRef("ds", "deepseek-chat"))
            .withModel(ModelRole.EMBEDDING, ModelRef("sf", "BAAI/bge-m3"))
        assertEquals(ModelRef("ds", "deepseek-chat"), settings.resolvedChatModel)
        assertEquals(ModelRef("sf", "BAAI/bge-m3"), settings.resolvedEmbeddingModel)
    }

    @Test
    fun `a typed model name is added to its provider's list for that role only`() {
        val settings = base.withModel(ModelRole.EMBEDDING, ModelRef("ds", "  my-embed  "))
        assertEquals(ModelRef("ds", "my-embed"), settings.embeddingModel)
        assertEquals(listOf("my-embed"), settings.provider("ds")!!.embeddingModels)
        assertEquals(listOf("deepseek-chat"), settings.provider("ds")!!.models)
        // Picking an already listed model does not duplicate it.
        val again = settings.withModel(ModelRole.EMBEDDING, ModelRef("ds", "my-embed"))
        assertEquals(listOf("my-embed"), again.provider("ds")!!.embeddingModels)
    }

    @Test
    fun `clearing or a blank name unsets the model`() {
        val set = base.withModel(ModelRole.EMBEDDING, ModelRef("sf", "BAAI/bge-m3"))
        assertNull(set.withModel(ModelRole.EMBEDDING, null).embeddingModel)
        assertNull(set.withModel(ModelRole.EMBEDDING, ModelRef("sf", " ")).embeddingModel)
        assertEquals(set.providers, set.withModel(ModelRole.EMBEDDING, null).providers)
    }

    @Test
    fun `embedding providers leave out Anthropic and disabled providers`() {
        val settings = base.copy(providers = base.providers.map { if (it.id == "sf") it.copy(enabled = false) else it })
        assertEquals(listOf("ds"), settings.embeddingProviders.map { it.id })
        assertEquals(listOf("ds", "an"), settings.chatProviders.map { it.id })
        // An embedding pick on a provider without an embeddings API never resolves.
        assertNull(base.copy(embeddingModel = ModelRef("an", "x")).resolvedEmbeddingModel)
    }

    @Test
    fun `provider kind still serializes by name`() {
        val json = Json.encodeToString(ProviderKind.serializer(), ProviderKind.ANTHROPIC)
        assertEquals("\"ANTHROPIC\"", json)
        assertEquals(ProviderKind.GEMINI, Json.decodeFromString(ProviderKind.serializer(), "\"GEMINI\""))
    }
}
