#include <android/log.h>
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <iomanip>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <unistd.h>
#include <sys/stat.h>
#include <sampling.h>

#include "logging.h"
#include "chat.h"
#include "common.h"
#include "llama.h"

template<class T>
static std::string join(const std::vector<T> &values, const std::string &delim) {
    std::ostringstream str;
    for (size_t i = 0; i < values.size(); i++) {
        str << values[i];
        if (i < values.size() - 1) { str << delim; }
    }
    return str.str();
}

/**
 * LLama resources: context, model, batch and sampler
 */
constexpr int   N_THREADS_MIN           = 2;
constexpr int   N_THREADS_MAX           = 4;
constexpr int   N_THREADS_HEADROOM      = 3;

constexpr int   DEFAULT_CONTEXT_SIZE    = 4096;
constexpr int   OVERFLOW_HEADROOM       = 4;
constexpr int   BATCH_SIZE              = 256;
constexpr float DEFAULT_SAMPLER_TEMP    = 0.7f;
constexpr float DEFAULT_SAMPLER_TOP_P   = 0.9f;
constexpr int   DEFAULT_SAMPLER_TOP_K   = 40;
constexpr float DEFAULT_REPEAT_PENALTY  = 1.1f;
constexpr int   REPETITION_GUARD_MAX_SAME_TOKEN_STREAK = 16;
constexpr int   REPETITION_GUARD_MIN_NGRAM_SIZE        = 2;
constexpr int   REPETITION_GUARD_MAX_NGRAM_SIZE        = 24;
constexpr int   REPETITION_GUARD_MIN_REPEATS           = 3;

static llama_model                      * g_model;
static llama_context                    * g_context;
static llama_batch                        g_batch;
static common_chat_templates_ptr          g_chat_templates;
static common_sampler                   * g_sampler;
static common_params_sampling             g_sampling_params = [] {
    common_params_sampling params;
    params.temp = DEFAULT_SAMPLER_TEMP;
    params.top_p = DEFAULT_SAMPLER_TOP_P;
    params.top_k = DEFAULT_SAMPLER_TOP_K;
    params.penalty_repeat = DEFAULT_REPEAT_PENALTY;
    return params;
}();
static std::atomic<int>                   g_model_load_progress(-1);
static std::atomic<bool>                  g_generation_cancel_requested(false);
static bool                                g_enable_thinking = true;
static bool                                g_supports_enable_thinking = false;

static bool generation_abort_callback(void * /*data*/) {
    return g_generation_cancel_requested.load(std::memory_order_relaxed);
}

