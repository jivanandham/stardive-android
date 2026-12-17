package dev.stardive.model

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import dev.stardive.actions.ActionLineParser
import dev.stardive.actions.ActionPrompt
import dev.stardive.protocol.ActionModel
import dev.stardive.protocol.ModelEvent
import dev.stardive.protocol.ModelRequest
import dev.stardive.protocol.ModelTiming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * An ActionModel running fully on the phone with LiteRT-LM, the runtime behind Google AI Edge
 * Gallery. Load any .litertlm model the Gallery runs; a multimodal Gemma (Gemma 4, or
 * Gemma 3n) can also read the screenshot.
 *
 * Every request is a fresh conversation: the history the model needs is in the prompt, as with
 * the hosted models on iOS, and a long chat would only grow the prefill. The reply streams
 * through ActionLineParser, so the first action runs as soon as its line is complete.
 *
 * One generation runs at a time. A new request waits for the previous conversation to close,
 * which happens as soon as the agent loop stops reading it.
 */
class GemmaActionModel private constructor(
    private val engine: Engine,
    override val name: String,
    private val acceptsImages: Boolean,
) : ActionModel, AutoCloseable {

    private val busy = Mutex()

    override fun actions(request: ModelRequest): Flow<ModelEvent> = flow {
        busy.withLock {
            val started = System.nanoTime()
            fun ms() = (System.nanoTime() - started) / 1e6
            val image = request.observation.jpeg?.takeIf { acceptsImages }
            val config = ConversationConfig(
                systemInstruction = Contents.of(ActionPrompt.system(withScreenshot = image != null)),
                // Near-greedy: action lines should be the most likely ones, not creative ones.
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.1),
            )
            var firstToken = -1.0
            var firstAction = -1.0
            engine.createConversation(config).use { conversation ->
                val parts = buildList<Content> {
                    if (image != null) add(Content.ImageBytes(image))
                    add(Content.Text(ActionPrompt.userText(request)))
                }
                val parser = ActionLineParser()
                var soFar = ""
                conversation.sendMessageAsync(Contents.of(*parts.toTypedArray())).collect { message ->
                    val text = message.toString()
                    // Chunks are deltas; tolerate a runtime that sends the whole reply so far instead.
                    val delta = if (soFar.isNotEmpty() && text.startsWith(soFar)) text.substring(soFar.length) else text
                    soFar += delta
                    if (firstToken < 0 && delta.isNotEmpty()) firstToken = ms()
                    for (action in parser.feed(delta)) {
                        if (firstAction < 0) firstAction = ms()
                        emit(ModelEvent.ActionEvent(action))
                    }
                }
                for (action in parser.finish()) {
                    if (firstAction < 0) firstAction = ms()
                    emit(ModelEvent.ActionEvent(action))
                }
            }
            emit(ModelEvent.Finished(ModelTiming(firstToken, firstAction, ms())))
        }
    }.flowOn(Dispatchers.Default)

    override fun close() = engine.close()

    companion object {
        /**
         * Loads a model. Takes several seconds (up to ~10 s on first load), so call it off the
         * main thread. GPU is much faster for Gemma; fall back to CPU if a phone's GPU driver
         * refuses the model.
         */
        suspend fun load(
            modelPath: String,
            cacheDir: String,
            useGpu: Boolean = true,
            acceptsImages: Boolean = true,
        ): GemmaActionModel = withContext(Dispatchers.IO) {
            val backend = if (useGpu) Backend.GPU() else Backend.CPU()
            val engine = Engine(
                EngineConfig(
                    modelPath = modelPath,
                    backend = backend,
                    // Only multimodal models have a vision encoder; leave it unset otherwise.
                    visionBackend = if (acceptsImages) Backend.GPU() else null,
                    // A screenshot plus 80 elements and a history fits comfortably.
                    maxNumTokens = 4096,
                    cacheDir = cacheDir,
                ),
            )
            engine.initialize()
            GemmaActionModel(engine, modelPath.substringAfterLast('/'), acceptsImages)
        }
    }
}
