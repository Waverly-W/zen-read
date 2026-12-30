package com.zenread.data.ai.attribution

import com.zenread.data.ai.ChatClient
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.ChatOptions
import com.zenread.data.tts.roles.AttributionException
import com.zenread.data.tts.roles.AttributionReply
import com.zenread.data.tts.roles.AttributionRequest
import com.zenread.data.tts.roles.DialogueAttributor
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** Asks the default chat model configured in Settings › AI who speaks each line of dialogue. */
@Singleton
internal class AiDialogueAttributor @Inject constructor(private val chat: ChatClient) : DialogueAttributor {
    override val available: Flow<Boolean> = chat.isConfigured

    override suspend fun attribute(request: AttributionRequest): AttributionReply {
        val answer = try {
            chat.complete(AttributionPrompts.messages(request), ChatOptions(temperature = 0.2))
        } catch (e: ChatException) {
            throw AttributionException(permanent = e.kind in PERMANENT, "AI ${e.kind}")
        }
        return AttributionPrompts.parse(answer, request.lines.size)
            ?: throw AttributionException(permanent = false, "Unusable reply")
    }

    private companion object {
        /** Nothing changes by asking again: the reader has to fix the provider first. */
        val PERMANENT = setOf(
            ChatException.Kind.NOT_CONFIGURED,
            ChatException.Kind.AUTH,
            ChatException.Kind.BAD_REQUEST,
            ChatException.Kind.UNSUPPORTED,
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AttributionModule {
    @Binds
    abstract fun dialogueAttributor(impl: AiDialogueAttributor): DialogueAttributor
}
