package com.example.llamacppondevice.llama.internal

import android.content.Context
import android.util.Log
import com.example.llamacppondevice.llama.InferenceEngine
import com.example.llamacppondevice.llama.UnsupportedArchitectureException
import com.example.llamacppondevice.llama.internal.InferenceEngineImpl.Companion.getInstance
import dalvik.annotation.optimization.FastNative
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * JNI wrapper for the llama.cpp library providing Android-friendly access to large language models.
 *
 * This class implements a singleton pattern for managing the lifecycle of a single LLM instance.
 * All operations are executed on a dedicated single-threaded dispatcher to ensure thread safety
 * with the underlying C++ native code.
 *
 * The typical usage flow is:
 * 1. Get instance via [getInstance]
 * 2. Load a model with [loadModel]
 * 3. Send prompts with [sendUserPrompt]
 * 4. Generate responses as token streams
 * 5. Perform [cleanUp] when done with a model
 * 6. Properly [destroy] when completely done
 *
 * State transitions are managed automatically and validated at each operation.
 *
 * @see ai_chat.cpp for the native implementation details
 */
internal class InferenceEngineImpl private constructor(
    private val nativeLibDir: String
) : InferenceEngine {

    companion object {
        private val TAG = InferenceEngineImpl::class.java.simpleName
        private const val TOKEN_BATCH_WINDOW_MS = 48L
        private const val TOKEN_BATCH_MAX_CHARS = 12

        @Volatile
        private var instance: InferenceEngine? = null

        /**
         * Create or obtain [InferenceEngineImpl]'s single instance.
         *
         * @param Context for obtaining native library directory
         * @throws IllegalArgumentException if native library path is invalid
         * @throws UnsatisfiedLinkError if library failed to load
         */
        internal fun getInstance(context: Context) =
            instance ?: synchronized(this) {
                val nativeLibDir = context.applicationInfo.nativeLibraryDir
                require(nativeLibDir.isNotBlank()) { "Expected a valid native library path!" }

                try {
                    Log.i(TAG, "Instantiating InferenceEngineImpl,,,")
                    InferenceEngineImpl(nativeLibDir).also { instance = it }
                } catch (e: UnsatisfiedLinkError) {
                    Log.e(TAG, "Failed to load native library from $nativeLibDir", e)
                    throw e
                }
            }
    }

    /**
     * JNI methods
     * @see ai_chat.cpp
     */
    @FastNative
    private external fun init(nativeLibDir: String)

    @FastNative
    private external fun load(modelPath: String): Int

    @FastNative
    private external fun getModelLoadProgressNative(): Int

    @FastNative
    private external fun prepare(chatTemplateOverride: String?, thinkingEnabled: Boolean): Int

    @FastNative
    private external fun isThinkingControlSupportedNative(): Boolean

    @FastNative
    private external fun setThinkingEnabledNative(enabled: Boolean): Int

    @FastNative
    private external fun updateSamplingConfigNative(
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float
    ): Int

    @FastNative
    private external fun systemInfo(): String

    @FastNative
    private external fun benchModel(pp: Int, tg: Int, pl: Int, nr: Int): String

    @FastNative
    private external fun processSystemPrompt(systemPrompt: String): Int

    private external fun processUserPrompt(userPrompt: String, predictLength: Int): Int

    @FastNative
    private external fun generateNextToken(): String?

    @FastNative
    private external fun requestGenerationCancelNative(cancelled: Boolean): Int

    @FastNative
    private external fun resetConversationNative(): Int

    @FastNative
    private external fun unload()

    @FastNative
    private external fun shutdown()

    private val _state =
        MutableStateFlow<InferenceEngine.State>(InferenceEngine.State.Uninitialized)
    override val state: StateFlow<InferenceEngine.State> = _state.asStateFlow()

    private var _readyForSystemPrompt = false
    @Volatile
    private var _cancelGeneration = false
    @Volatile
    private var _thinkingControlSupported = false
    @Volatile
    private var _samplingConfig = SamplingConfigState()

    /**
     * Single-threaded coroutine dispatcher & scope for LLama asynchronous operations
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val llamaDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val llamaScope = CoroutineScope(llamaDispatcher + SupervisorJob())

    init {
        llamaScope.launch {
            try {
                check(_state.value is InferenceEngine.State.Uninitialized) {
                    "Cannot load native library in ${_state.value.javaClass.simpleName}!"
                }
                _state.value = InferenceEngine.State.Initializing
                Log.i(TAG, "Loading native library...")
                System.loadLibrary("ai-chat")
                init(nativeLibDir)
                _state.value = InferenceEngine.State.Initialized
                Log.i(TAG, "Native library loaded! System info: \n${systemInfo()}")

            } catch (e: Exception) {
                Log.e(TAG, "Failed to load native library", e)
                throw e
            }
        }
    }

    /**
     * Load the LLM
     */
    override suspend fun loadModel(
        pathToModel: String,
        chatTemplateOverride: String?,
        thinkingEnabled: Boolean
    ) =
        withContext(llamaDispatcher) {
            check(_state.value is InferenceEngine.State.Initialized) {
                "Cannot load model in ${_state.value.javaClass.simpleName}!"
            }

            try {
                Log.i(TAG, "Checking access to model file... \n$pathToModel")
                File(pathToModel).let {
                    require(it.exists()) { "File not found" }
                    require(it.isFile) { "Not a valid file" }
                    require(it.canRead()) { "Cannot read file" }
                }

                Log.i(TAG, "Loading model... \n$pathToModel")
                _readyForSystemPrompt = false
                _state.value = InferenceEngine.State.LoadingModel
                load(pathToModel).let {
                    // TODO-han.yin: find a better way to pass other error codes
                    if (it != 0) throw UnsupportedArchitectureException()
                }
                prepare(chatTemplateOverride, thinkingEnabled).let {
                    if (it != 0) throw IOException("Failed to prepare resources")
                }
                applySamplingConfigNative(_samplingConfig)
                _thinkingControlSupported = isThinkingControlSupportedNative()
                Log.i(TAG, "Model loaded!")
                _readyForSystemPrompt = true

                _cancelGeneration = false
                _state.value = InferenceEngine.State.ModelReady
            } catch (e: Exception) {
                Log.e(TAG, (e.message ?: "Error loading model") + "\n" + pathToModel, e)
                _state.value = InferenceEngine.State.Error(e)
                throw e
            }
        }

    override fun isThinkingControlSupported(): Boolean = _thinkingControlSupported

    override fun isModelLoading(): Boolean = _state.value is InferenceEngine.State.LoadingModel

    override fun getModelLoadProgress(): Int {
        return when (_state.value) {
            is InferenceEngine.State.LoadingModel -> {
                getModelLoadProgressNative().coerceIn(0, 100)
            }
            is InferenceEngine.State.ModelReady,
            is InferenceEngine.State.ProcessingSystemPrompt,
            is InferenceEngine.State.ProcessingUserPrompt,
            is InferenceEngine.State.Generating,
            is InferenceEngine.State.Benchmarking -> 100
            else -> -1
        }
    }

    /**
     * Process the plain text system prompt
     *
     * TODO-han.yin: return error code if system prompt not correct processed?
     */
    override suspend fun setSystemPrompt(prompt: String) =
        withContext(llamaDispatcher) {
            require(prompt.isNotBlank()) { "Cannot process empty system prompt!" }
            check(_state.value is InferenceEngine.State.ModelReady) {
                "Cannot process system prompt in ${_state.value.javaClass.simpleName}!"
            }

            Log.i(TAG, "Sending system prompt...")
            _readyForSystemPrompt = false
            _state.value = InferenceEngine.State.ProcessingSystemPrompt
            processSystemPrompt(prompt).let { result ->
                if (result != 0) {
                    RuntimeException("Failed to process system prompt: $result").also {
                        _state.value = InferenceEngine.State.Error(it)
                        throw it
                    }
                }
            }
            Log.i(TAG, "System prompt processed! Awaiting user prompt...")
            _state.value = InferenceEngine.State.ModelReady
        }

    override suspend fun setThinkingEnabled(enabled: Boolean) =
        withContext(llamaDispatcher) {
            check(_state.value is InferenceEngine.State.ModelReady) {
                "Cannot update thinking mode in ${_state.value.javaClass.simpleName}!"
            }
            if (!_thinkingControlSupported) {
                return@withContext
            }
            setThinkingEnabledNative(enabled).let { result ->
                if (result != 0) {
                    throw IOException("Failed to update thinking mode: $result")
                }
            }
        }

    override fun updateSamplingConfig(
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float
    ) {
        _samplingConfig = SamplingConfigState(
            temperature = temperature.coerceIn(0f, 2f),
            topP = topP.coerceIn(0f, 1f),
            topK = topK.coerceAtLeast(1),
            repeatPenalty = repeatPenalty.coerceIn(1f, 2f)
        )
    }

    /**
     * Send plain text user prompt to LLM, which starts generating tokens in a [Flow]
     */
    override fun sendUserPrompt(
        message: String,
        predictLength: Int,
    ): Flow<String> = flow {
        require(message.isNotEmpty()) { "User prompt discarded due to being empty!" }
        check(_state.value is InferenceEngine.State.ModelReady) {
            "User prompt discarded due to: ${_state.value.javaClass.simpleName}"
        }

        try {
            Log.i(TAG, "Sending user prompt...")
            _cancelGeneration = false
            requestGenerationCancelNative(false)
            _readyForSystemPrompt = false
            _state.value = InferenceEngine.State.ProcessingUserPrompt
            applySamplingConfigNative(_samplingConfig)

            processUserPrompt(message, predictLength).let { result ->
                if (_cancelGeneration || result == 3) {
                    throw CancellationException("Assistant generation cancelled during prompt processing.")
                }
                if (result != 0) {
                    throw IllegalStateException("Failed to process user prompt: $result")
                }
            }

            Log.i(TAG, "User prompt processed. Generating assistant prompt...")
            _state.value = InferenceEngine.State.Generating
            val bufferedChunk = StringBuilder()
            var emittedFirstChunk = false
            var bufferStartedAtMs = 0L

            suspend fun flushBufferedChunk() {
                if (bufferedChunk.isEmpty()) return
                emit(bufferedChunk.toString())
                bufferedChunk.setLength(0)
                bufferStartedAtMs = 0L
            }

            while (!_cancelGeneration) {
                generateNextToken()?.let { utf8token ->
                    if (utf8token.isEmpty()) {
                        return@let
                    }

                    if (!emittedFirstChunk) {
                        emit(utf8token)
                        emittedFirstChunk = true
                        return@let
                    }

                    if (bufferedChunk.isEmpty()) {
                        bufferStartedAtMs = android.os.SystemClock.elapsedRealtime()
                    }
                    bufferedChunk.append(utf8token)

                    val now = android.os.SystemClock.elapsedRealtime()
                    val shouldFlush =
                        bufferedChunk.length >= TOKEN_BATCH_MAX_CHARS ||
                            now - bufferStartedAtMs >= TOKEN_BATCH_WINDOW_MS ||
                            utf8token.indexOf('\n') >= 0
                    if (shouldFlush) {
                        flushBufferedChunk()
                    }
                } ?: break
            }
            flushBufferedChunk()
            if (_cancelGeneration) {
                Log.i(TAG, "Assistant generation aborted per requested.")
                resetConversationAfterCancelledGeneration("aborted")
            } else {
                Log.i(TAG, "Assistant generation complete. Awaiting user prompt...")
            }
            _cancelGeneration = false
            requestGenerationCancelNative(false)
            _state.value = InferenceEngine.State.ModelReady
        } catch (e: CancellationException) {
            Log.i(TAG, "Assistant generation's flow collection cancelled.")
            resetConversationAfterCancelledGeneration("cancelled")
            _cancelGeneration = false
            requestGenerationCancelNative(false)
            _state.value = InferenceEngine.State.ModelReady
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error during generation!", e)
            _cancelGeneration = false
            requestGenerationCancelNative(false)
            _state.value = InferenceEngine.State.Error(e)
            throw e
        }
    }.flowOn(llamaDispatcher)

    private fun resetConversationAfterCancelledGeneration(reason: String) {
        try {
            resetConversationNative().let { result ->
                if (result == 0) {
                    Log.i(TAG, "Conversation reset after $reason generation.")
                } else {
                    Log.w(TAG, "Conversation reset after $reason generation failed: $result")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Conversation reset after $reason generation threw: ${t.message}")
        }
    }

    private fun applySamplingConfigNative(config: SamplingConfigState) {
        updateSamplingConfigNative(
            temperature = config.temperature,
            topP = config.topP,
            topK = config.topK,
            repeatPenalty = config.repeatPenalty
        ).let { result ->
            if (result != 0) {
                throw IOException("Failed to update sampling config: $result")
            }
        }
    }

    /**
     * Benchmark the model
     */
    override suspend fun bench(pp: Int, tg: Int, pl: Int, nr: Int): String =
        withContext(llamaDispatcher) {
            check(_state.value is InferenceEngine.State.ModelReady) {
                "Benchmark request discarded due to: $state"
            }
            Log.i(TAG, "Start benchmark (pp: $pp, tg: $tg, pl: $pl, nr: $nr)")
            _readyForSystemPrompt = false   // Just to be safe
            _state.value = InferenceEngine.State.Benchmarking
            benchModel(pp, tg, pl, nr).also {
                _state.value = InferenceEngine.State.ModelReady
            }
        }

    /**
     * Unloads the model and frees resources, or reset error states
     */
    override fun cleanUp() {
        _cancelGeneration = true
        runBlocking(llamaDispatcher) {
            when (val state = _state.value) {
                is InferenceEngine.State.ModelReady -> {
                    Log.i(TAG, "Unloading model and free resources...")
                    _readyForSystemPrompt = false
                    _state.value = InferenceEngine.State.UnloadingModel

                    unload()
                    _thinkingControlSupported = false

                    _state.value = InferenceEngine.State.Initialized
                    Log.i(TAG, "Model unloaded!")
                    Unit
                }

                is InferenceEngine.State.Error -> {
                    Log.i(TAG, "Resetting error states...")
                    _thinkingControlSupported = false
                    _state.value = InferenceEngine.State.Initialized
                    Log.i(TAG, "States reset!")
                    Unit
                }

                else -> throw IllegalStateException("Cannot unload model in ${state.javaClass.simpleName}")
            }
        }
    }

    /**
     * Clear the current chat history/KV cache without unloading the model.
     */
    override fun resetConversation() {
        runBlocking(llamaDispatcher) {
            check(_state.value is InferenceEngine.State.ModelReady) {
                "Cannot reset conversation in ${_state.value.javaClass.simpleName}"
            }
            _cancelGeneration = true
            try {
                _readyForSystemPrompt = true
                resetConversationNative().let { result ->
                    if (result != 0) {
                        throw IOException("Failed to reset conversation: $result")
                    }
                }
                Log.i(TAG, "Conversation reset")
            } finally {
                _cancelGeneration = false
            }
        }
    }

    /**
     * Stop generation without unloading the model.
     */
    override fun stopGeneration() {
        _cancelGeneration = true
        runCatching { requestGenerationCancelNative(true) }
            .onFailure { Log.w(TAG, "Failed to request native generation cancellation", it) }
        Log.i(TAG, "Stop generation requested")
    }

    /**
     * Cancel all ongoing coroutines and free GGML backends
     */
    override fun destroy() {
        _cancelGeneration = true
        runBlocking(llamaDispatcher) {
            _readyForSystemPrompt = false
            when(_state.value) {
                is InferenceEngine.State.Uninitialized -> {}
                is InferenceEngine.State.Initialized -> shutdown()
                else -> { unload(); shutdown() }
            }
            _thinkingControlSupported = false
            _state.value = InferenceEngine.State.Uninitialized
        }
        llamaScope.cancel()
        instance = null
    }

    private data class SamplingConfigState(
        val temperature: Float = 0.7f,
        val topP: Float = 0.9f,
        val topK: Int = 40,
        val repeatPenalty: Float = 1.1f
    )
}
