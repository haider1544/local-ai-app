#include <jni.h>
#include <string>
#include <vector>
#include <atomic>
#include <mutex>
#include <cmath>
#include <random>
#include <algorithm>
#include <android/log.h>
#include "llama.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LocalAI_Native", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "LocalAI_Native", __VA_ARGS__)

namespace {
    std::mutex g_mutex;
    std::once_flag g_backend_init_flag;
    llama_model* g_model = nullptr;
    llama_context* g_ctx = nullptr;
    std::atomic<bool> g_stop_requested{false};
    int g_threads = 4;

    void free_loaded_locked() {
        if (g_ctx != nullptr) {
            llama_free(g_ctx);
            g_ctx = nullptr;
        }
        if (g_model != nullptr) {
#if defined(LLAMA_API_VERSION) || defined(llama_model_free)
            llama_model_free(g_model);
#else
            llama_free_model(g_model);
#endif
            g_model = nullptr;
        }
    }

    llama_model* load_model_compat(const char* path, llama_model_params mparams) {
#if defined(LLAMA_API_VERSION)
        return llama_model_load_from_file(path, mparams);
#else
        return llama_load_model_from_file(path, mparams);
#endif
    }

    llama_context* new_ctx_compat(llama_model* model, llama_context_params cparams) {
#if defined(LLAMA_API_VERSION)
        return llama_init_from_model(model, cparams);
#else
        return llama_new_context_with_model(model, cparams);
#endif
    }

    int get_vocab_size_compat(const llama_model* model) {
#if defined(LLAMA_API_VERSION)
        const llama_vocab* vocab = llama_model_get_vocab(model);
        return vocab ? llama_vocab_n_tokens(vocab) : 0;
#else
        return llama_n_vocab(model);
#endif
    }

    bool is_eog_compat(const llama_model* model, llama_token token) {
#if defined(LLAMA_API_VERSION)
        const llama_vocab* vocab = llama_model_get_vocab(model);
        return vocab ? llama_vocab_is_eog(vocab, token) : false;
#else
        return llama_token_is_eog(model, token);
#endif
    }

    int token_to_piece_compat(const llama_model* model, llama_token token, char* buf, int length) {
#if defined(LLAMA_API_VERSION)
        const llama_vocab* vocab = llama_model_get_vocab(model);
        return vocab ? llama_token_to_piece(vocab, token, buf, length, 0, true) : -1;
#else
        return llama_token_to_piece(model, token, buf, length, 0, true);
#endif
    }

    size_t utf8_char_len(unsigned char lead) {
        if ((lead & 0x80) == 0x00) return 1;
        if ((lead & 0xE0) == 0xC0) return 2;
        if ((lead & 0xF0) == 0xE0) return 3;
        if ((lead & 0xF8) == 0xF0) return 4;
        return 0;
    }