static bool is_generation_cancel_requested() {
    return g_generation_cancel_requested.load(std::memory_order_relaxed);
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_init(JNIEnv *env, jobject /*unused*/, jstring nativeLibDir) {
    // Set llama log handler to Android
    llama_log_set(aichat_android_log_callback, nullptr);

    // Loading all CPU backend variants
    const auto *path_to_backend = env->GetStringUTFChars(nativeLibDir, 0);
    LOGi("Loading backends from %s", path_to_backend);
    ggml_backend_load_all_from_path(path_to_backend);
    env->ReleaseStringUTFChars(nativeLibDir, path_to_backend);

    // Initialize backends
    llama_backend_init();
    LOGi("Backend initiated; Log handler set.");
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_load(JNIEnv *env, jobject, jstring jmodel_path) {
    llama_model_params model_params = llama_model_default_params();
    g_model_load_progress.store(0);
    model_params.progress_callback = [](float progress, void * user_data) {
        auto * progress_ptr = static_cast<std::atomic<int> *>(user_data);
        const auto percent = std::max(0, std::min(100, static_cast<int>(std::lround(progress * 100.0f))));
        progress_ptr->store(percent);
        return true;
    };
    model_params.progress_callback_user_data = &g_model_load_progress;

    const auto *model_path = env->GetStringUTFChars(jmodel_path, 0);
    LOGd("%s: Loading model from: \n%s\n", __func__, model_path);

    auto *model = llama_model_load_from_file(model_path, model_params);
    env->ReleaseStringUTFChars(jmodel_path, model_path);
    if (!model) {
        g_model_load_progress.store(-1);
        return 1;
    }
    g_model = model;
    g_model_load_progress.store(100);
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_getModelLoadProgressNative(
    JNIEnv * /*env*/,
    jobject /*unused*/
) {
    return g_model_load_progress.load();
}

static llama_context *init_context(llama_model *model, const int n_ctx = DEFAULT_CONTEXT_SIZE) {
    if (!model) {
        LOGe("%s: model cannot be null", __func__);
        return nullptr;
    }

    // Multi-threading setup
    const int n_threads = std::max(N_THREADS_MIN, std::min(N_THREADS_MAX,
                                                     (int) sysconf(_SC_NPROCESSORS_ONLN) -
                                                     N_THREADS_HEADROOM));
    LOGi("%s: Using %d threads (ctx=%d, batch=%d)", __func__, n_threads, n_ctx, BATCH_SIZE);

    // Context parameters setup
    llama_context_params ctx_params = llama_context_default_params();
    const int trained_context_size = llama_model_n_ctx_train(model);
    if (n_ctx > trained_context_size) {
        LOGw("%s: Model was trained with only %d context size! Enforcing %d context size...",
             __func__, trained_context_size, n_ctx);
    }
    ctx_params.n_ctx = n_ctx;
    ctx_params.n_batch = BATCH_SIZE;
    ctx_params.n_ubatch = BATCH_SIZE;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;
    LOGi("%s: context params n_ctx=%u n_batch=%u n_ubatch=%u n_threads=%u n_threads_batch=%u",
         __func__, ctx_params.n_ctx, ctx_params.n_batch, ctx_params.n_ubatch,
         ctx_params.n_threads, ctx_params.n_threads_batch);
    auto *context = llama_init_from_model(g_model, ctx_params);
    if (context == nullptr) {
        LOGe("%s: llama_new_context_with_model() returned null)", __func__);
    } else {
        llama_set_abort_callback(context, generation_abort_callback, nullptr);
    }
    return context;
}

static common_sampler *new_sampler() {
    auto sparams = g_sampling_params;
    return common_sampler_init(g_model, sparams);
}

static bool rebuild_sampler(const char *reason) {
    if (!g_model) {
        LOGw("%s: skip sampler rebuild because model is null", reason);
        return false;
    }
    if (g_sampler != nullptr) {
        common_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    g_sampler = new_sampler();
    if (g_sampler == nullptr) {
        LOGe("%s: sampler rebuild failed", reason);
        return false;
    }
    LOGi("%s: sampler rebuilt (temp=%.3f, top_p=%.3f, top_k=%d, repeat_penalty=%.3f)",
         reason,
         g_sampling_params.temp,
         g_sampling_params.top_p,
         g_sampling_params.top_k,
         g_sampling_params.penalty_repeat);
    return true;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_prepare(
        JNIEnv *env,
        jobject /*unused*/,
        jstring jchat_template_override,
        jboolean jthinking_enabled) {
    auto *context = init_context(g_model);
    if (!context) { return 1; }
    g_context = context;
    g_generation_cancel_requested.store(false, std::memory_order_relaxed);
    g_batch = llama_batch_init(BATCH_SIZE, 0, 1);
    std::string chat_template_override;
    if (jchat_template_override != nullptr) {
        const auto *raw = env->GetStringUTFChars(jchat_template_override, nullptr);
        chat_template_override = raw;
        env->ReleaseStringUTFChars(jchat_template_override, raw);
    }
    g_chat_templates = common_chat_templates_init(g_model, chat_template_override);
    g_enable_thinking = static_cast<bool>(jthinking_enabled);
    try {
        g_supports_enable_thinking = common_chat_templates_support_enable_thinking(g_chat_templates.get());
    } catch (const std::exception &e) {
        g_supports_enable_thinking = false;
        LOGw("%s: failed to detect thinking control support, defaulting to false: %s",
             __func__, e.what());
    }
    return rebuild_sampler(__func__) ? 0 : 1;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_isThinkingControlSupportedNative(
        JNIEnv * /*env*/,
        jobject /*unused*/) {
    return static_cast<jboolean>(g_supports_enable_thinking);
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_setThinkingEnabledNative(
        JNIEnv * /*env*/,
        jobject /*unused*/,
        jboolean jenabled) {
    if (!g_supports_enable_thinking) {
        return 1;
    }
    g_enable_thinking = static_cast<bool>(jenabled);
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_requestGenerationCancelNative(
        JNIEnv * /*env*/,
        jobject /*unused*/,
        jboolean jcancelled) {
    g_generation_cancel_requested.store(static_cast<bool>(jcancelled), std::memory_order_relaxed);
    return 0;
}

static std::string get_backend() {
    std::vector<std::string> backends;
    for (size_t i = 0; i < ggml_backend_reg_count(); i++) {
        auto *reg = ggml_backend_reg_get(i);
        std::string name = ggml_backend_reg_name(reg);
        if (name != "CPU") {
            backends.push_back(ggml_backend_reg_name(reg));
        }
    }
    return backends.empty() ? "CPU" : join(backends, ",");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_systemInfo(JNIEnv *env, jobject /*unused*/) {
    return env->NewStringUTF(llama_print_system_info());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_benchModel(JNIEnv *env, jobject /*unused*/, jint pp, jint tg,
                                                      jint pl, jint nr) {
    auto *context = init_context(g_model, pp);
    if (!context) {
        const auto *const err_msg = "Fail to init_context! Bench aborted.";
        LOGe(err_msg);
        return env->NewStringUTF(err_msg);
    }

    auto pp_avg = 0.0;
    auto tg_avg = 0.0;
    auto pp_std = 0.0;
    auto tg_std = 0.0;

    const uint32_t n_ctx = llama_n_ctx(context);
    LOGi("n_ctx = %d", n_ctx);

    int i, j;
    int nri;
    for (nri = 0; nri < nr; nri++) {
        LOGi("Benchmark prompt processing (pp = %d)", pp);

        common_batch_clear(g_batch);

        const int n_tokens = pp;
        for (i = 0; i < n_tokens; i++) {
            common_batch_add(g_batch, 0, i, {0}, false);
        }

        g_batch.logits[g_batch.n_tokens - 1] = true;
        llama_memory_clear(llama_get_memory(context), false);

        const auto t_pp_start = ggml_time_us();
        if (llama_decode(context, g_batch) != 0) {
            LOGe("llama_decode() failed during prompt processing");
        }
        const auto t_pp_end = ggml_time_us();

        // bench text generation

        LOGi("Benchmark text generation (tg = %d)", tg);

        llama_memory_clear(llama_get_memory(context), false);
        const auto t_tg_start = ggml_time_us();
        for (i = 0; i < tg; i++) {
            common_batch_clear(g_batch);
            for (j = 0; j < pl; j++) {
                common_batch_add(g_batch, 0, i, {j}, true);
            }

            if (llama_decode(context, g_batch) != 0) {
                LOGe("llama_decode() failed during text generation");
            }
        }
        const auto t_tg_end = ggml_time_us();

        llama_memory_clear(llama_get_memory(context), false);

        const auto t_pp = double(t_pp_end - t_pp_start) / 1000000.0;
        const auto t_tg = double(t_tg_end - t_tg_start) / 1000000.0;

        const auto speed_pp = double(pp) / t_pp;
        const auto speed_tg = double(pl * tg) / t_tg;

        pp_avg += speed_pp;
        tg_avg += speed_tg;

        pp_std += speed_pp * speed_pp;
        tg_std += speed_tg * speed_tg;

        LOGi("pp %f t/s, tg %f t/s", speed_pp, speed_tg);
    }

    llama_free(context);

    pp_avg /= double(nr);
    tg_avg /= double(nr);

    if (nr > 1) {
        pp_std = sqrt(pp_std / double(nr - 1) - pp_avg * pp_avg * double(nr) / double(nr - 1));
        tg_std = sqrt(tg_std / double(nr - 1) - tg_avg * tg_avg * double(nr) / double(nr - 1));
    } else {
        pp_std = 0;
        tg_std = 0;
    }

    char model_desc[128];
    llama_model_desc(g_model, model_desc, sizeof(model_desc));

    const auto model_size = double(llama_model_size(g_model)) / 1024.0 / 1024.0 / 1024.0;
    const auto model_n_params = double(llama_model_n_params(g_model)) / 1e9;

    const auto backend = get_backend();
    std::stringstream result;
    result << std::setprecision(3);
    result << "| model | size | params | backend | test | t/s |\n";
    result << "| --- | --- | --- | --- | --- | --- |\n";
    result << "| " << model_desc << " | " << model_size << "GiB | " << model_n_params << "B | "
           << backend << " | pp " << pp << " | " << pp_avg << " ± " << pp_std << " |\n";
    result << "| " << model_desc << " | " << model_size << "GiB | " << model_n_params << "B | "
           << backend << " | tg " << tg << " | " << tg_avg << " ± " << tg_std << " |\n";
    return env->NewStringUTF(result.str().c_str());
}


/**
 * Completion loop's long-term states:
 * - chat management
 * - position tracking
 */
constexpr const char *ROLE_SYSTEM       = "system";
constexpr const char *ROLE_USER         = "user";
constexpr const char *ROLE_ASSISTANT    = "assistant";

static std::vector<common_chat_msg> chat_msgs;
static llama_pos system_prompt_position;
static llama_pos current_position;
static std::string pending_system_prompt;

static std::string preview_text(const std::string &text, const size_t max_chars = 240) {
    if (text.size() <= max_chars) {
        return text;
    }
    return text.substr(0, max_chars) + "...";
}

static common_chat_templates_inputs make_chat_inputs(
        const std::vector<common_chat_msg> &messages,
        const bool add_generation_prompt) {
    common_chat_templates_inputs inputs;
    inputs.messages = messages;
    inputs.use_jinja = true;
    inputs.add_generation_prompt = add_generation_prompt;
    inputs.enable_thinking = g_enable_thinking;
    inputs.chat_template_kwargs["enable_thinking"] = g_enable_thinking ? "true" : "false";
    return inputs;
}

static std::string chat_add_and_format(const std::string &role, const std::string &content) {
    common_chat_msg new_msg;
    new_msg.role = role;
    new_msg.content = content;

    std::string fmt_past_msg;
    if (!chat_msgs.empty()) {
        fmt_past_msg = common_chat_templates_apply(
                g_chat_templates.get(),
                make_chat_inputs(chat_msgs, false)).prompt;
    }

    std::vector<common_chat_msg> next_msgs = chat_msgs;
    next_msgs.push_back(new_msg);
    const auto fmt_new_msg = common_chat_templates_apply(
            g_chat_templates.get(),
            make_chat_inputs(next_msgs, role == ROLE_USER)).prompt;

    std::ostringstream ss;
    if (role == ROLE_USER && !fmt_past_msg.empty() && fmt_past_msg.back() == '\n') {
        ss << "\n";
    }
    ss << fmt_new_msg.substr(fmt_past_msg.size(), fmt_new_msg.size() - fmt_past_msg.size());

    chat_msgs.push_back(new_msg);
    const auto formatted = ss.str();
    LOGi("%s: Formatted and added %s message (chars=%zu, enable_thinking=%d): %s",
         __func__, role.c_str(), formatted.size(), g_enable_thinking,
         preview_text(formatted).c_str());
    return formatted;
}

static std::string chat_format_first_turn_with_pending_system(const std::string &user_content) {
    std::vector<common_chat_msg> next_msgs;

    if (!pending_system_prompt.empty()) {
        common_chat_msg system_msg;
        system_msg.role = ROLE_SYSTEM;
        system_msg.content = pending_system_prompt;
        next_msgs.push_back(system_msg);
    }

    common_chat_msg user_msg;
    user_msg.role = ROLE_USER;
    user_msg.content = user_content;
    next_msgs.push_back(user_msg);

    const auto formatted = common_chat_templates_apply(
            g_chat_templates.get(),
            make_chat_inputs(next_msgs, true)).prompt;

    chat_msgs = std::move(next_msgs);
    LOGi("%s: Formatted first turn with pending system (chars=%zu, enable_thinking=%d): %s",
         __func__, formatted.size(), g_enable_thinking, preview_text(formatted).c_str());
    pending_system_prompt.clear();
    return formatted;
}

static void reset_long_term_states(const bool clear_kv_cache = true) {
    chat_msgs.clear();
    system_prompt_position = 0;
    current_position = 0;
    pending_system_prompt.clear();

    if (clear_kv_cache)
        llama_memory_clear(llama_get_memory(g_context), false);
}

/**
 * TODO-hyin: implement sliding-window version as a better alternative
 *
 * Context shifting by discarding the older half of the tokens appended after system prompt:
 * - take the [system_prompt_position] first tokens from the original prompt
 * - take half of the last (system_prompt_position - system_prompt_position) tokens
 * - recompute the logits in batches
 */
static void shift_context() {
    const int n_discard = (current_position - system_prompt_position) / 2;
    LOGi("%s: Discarding %d tokens", __func__, n_discard);
    llama_memory_seq_rm(llama_get_memory(g_context), 0, system_prompt_position, system_prompt_position + n_discard);
    llama_memory_seq_add(llama_get_memory(g_context), 0, system_prompt_position + n_discard, current_position, -n_discard);
    current_position -= n_discard;
    LOGi("%s: Context shifting done! Current position: %d", __func__, current_position);
}

/**
 * Completion loop's short-term states:
 * - stop generation position
 * - token chars caching
 * - current assistant message being generated
 */
static llama_pos stop_generation_position;
static std::string cached_token_chars;
static std::ostringstream assistant_ss;
static llama_tokens generated_token_ids;

static void reset_short_term_states() {
    stop_generation_position = 0;
    cached_token_chars.clear();
    assistant_ss.str("");
    assistant_ss.clear();
    generated_token_ids.clear();
}

static int decode_tokens_in_batches(
        llama_context *context,
        llama_batch &batch,
        const llama_tokens &tokens,
        const llama_pos start_pos,
        const bool compute_last_logit = false) {
    // Process tokens in batches using the global batch
    LOGd("%s: Decode %d tokens starting at position %d", __func__, (int) tokens.size(), start_pos);
    for (int i = 0; i < (int) tokens.size(); i += BATCH_SIZE) {
        const int cur_batch_size = std::min((int) tokens.size() - i, BATCH_SIZE);
        common_batch_clear(batch);
        LOGv("%s: Preparing a batch size of %d starting at: %d", __func__, cur_batch_size, i);

        // Shift context if current batch cannot fit into the context
        if (start_pos + i + cur_batch_size >= DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM) {
            LOGw("%s: Current batch won't fit into context! Shifting...", __func__);
            shift_context();
        }

        if (is_generation_cancel_requested()) {
            LOGw("%s: cancelled before batch decode", __func__);
            return 3;
        }

        // Add tokens to the batch with proper positions
        for (int j = 0; j < cur_batch_size; j++) {
            const llama_token token_id = tokens[i + j];
            const llama_pos position = start_pos + i + j;
            const bool want_logit = compute_last_logit && (i + j == tokens.size() - 1);
            common_batch_add(batch, token_id, position, {0}, want_logit);
        }

        // Decode this batch
        const int decode_result = llama_decode(context, batch);
        if (is_generation_cancel_requested()) {
            LOGw("%s: cancelled after batch decode", __func__);
            return 3;
        }
        if (decode_result) {
            LOGe("%s: llama_decode failed w/ %d", __func__, decode_result);
            return is_generation_cancel_requested() ? 3 : 1;
        }
    }
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_processSystemPrompt(
        JNIEnv *env,
        jobject /*unused*/,
        jstring jsystem_prompt
) {
    // Reset long-term & short-term states
    reset_long_term_states();
    reset_short_term_states();

    // Obtain system prompt from JEnv
    const auto *system_prompt = env->GetStringUTFChars(jsystem_prompt, nullptr);
    LOGd("%s: System prompt received (chars=%zu): %s",
         __func__, strlen(system_prompt), preview_text(system_prompt).c_str());
    std::string formatted_system_prompt(system_prompt);
    env->ReleaseStringUTFChars(jsystem_prompt, system_prompt);

    // Format system prompt if applicable
    const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
    if (has_chat_template) {
        pending_system_prompt = formatted_system_prompt;
        LOGi("%s: Deferred system prompt until first user turn (chars=%zu): %s",
             __func__, pending_system_prompt.size(), preview_text(pending_system_prompt).c_str());
        return 0;
    }

    // Tokenize system prompt
    const auto system_tokens = common_tokenize(g_context, formatted_system_prompt,
                                               has_chat_template, has_chat_template);
    for (auto id: system_tokens) {
        LOGv("token: `%s`\t -> `%d`", common_token_to_piece(g_context, id).c_str(), id);
    }

    // Handle context overflow
    const int max_batch_size = DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM;
    if ((int) system_tokens.size() > max_batch_size) {
        LOGe("%s: System prompt too long for context! %d tokens, max: %d",
             __func__, (int) system_tokens.size(), max_batch_size);
        return 1;
    }

    // Decode system tokens in batches
    if (decode_tokens_in_batches(g_context, g_batch, system_tokens, current_position)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }

    // Update position
    system_prompt_position = current_position = (int) system_tokens.size();
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_processUserPrompt(
        JNIEnv *env,
        jobject /*unused*/,
        jstring juser_prompt,
        jint n_predict
) {
    // Reset short-term states
    reset_short_term_states();
    g_generation_cancel_requested.store(false, std::memory_order_relaxed);
    if (g_sampler != nullptr) {
        common_sampler_reset(g_sampler);
    }

    // Obtain and tokenize user prompt
    const auto *const user_prompt = env->GetStringUTFChars(juser_prompt, nullptr);
    LOGd("%s: User prompt received (chars=%zu): %s",
         __func__, strlen(user_prompt), preview_text(user_prompt).c_str());
    std::string formatted_user_prompt(user_prompt);
    env->ReleaseStringUTFChars(juser_prompt, user_prompt);

    // Format user prompt if applicable
    const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
    if (has_chat_template) {
        if (chat_msgs.empty() && !pending_system_prompt.empty()) {
            formatted_user_prompt = chat_format_first_turn_with_pending_system(formatted_user_prompt);
        } else {
            formatted_user_prompt = chat_add_and_format(ROLE_USER, formatted_user_prompt);
        }
    }

    // Decode formatted user prompts
    auto user_tokens = common_tokenize(g_context, formatted_user_prompt, has_chat_template, has_chat_template);
    for (auto id: user_tokens) {
        LOGv("token: `%s`\t -> `%d`", common_token_to_piece(g_context, id).c_str(), id);
    }

    // Ensure user prompt doesn't exceed the context size by truncating if necessary.
    const int user_prompt_size = (int) user_tokens.size();
    const int max_batch_size = DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM;
    if (user_prompt_size > max_batch_size) {
        const int skipped_tokens = user_prompt_size - max_batch_size;
        user_tokens.resize(max_batch_size);
        LOGw("%s: User prompt too long! Skipped %d tokens!", __func__, skipped_tokens);
    }

    // Decode user tokens in batches
    if (decode_tokens_in_batches(g_context, g_batch, user_tokens, current_position, true)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }

    // Update position
    current_position += (int) user_tokens.size();
    if (has_chat_template && system_prompt_position == 0 && !chat_msgs.empty()) {
        system_prompt_position = current_position;
    }
    stop_generation_position = current_position + n_predict;
    return 0;
}

static bool is_valid_utf8(const char *string) {
    if (!string) { return true; }

    const auto *bytes = (const unsigned char *) string;
    int num;

    while (*bytes != 0x00) {
        if ((*bytes & 0x80) == 0x00) {
            // U+0000 to U+007F
            num = 1;
        } else if ((*bytes & 0xE0) == 0xC0) {
            // U+0080 to U+07FF
            num = 2;
        } else if ((*bytes & 0xF0) == 0xE0) {
            // U+0800 to U+FFFF
            num = 3;
        } else if ((*bytes & 0xF8) == 0xF0) {
            // U+10000 to U+10FFFF
            num = 4;
        } else {
            return false;
        }

        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) {
                return false;
            }
            bytes += 1;
        }
    }
    return true;
}

static void finalize_assistant_message(const char *reason) {
    if (!cached_token_chars.empty()) {
        if (is_valid_utf8(cached_token_chars.c_str())) {
            assistant_ss << cached_token_chars;
        } else {
            LOGw("%s: dropping incomplete UTF-8 cache (%zu bytes)", reason, cached_token_chars.size());
        }
        cached_token_chars.clear();
    }

    const auto assistant_text = assistant_ss.str();
    if (assistant_text.empty()) {
        LOGi("%s: no assistant text to finalize", reason);
        return;
    }

    LOGi("%s: finalizing assistant message (chars=%zu)", reason, assistant_text.size());
    chat_add_and_format(ROLE_ASSISTANT, assistant_text);
    assistant_ss.str("");
    assistant_ss.clear();
}

static bool detect_repeated_suffix_pattern(
        const llama_tokens &tokens,
        int *matched_ngram_size,
        int *matched_repeat_count) {
    const size_t history_size = tokens.size();
    if (history_size < REPETITION_GUARD_MIN_NGRAM_SIZE * REPETITION_GUARD_MIN_REPEATS) {
        return false;
    }

    const size_t max_ngram_size = std::min(
            static_cast<size_t>(REPETITION_GUARD_MAX_NGRAM_SIZE),
            history_size / REPETITION_GUARD_MIN_REPEATS);
    for (size_t ngram_size = max_ngram_size;
         ngram_size >= REPETITION_GUARD_MIN_NGRAM_SIZE;
         --ngram_size) {
        const auto suffix_start = history_size - ngram_size;
        int repeat_count = 1;
        while (static_cast<size_t>(repeat_count + 1) * ngram_size <= history_size) {
            const auto compare_start = history_size - static_cast<size_t>(repeat_count + 1) * ngram_size;
            if (!std::equal(
                        tokens.begin() + static_cast<std::ptrdiff_t>(compare_start),
                        tokens.begin() + static_cast<std::ptrdiff_t>(compare_start + ngram_size),
                        tokens.begin() + static_cast<std::ptrdiff_t>(suffix_start))) {
                break;
            }
            repeat_count++;
        }
        if (repeat_count >= REPETITION_GUARD_MIN_REPEATS) {
            if (matched_ngram_size != nullptr) {
                *matched_ngram_size = static_cast<int>(ngram_size);
            }
            if (matched_repeat_count != nullptr) {
                *matched_repeat_count = repeat_count;
            }
            return true;
        }
        if (ngram_size == REPETITION_GUARD_MIN_NGRAM_SIZE) {
            break;
        }
    }
    return false;
}

static bool register_generated_token_or_stop(llama_token token_id, std::string *reason) {
    generated_token_ids.push_back(token_id);

    int same_token_streak = 1;
    for (auto it = generated_token_ids.rbegin() + 1; it != generated_token_ids.rend(); ++it) {
        if (*it != token_id) {
            break;
        }
        same_token_streak++;
    }
    if (same_token_streak >= REPETITION_GUARD_MAX_SAME_TOKEN_STREAK) {
        generated_token_ids.pop_back();
        if (reason != nullptr) {
            *reason = "same token repeated " + std::to_string(same_token_streak) + " times";
        }
        return false;
    }

    int matched_ngram_size = 0;
    int matched_repeat_count = 0;
    if (detect_repeated_suffix_pattern(generated_token_ids, &matched_ngram_size, &matched_repeat_count)) {
        generated_token_ids.pop_back();
        if (reason != nullptr) {
            *reason = "repeated " + std::to_string(matched_ngram_size) +
                      "-token pattern x" + std::to_string(matched_repeat_count);
        }
        return false;
    }

    return true;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_updateSamplingConfigNative(
        JNIEnv * /*env*/,
        jobject /*unused*/,
        jfloat jtemperature,
        jfloat jtop_p,
        jint jtop_k,
        jfloat jrepeat_penalty) {
    const auto temperature = std::max(0.0f, std::min(2.0f, static_cast<float>(jtemperature)));
    const auto top_p = std::max(0.0f, std::min(1.0f, static_cast<float>(jtop_p)));
    const auto top_k = std::max(1, static_cast<int>(jtop_k));
    const auto repeat_penalty = std::max(1.0f, std::min(2.0f, static_cast<float>(jrepeat_penalty)));

    const bool changed =
            std::fabs(g_sampling_params.temp - temperature) > 1e-6f ||
            std::fabs(g_sampling_params.top_p - top_p) > 1e-6f ||
            g_sampling_params.top_k != top_k ||
            std::fabs(g_sampling_params.penalty_repeat - repeat_penalty) > 1e-6f;

    g_sampling_params.temp = temperature;
    g_sampling_params.top_p = top_p;
    g_sampling_params.top_k = top_k;
    g_sampling_params.penalty_repeat = repeat_penalty;

    if (!changed) {
        return 0;
    }

    LOGi("%s: updated sampling config (temp=%.3f, top_p=%.3f, top_k=%d, repeat_penalty=%.3f)",
         __func__,
         g_sampling_params.temp,
         g_sampling_params.top_p,
         g_sampling_params.top_k,
         g_sampling_params.penalty_repeat);

    if (g_model != nullptr && g_sampler != nullptr) {
        return rebuild_sampler(__func__) ? 0 : 1;
    }
    return 0;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_generateNextToken(
        JNIEnv *env,
        jobject /*unused*/
) {
    // Infinite text generation via context shifting
    if (is_generation_cancel_requested()) {
        LOGw("%s: STOP: cancellation requested before token generation", __func__);
        finalize_assistant_message(__func__);
        return nullptr;
    }

    if (current_position >= DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM) {
        LOGw("%s: Context full! Shifting...", __func__);
        shift_context();
    }

    // Stop if reaching the marked position
    if (current_position >= stop_generation_position) {
        LOGw("%s: STOP: hitting stop position: %d", __func__, stop_generation_position);
        finalize_assistant_message(__func__);
        return nullptr;
    }

    // Sample next token
    const auto new_token_id = common_sampler_sample(g_sampler, g_context, -1);

    // Stop if next token is EOG
    if (llama_vocab_is_eog(llama_model_get_vocab(g_model), new_token_id)) {
        LOGd("id: %d,\tIS EOG!\nSTOP.", new_token_id);
        finalize_assistant_message(__func__);
        return nullptr;
    }

    std::string repetition_stop_reason;
    if (!register_generated_token_or_stop(new_token_id, &repetition_stop_reason)) {
        LOGw("%s: STOP: repetition guard triggered (%s)", __func__, repetition_stop_reason.c_str());
        finalize_assistant_message(__func__);
        return nullptr;
    }

    common_sampler_accept(g_sampler, new_token_id, true);

    if (is_generation_cancel_requested()) {
        LOGw("%s: STOP: cancellation requested before token decode", __func__);
        finalize_assistant_message(__func__);
        return nullptr;
    }

    // Populate the batch with new token, then decode
    common_batch_clear(g_batch);
    common_batch_add(g_batch, new_token_id, current_position, {0}, true);
    if (llama_decode(g_context, g_batch) != 0) {
        if (is_generation_cancel_requested()) {
            LOGw("%s: STOP: token decode cancelled", __func__);
            finalize_assistant_message(__func__);
        } else {
            LOGe("%s: llama_decode() failed for generated token", __func__);
        }
        return nullptr;
    }

    if (is_generation_cancel_requested()) {
        LOGw("%s: STOP: cancellation requested after token decode", __func__);
        finalize_assistant_message(__func__);
        return nullptr;
    }

    // Update position
    current_position++;

    // If not EOG, convert to text
    auto new_token_chars = common_token_to_piece(g_context, new_token_id);
    cached_token_chars += new_token_chars;

    // Create and return a valid UTF-8 Java string
    jstring result = nullptr;
    if (is_valid_utf8(cached_token_chars.c_str())) {
        result = env->NewStringUTF(cached_token_chars.c_str());
        LOGv("id: %d,\tcached: `%s`,\tnew: `%s`", new_token_id, cached_token_chars.c_str(), new_token_chars.c_str());

        assistant_ss << cached_token_chars;
        cached_token_chars.clear();
    } else {
        LOGv("id: %d,\tappend to cache", new_token_id);
        result = env->NewStringUTF("");
    }
    return result;
}


extern "C"
JNIEXPORT jint JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_resetConversationNative(JNIEnv * /*unused*/, jobject /*unused*/) {
    if (g_context == nullptr) {
        LOGw("%s: context is null", __func__);
        return 1;
    }
    reset_long_term_states();
    reset_short_term_states();
    if (g_sampler != nullptr) {
        common_sampler_reset(g_sampler);
    }
    LOGi("%s: conversation state reset", __func__);
    return 0;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_unload(JNIEnv * /*unused*/, jobject /*unused*/) {
    // Reset long-term & short-term states
    reset_long_term_states();
    reset_short_term_states();

    // Free up resources
    common_sampler_free(g_sampler);
    g_sampler = nullptr;
    g_chat_templates.reset();
    g_supports_enable_thinking = false;
    g_enable_thinking = true;
    llama_batch_free(g_batch);
    g_batch = {};
    llama_free(g_context);
    g_context = nullptr;
    llama_model_free(g_model);
    g_model = nullptr;
    g_model_load_progress.store(-1);
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_llamacppondevice_llama_internal_InferenceEngineImpl_shutdown(JNIEnv *, jobject /*unused*/) {
    llama_backend_free();
}

// ============================================================================
// Embedding Model Support (for RAG)
// ============================================================================

static llama_model   * g_embedding_model   = nullptr;
static llama_context * g_embedding_context = nullptr;
static int g_embedding_max_tokens = 512;
static constexpr int EMBEDDING_OUT_DIM = 384;
static enum llama_pooling_type g_embedding_pooling_type = LLAMA_POOLING_TYPE_UNSPECIFIED;
static std::mutex g_embedding_mutex;

static const char * embedding_pooling_type_to_cstr(const enum llama_pooling_type t) {
    switch (t) {
        case LLAMA_POOLING_TYPE_NONE: return "NONE";
        case LLAMA_POOLING_TYPE_MEAN: return "MEAN";
        case LLAMA_POOLING_TYPE_CLS:  return "CLS";
        case LLAMA_POOLING_TYPE_LAST: return "LAST";
        case LLAMA_POOLING_TYPE_RANK: return "RANK";
        case LLAMA_POOLING_TYPE_UNSPECIFIED: return "UNSPECIFIED";
        default: return "UNKNOWN";
    }
}

static inline void clear_embedding_kv_cache(llama_context *ctx) {
    if (ctx) {
        llama_memory_clear(llama_get_memory(ctx), false);
    }
}

/**
 * Load embedding model
 */
extern "C"
JNIEXPORT jboolean JNICALL
Java_com_example_llamacppondevice_rag_manager_EmbeddingManager_loadEmbeddingModelNative(
    JNIEnv *env, jobject /*unused*/, jstring jmodel_path, jint jmax_tokens) {

    const char *model_path = env->GetStringUTFChars(jmodel_path, 0);
    LOGi("Loading embedding model: %s", model_path);

    // Check if file exists and get size
    struct stat file_stat;
    if (stat(model_path, &file_stat) != 0) {
        LOGe("Embedding model file does not exist: %s", model_path);
        env->ReleaseStringUTFChars(jmodel_path, model_path);
        return JNI_FALSE;
    }
    LOGi("Embedding model file size: %.2f MB", file_stat.st_size / (1024.0 * 1024.0));

    {
        std::lock_guard<std::mutex> lock(g_embedding_mutex);
        if (g_embedding_context) {
            llama_free(g_embedding_context);
            g_embedding_context = nullptr;
        }
        if (g_embedding_model) {
            llama_model_free(g_embedding_model);
            g_embedding_model = nullptr;
        }
    }

    llama_model_params model_params = llama_model_default_params();
    llama_model *model = llama_model_load_from_file(model_path, model_params);
    env->ReleaseStringUTFChars(jmodel_path, model_path);

    if (!model) {
        LOGe("Failed to load embedding model - file may be corrupted or incompatible");
        return JNI_FALSE;
    }

    // Create context for embeddings
    const int n_threads = std::max(N_THREADS_MIN, std::min(N_THREADS_MAX,
                                                     (int) sysconf(_SC_NPROCESSORS_ONLN) -
                                                     N_THREADS_HEADROOM));

    g_embedding_max_tokens = std::max(1, (int) jmax_tokens);
    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = g_embedding_max_tokens;  // Embedding context size
    ctx_params.n_batch = g_embedding_max_tokens;
    ctx_params.n_ubatch = g_embedding_max_tokens;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;
    ctx_params.embeddings = true;  // CRITICAL: Enable embedding mode
    ctx_params.pooling_type = LLAMA_POOLING_TYPE_MEAN;  // Mean pooling
    LOGi("Embedding context params n_ctx=%u n_batch=%u n_ubatch=%u n_threads=%u n_threads_batch=%u pooling=%s",
         ctx_params.n_ctx, ctx_params.n_batch, ctx_params.n_ubatch,
         ctx_params.n_threads, ctx_params.n_threads_batch,
         embedding_pooling_type_to_cstr(ctx_params.pooling_type));

    llama_context *ctx = llama_init_from_model(model, ctx_params);

    if (!ctx) {
        LOGe("Failed to create embedding context");
        llama_model_free(model);
        return JNI_FALSE;
    }

    {
        std::lock_guard<std::mutex> lock(g_embedding_mutex);
        g_embedding_model = model;
        g_embedding_context = ctx;
        g_embedding_pooling_type = ctx_params.pooling_type;
    }

    char desc[256];
    llama_model_desc(model, desc, sizeof(desc));
    LOGi("Embedding model desc: %s", desc);
    LOGi("Embedding model loaded successfully. Embedding dimension: %d",
         llama_model_n_embd(model));
    LOGi("[EMB-CONFIG] pooling_type=%s embd_normalize=MANUAL_L2_IN_JNI embd_dim=%d",
         embedding_pooling_type_to_cstr(ctx_params.pooling_type),
         llama_model_n_embd(model));

    clear_embedding_kv_cache(ctx);

    return JNI_TRUE;
}

/**
 * Get embedding for text
 */
extern "C"
JNIEXPORT jfloatArray JNICALL
Java_com_example_llamacppondevice_rag_manager_EmbeddingManager_getEmbeddingNative(
    JNIEnv *env, jobject /*unused*/, jstring jtext) {

    std::lock_guard<std::mutex> lock(g_embedding_mutex);

    if (!g_embedding_model || !g_embedding_context) {
        LOGe("Embedding model not loaded");
        return nullptr;
    }

    const char *text = env->GetStringUTFChars(jtext, 0);
    if (!text) {
        LOGe("GetStringUTFChars returned null");
        return nullptr;
    }

    // Tokenize
    std::vector<llama_token> tokens = common_tokenize(g_embedding_context, text, true, false);
    const int n_tokens_before_trunc = (int) tokens.size();
    env->ReleaseStringUTFChars(jtext, text);

    if (tokens.empty()) {
        LOGw("Empty tokens from text");
        return nullptr;
    }

    // CRITICAL: Truncate tokens to fit context size
    const int max_tokens = std::max(1, g_embedding_max_tokens);
    if (tokens.size() > max_tokens) {
        LOGw("Token count (%zu) exceeds max (%d), truncating", tokens.size(), max_tokens);
        tokens.resize(max_tokens);
    }
    const int n_tokens = (int) tokens.size();

    clear_embedding_kv_cache(g_embedding_context);

    // Create batch
    llama_batch batch = llama_batch_init((int) tokens.size(), 0, 1);
    for (int i = 0; i < (int) tokens.size(); i++) {
        common_batch_add(batch, tokens[i], i, {0}, true);
    }

    int n_outputs = 0;
    if (batch.logits) {
        for (int i = 0; i < batch.n_tokens; ++i) {
            if (batch.logits[i]) n_outputs++;
        }
    }
    LOGi("[EMB-CALL] n_tokens(before_trunc)=%d n_tokens=%d n_outputs=%d pooling_type=%s embd_dim=%d",
         n_tokens_before_trunc,
         n_tokens,
         n_outputs,
         embedding_pooling_type_to_cstr(g_embedding_pooling_type),
         llama_model_n_embd(g_embedding_model));
    if (n_outputs == 0) {
        LOGe("[EMB-ERROR] n_outputs==0 (no output marked)");
        llama_batch_free(batch);
        return nullptr;
    }

    // Decode
    int decode_result = llama_decode(g_embedding_context, batch);
    llama_batch_free(batch);
    if (decode_result != 0) {
        LOGe("llama_decode() failed for embedding with error code: %d", decode_result);
        LOGe("Token count: %d", n_tokens);
        return nullptr;
    }

    const int n_embd = llama_model_n_embd(g_embedding_model);
    if (n_embd < EMBEDDING_OUT_DIM) {
        LOGe("Native emb dim (%d) < required out dim (%d)", n_embd, EMBEDDING_OUT_DIM);
        return nullptr;
    }

    // For models with pooling enabled, use llama_get_embeddings_seq
    // which returns the pooled embedding for the sequence
    const float *embeddings = llama_get_embeddings_seq(g_embedding_context, 0);

    if (!embeddings) {
        LOGe("embeddings ptr is null (pooling/embeddings/seq mismatch)");
        return nullptr;
    }

    // Keep ragonly/mainapp behavior consistent: use first 384 dims and L2 normalize.
    double norm_all_sq = 0.0;
    for (int i = 0; i < n_embd; ++i) {
        norm_all_sq += (double) embeddings[i] * (double) embeddings[i];
    }

    double norm_sq = 0.0;
    for (int i = 0; i < EMBEDDING_OUT_DIM; ++i) {
        norm_sq += (double) embeddings[i] * (double) embeddings[i];
    }
    const double norm = sqrt(norm_sq);
    LOGi("native emb n_embd=%d norm_all=%f norm_384=%f first8=%f,%f,%f,%f,%f,%f,%f,%f",
         n_embd, sqrt(norm_all_sq), norm,
         embeddings[0], embeddings[1], embeddings[2], embeddings[3],
         embeddings[4], embeddings[5], embeddings[6], embeddings[7]);

    if (norm <= 0.0) {
        LOGe("[EMB-ERROR] norm_384==0.0 (true zero vector)");
        return nullptr;
    }

    std::vector<float> out(EMBEDDING_OUT_DIM);
    const float inv = (float) (1.0 / norm);
    for (int i = 0; i < EMBEDDING_OUT_DIM; ++i) {
        out[i] = embeddings[i] * inv;
    }

    // Convert to Java float array
    jfloatArray result = env->NewFloatArray(EMBEDDING_OUT_DIM);
    if (result == nullptr) {
        LOGe("Failed to create float array");
        return nullptr;
    }

    env->SetFloatArrayRegion(result, 0, EMBEDDING_OUT_DIM, out.data());

    // CRITICAL: Clear KV cache after each embedding to free memory
    // This prevents "failed to find a memory slot" errors on subsequent calls
    clear_embedding_kv_cache(g_embedding_context);
    LOGd("KV cache cleared for next embedding");

    return result;
}

/**
 * Unload embedding model
 */
extern "C"
JNIEXPORT void JNICALL
Java_com_example_llamacppondevice_rag_manager_EmbeddingManager_unloadEmbeddingModelNative(
    JNIEnv *, jobject /*unused*/) {

    std::lock_guard<std::mutex> lock(g_embedding_mutex);

    if (g_embedding_context) {
        llama_free(g_embedding_context);
        g_embedding_context = nullptr;
        LOGi("Embedding context freed");
    }

    if (g_embedding_model) {
        llama_model_free(g_embedding_model);
        g_embedding_model = nullptr;
        LOGi("Embedding model freed");
    }
}