    std::string extract_valid_utf8(std::string& buffer) {
        std::string valid;
        size_t i = 0;
        while (i < buffer.size()) {
            unsigned char c = static_cast<unsigned char>(buffer[i]);
            size_t len = utf8_char_len(c);
            if (len == 0) {
                i += 1;
                continue;
            }
            if (i + len > buffer.size()) {
                break;
            }
            bool ok = true;
            for (size_t j = 1; j < len; ++j) {
                if ((static_cast<unsigned char>(buffer[i + j]) & 0xC0) != 0x80) {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                i += 1;
                continue;
            }
            valid.append(buffer, i, len);
            i += len;
        }
        buffer.erase(0, i);
        return valid;
    }

    llama_token sample_token(llama_context* ctx, llama_model* model, int batch_idx, float temp, std::mt19937& rng) {
        const int n_vocab = get_vocab_size_compat(model);
        const float* logits = llama_get_logits_ith(ctx, batch_idx);
        if (n_vocab <= 0 || !logits) {
            return 0;
        }

        if (temp <= 0.05f) {
            int best_id = 0;
            float best_val = logits[0];
            for (int i = 1; i < n_vocab; ++i) {
                if (logits[i] > best_val) {
                    best_val = logits[i];
                    best_id = i;
                }
            }
            return static_cast<llama_token>(best_id);
        }

        const int top_k = std::min(40, n_vocab);
        std::vector<std::pair<float, int>> candidates(n_vocab);
        for (int i = 0; i < n_vocab; ++i) {
            candidates[i] = {logits[i], i};
        }
        std::partial_sort(candidates.begin(), candidates.begin() + top_k, candidates.end(),
                          [](const auto& a, const auto& b) { return a.first > b.first; });

        float max_logit = candidates[0].first;
        std::vector<double> probs(top_k);
        double sum = 0.0;
        for (int i = 0; i < top_k; ++i) {
            double p = std::exp((candidates[i].first - max_logit) / temp);
            probs[i] = p;
            sum += p;
        }
        std::uniform_real_distribution<double> dist(0.0, sum);
        double r = dist(rng);
        double acc = 0.0;
        for (int i = 0; i < top_k; ++i) {
            acc += probs[i];
            if (r <= acc) {
                return static_cast<llama_token>(candidates[i].second);
            }
        }
        return static_cast<llama_token>(candidates[0].second);
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_example_localai_NativeEngine_loadModel(
        JNIEnv* env,
        jobject /* thiz */,
        jstring modelPath,
        jint threads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    std::call_once(g_backend_init_flag, []() {
        llama_backend_init();
    });

    free_loaded_locked();

    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    if (!path) return JNI_FALSE;

    g_threads = (threads > 0) ? threads : 4;
    g_stop_requested.store(false);
    LOGI("Loading GGUF model from: %s (threads=%d)", path, g_threads);

    llama_model_params mparams = llama_model_default_params();
    mparams.use_mmap = false;
    mparams.use_mlock = false;

    g_model = load_model_compat(path, mparams);
    if (!g_model) {
        LOGI("Retrying loadModel with use_mmap = true");
        mparams.use_mmap = true;
        g_model = load_model_compat(path, mparams);
    }
    env->ReleaseStringUTFChars(modelPath, path);

    if (!g_model) {
        LOGE("Failed to load model file");
        return JNI_FALSE;
    }

    int ctx_sizes[] = {1024, 512};
    for (int sz : ctx_sizes) {
        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = sz;
        cparams.n_batch = 128;
        cparams.n_threads = g_threads;
        cparams.n_threads_batch = g_threads;

        g_ctx = new_ctx_compat(g_model, cparams);
        if (g_ctx != nullptr) {
            LOGI("Model loaded with n_ctx=%d", sz);
            return JNI_TRUE;
        }
    }

    LOGE("Failed to create llama context");
    free_loaded_locked();
    return JNI_FALSE;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_example_localai_NativeEngine_generateReplyStream(
        JNIEnv* env,
        jobject /* thiz */,
        jstring formattedPrompt,
        jint threads,
        jint maxTokens,
        jfloat temperature,
        jobject callback) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) {
        return env->NewStringUTF("خطأ: لم يتم تحميل أي نموذج بعد.");
    }

    const char* prompt_c = env->GetStringUTFChars(formattedPrompt, nullptr);
    if (!prompt_c) {
        return env->NewStringUTF("");
    }
    std::string prompt(prompt_c);
    env->ReleaseStringUTFChars(formattedPrompt, prompt_c);

    g_stop_requested.store(false);
    int active_threads = (threads > 0) ? threads : g_threads;
    llama_set_n_threads(g_ctx, active_threads, active_threads);
#if defined(LLAMA_API_VERSION)
    llama_memory_clear(llama_get_memory(g_ctx), true);
#else
    llama_kv_cache_clear(g_ctx);
#endif

    jclass cb_class = callback ? env->GetObjectClass(callback) : nullptr;
    jmethodID on_token_mid = cb_class ? env->GetMethodID(cb_class, "onToken", "(Ljava/lang/String;)V") : nullptr;

    const int n_ctx = static_cast<int>(llama_n_ctx(g_ctx));
    std::vector<llama_token> tokens(prompt.size() + 32);
#if defined(LLAMA_API_VERSION)
    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    int n_prompt_tokens = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            true,
            true
    );
    if (n_prompt_tokens < 0) {
        tokens.resize(-n_prompt_tokens);
        n_prompt_tokens = llama_tokenize(
                vocab,
                prompt.c_str(),
                static_cast<int32_t>(prompt.size()),
                tokens.data(),
                static_cast<int32_t>(tokens.size()),
                true,
                true
        );
    }
#else
    int n_prompt_tokens = llama_tokenize(
            g_model,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            true,
            true
    );
    if (n_prompt_tokens < 0) {
        tokens.resize(-n_prompt_tokens);
        n_prompt_tokens = llama_tokenize(
                g_model,
                prompt.c_str(),
                static_cast<int32_t>(prompt.size()),
                tokens.data(),
                static_cast<int32_t>(tokens.size()),
                true,
                true
        );
    }
#endif
    if (n_prompt_tokens <= 0) {
        return env->NewStringUTF("تعذر تحليل النص المدخل.");
    }
    tokens.resize(n_prompt_tokens);

    int max_prompt = n_ctx - 64;
    if (n_prompt_tokens > max_prompt && max_prompt > 0) {
        tokens.erase(tokens.begin(), tokens.begin() + (n_prompt_tokens - max_prompt));
        n_prompt_tokens = static_cast<int>(tokens.size());
    }

    llama_batch batch = llama_batch_init(128, 0, 1);

    for (int i = 0; i < n_prompt_tokens; i += 128) {
        if (g_stop_requested.load()) {
            llama_batch_free(batch);
            return env->NewStringUTF("");
        }
        int chunk = std::min(128, n_prompt_tokens - i);
        batch.n_tokens = chunk;
        for (int j = 0; j < chunk; ++j) {
            batch.token[j] = tokens[i + j];
            batch.pos[j] = i + j;
            batch.n_seq_id[j] = 1;
            batch.seq_id[j][0] = 0;
            batch.logits[j] = (i + j == n_prompt_tokens - 1) ? 1 : 0;
        }
        if (llama_decode(g_ctx, batch) != 0) {
            llama_batch_free(batch);
            return env->NewStringUTF("حدث خطأ أثناء معالجة المدخلات في المحرك.");
        }
    }

    std::mt19937 rng(std::random_device{}());
    std::string full_output;
    std::string utf8_pending;
    int n_cur = n_prompt_tokens;
    int limit = std::min(maxTokens > 0 ? maxTokens : 512, n_ctx - n_cur - 4);
    int last_logits_idx = batch.n_tokens - 1;

    for (int step = 0; step < limit; ++step) {
        if (g_stop_requested.load()) break;

        llama_token next_id = sample_token(g_ctx, g_model, last_logits_idx, temperature, rng);
        if (is_eog_compat(g_model, next_id)) {
            break;
        }

        char piece_buf[256];
        int piece_len = token_to_piece_compat(g_model, next_id, piece_buf, sizeof(piece_buf));
        if (piece_len > 0) {
            utf8_pending.append(piece_buf, piece_len);
            std::string ready = extract_valid_utf8(utf8_pending);
            if (!ready.empty()) {
                full_output += ready;
                size_t end_pos = full_output.find("<|im_end|>");
                if (end_pos != std::string::npos) {
                    full_output.erase(end_pos);
                    break;
                }
                if (callback && on_token_mid) {
                    jstring jpiece = env->NewStringUTF(ready.c_str());
                    env->CallVoidMethod(callback, on_token_mid, jpiece);
                    env->DeleteLocalRef(jpiece);
                }
            }
        }

        batch.n_tokens = 1;
        batch.token[0] = next_id;
        batch.pos[0] = n_cur;
        batch.n_seq_id[0] = 1;
        batch.seq_id[0][0] = 0;
        batch.logits[0] = 1;
        n_cur += 1;
        last_logits_idx = 0;

        if (llama_decode(g_ctx, batch) != 0) {
            break;
        }
    }

    llama_batch_free(batch);
    return env->NewStringUTF(full_output.c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_example_localai_NativeEngine_generateReply(
        JNIEnv* env,
        jobject thiz,
        jstring prompt,
        jstring /* imagePath */,
        jint threads,
        jint maxTokens) {
    return Java_com_example_localai_NativeEngine_generateReplyStream(
            env, thiz, prompt, threads, maxTokens, 0.7f, nullptr
    );
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_localai_NativeEngine_stopGeneration(
        JNIEnv* /* env */,
        jobject /* thiz */) {
    g_stop_requested.store(true);
    LOGI("stopGeneration requested");
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_localai_NativeEngine_unloadModel(
        JNIEnv* /* env */,
        jobject /* thiz */) {
    g_stop_requested.store(true);
    std::lock_guard<std::mutex> lock(g_mutex);
    free_loaded_locked();
    LOGI("Model unloaded");
}
