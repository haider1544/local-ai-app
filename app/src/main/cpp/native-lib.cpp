#include <jni.h>
#include <string>
#include <vector>
#include <atomic>
#include <mutex>
#include <random>
#include <algorithm>
#include <cstdio>
#include <cerrno>
#include <cstring>
#include <android/log.h>
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

namespace {
    std::mutex g_mutex;
    std::mutex g_log_mutex;
    std::once_flag g_backend_init_flag;
    llama_model* g_model = nullptr;
    llama_context* g_ctx = nullptr;
    mtmd_context* g_mtmd = nullptr;
    std::atomic<bool> g_stop_requested{false};
    int g_threads = 7;
    std::string g_last_error = "لا يوجد خطأ مسجل";
    std::string g_llama_logs;

    void set_last_error(const std::string& msg) {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        g_last_error = msg;
    }

    std::string get_recent_logs() {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        return g_llama_logs.size() > 350 ? g_llama_logs.substr(g_llama_logs.size() - 350) : g_llama_logs;
    }

    void free_vision_locked() {
        if (g_mtmd != nullptr) { mtmd_free(g_mtmd); g_mtmd = nullptr; }
    }

    void free_loaded_locked() {
        free_vision_locked();
        if (g_ctx != nullptr) { llama_free(g_ctx); g_ctx = nullptr; }
        if (g_model != nullptr) { llama_model_free(g_model); g_model = nullptr; }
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
            size_t len = utf8_char_len(static_cast<unsigned char>(buffer[i]));
            if (len == 0) { i += 1; continue; }
            if (i + len > buffer.size()) break;
            bool ok = true;
            for (size_t j = 1; j < len; ++j) {
                if ((static_cast<unsigned char>(buffer[i + j]) & 0xC0) != 0x80) { ok = false; break; }
            }
            if (!ok) { i += 1; continue; }
            valid.append(buffer, i, len);
            i += len;
        }
        buffer.erase(0, i);
        return valid;
    }

    void trim_stop_markers(std::string& text, bool& hit_stop) {
        const char* markers[] = {"<|im_end|>", "<|eot_id|>", "<end_of_turn>", "</s>"};
        for (const char* marker : markers) {
            size_t pos = text.find(marker);
            if (pos != std::string::npos) { text.erase(pos); hit_stop = true; }
        }
    }

    bool try_create_context_locked(int n_ctx, int n_batch, int threads) {
        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = n_ctx;
        cparams.n_batch = n_batch;
        cparams.n_ubatch = n_batch;
        cparams.n_threads = threads;
        cparams.n_threads_batch = threads;
        cparams.type_k = GGML_TYPE_Q8_0;
        cparams.type_v = GGML_TYPE_Q8_0;
        g_ctx = llama_init_from_model(g_model, cparams);
        return g_ctx != nullptr;
    }

    bool check_gguf_header(const std::string& path, std::string& err_out) {
        FILE* fp = std::fopen(path.c_str(), "rb");
        if (!fp) { err_out = "تعذر فتح الملف [" + path + "] السبب: " + std::strerror(errno); return false; }
        char magic[5] = {0};
        size_t rb = std::fread(magic, 1, 4, fp);
        std::fclose(fp);
        if (rb != 4 || std::string(magic, 4) != "GGUF") { err_out = "ترويسة الملف ليست GGUF صالحة"; return false; }
        return true;
    }
}

extern "C" JNIEXPORT jstring JNICALL Java_com_example_localai_NativeEngine_getLastError(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    return env->NewStringUTF(g_last_error.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_example_localai_NativeEngine_loadModel(JNIEnv* env, jobject, jstring modelPath, jint threads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    std::call_once(g_backend_init_flag, []() {
        llama_log_set([](enum ggml_log_level level, const char* text, void*) {
            if (text && (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN)) {
                std::lock_guard<std::mutex> llock(g_log_mutex);
                if (g_llama_logs.size() < 2000) g_llama_logs += text;
            }
        }, nullptr);
        llama_backend_init();
    });
    { std::lock_guard<std::mutex> llock(g_log_mutex); g_llama_logs.clear(); g_last_error.clear(); }
    free_loaded_locked();

    const char* path_c = env->GetStringUTFChars(modelPath, nullptr);
    if (!path_c) { set_last_error("المسار فارغ"); return JNI_FALSE; }
    std::string path(path_c);
    env->ReleaseStringUTFChars(modelPath, path_c);

    std::string header_err;
    if (!check_gguf_header(path, header_err)) { set_last_error(header_err); return JNI_FALSE; }

    g_threads = (threads > 0) ? threads : 7;
    g_stop_requested.store(false);
    g_model = llama_model_load_from_file(path.c_str(), llama_model_default_params());
    if (!g_model) { set_last_error("فشل قراءة الأوزان | " + get_recent_logs()); return JNI_FALSE; }

    if (try_create_context_locked(4096, 512, g_threads) || try_create_context_locked(2048, 512, g_threads) || try_create_context_locked(1024, 256, g_threads)) {
        return JNI_TRUE;
    }
    set_last_error("فشل حجز ذاكرة السياق | " + get_recent_logs());
    free_loaded_locked();
    return JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_example_localai_NativeEngine_loadVisionProjector(JNIEnv* env, jobject, jstring mmprojPath, jint threads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model) { set_last_error("حمّل النموذج الأساسي أولاً."); return JNI_FALSE; }
    free_vision_locked();
    const char* path_c = env->GetStringUTFChars(mmprojPath, nullptr);
    if (!path_c) return JNI_FALSE;
    std::string path(path_c);
    env->ReleaseStringUTFChars(mmprojPath, path_c);

    std::string header_err;
    if (!check_gguf_header(path, header_err)) { set_last_error(header_err); return JNI_FALSE; }

    mtmd_context_params vp = mtmd_context_params_default();
    vp.use_gpu = false;
    vp.print_timings = false;
    vp.n_threads = (threads > 0) ? threads : g_threads;
    g_mtmd = mtmd_init_from_file(path.c_str(), g_model, vp);
    if (!g_mtmd) { set_last_error("فشل تهيئة ملف mmproj | " + get_recent_logs()); return JNI_FALSE; }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL Java_com_example_localai_NativeEngine_unloadVisionProjector(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    free_vision_locked();
}

extern "C" JNIEXPORT jstring JNICALL Java_com_example_localai_NativeEngine_generateReplyStream(JNIEnv* env, jobject, jstring formattedPrompt, jbyteArray imageRgb, jint imgWidth, jint imgHeight, jint threads, jint maxTokens, jfloat temperature, jobject callback) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) return env->NewStringUTF("خطأ: لم يتم تحميل أي نموذج بعد.");
    const char* prompt_c = env->GetStringUTFChars(formattedPrompt, nullptr);
    if (!prompt_c) return env->NewStringUTF("");
    std::string prompt(prompt_c);
    env->ReleaseStringUTFChars(formattedPrompt, prompt_c);

    std::vector<unsigned char> rgb_buf;
    if (imageRgb != nullptr && imgWidth > 0 && imgHeight > 0) {
        jsize len = env->GetArrayLength(imageRgb);
        if (len == imgWidth * imgHeight * 3) {
            rgb_buf.resize(len);
            env->GetByteArrayRegion(imageRgb, 0, len, reinterpret_cast<jbyte*>(rgb_buf.data()));
        }
    }

    g_stop_requested.store(false);
    int active_threads = (threads > 0) ? threads : g_threads;
    llama_set_n_threads(g_ctx, active_threads, active_threads);
    llama_memory_clear(llama_get_memory(g_ctx), true);

    jclass cb_class = callback ? env->GetObjectClass(callback) : nullptr;
    jmethodID on_token_mid = cb_class ? env->GetMethodID(cb_class, "onToken", "(Ljava/lang/String;)V") : nullptr;
    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    if (!vocab) return env->NewStringUTF("تعذر قراءة قاموس النموذج.");

    const int n_ctx = static_cast<int>(llama_n_ctx(g_ctx));
    const int batch_cap = std::max(1, static_cast<int>(llama_n_batch(g_ctx)));
    int n_prompt_tokens = 0;

    if (!rgb_buf.empty()) {
        if (!g_mtmd) return env->NewStringUTF("خطأ: لتحليل الصور اختر ملف الرؤية (mmproj-*.gguf) أولاً من الإعدادات.");
        const char* marker = mtmd_default_marker();
        size_t pos = prompt.find("<__image__>");
        if (pos != std::string::npos) prompt.replace(pos, 11, marker);
        else prompt = std::string(marker) + "\n" + prompt;

        mtmd_bitmap* bmp = mtmd_bitmap_init(static_cast<uint32_t>(imgWidth), static_cast<uint32_t>(imgHeight), rgb_buf.data());
        if (!bmp) return env->NewStringUTF("تعذر قراءة ملف الصورة.");
        mtmd_input_chunks* chunks = mtmd_input_chunks_init();
        mtmd_input_text in_text{ prompt.c_str(), true, true };
        const mtmd_bitmap* bitmaps[1] = { bmp };
        int32_t tr = mtmd_tokenize(g_mtmd, chunks, &in_text, bitmaps, 1);
        mtmd_bitmap_free(bmp);
        if (tr != 0) { mtmd_input_chunks_free(chunks); return env->NewStringUTF("فشل ترميز الصورة."); }
        llama_pos new_past = 0;
        int32_t er = mtmd_helper_eval_chunks(g_mtmd, g_ctx, chunks, 0, 0, batch_cap, true, &new_past);
        mtmd_input_chunks_free(chunks);
        if (er != 0) return env->NewStringUTF("فشل معالجة الصورة (تأكد أن ملف mmproj يطابق النموذج).");
        n_prompt_tokens = static_cast<int>(new_past);
    } else {
        std::vector<llama_token> tokens(prompt.size() + 32);
        n_prompt_tokens = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
        if (n_prompt_tokens < 0) {
            tokens.resize(-n_prompt_tokens);
            n_prompt_tokens = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
        }
        if (n_prompt_tokens <= 0) return env->NewStringUTF("تعذر تحليل النص المدخل.");
        tokens.resize(n_prompt_tokens);
        int max_prompt = n_ctx - 64;
        if (n_prompt_tokens > max_prompt && max_prompt > 0) {
            tokens.erase(tokens.begin(), tokens.begin() + (n_prompt_tokens - max_prompt));
            n_prompt_tokens = static_cast<int>(tokens.size());
        }
        for (int i = 0; i < n_prompt_tokens; i += batch_cap) {
            if (g_stop_requested.load()) return env->NewStringUTF("");
            int chunk = std::min(batch_cap, n_prompt_tokens - i);
            if (llama_decode(g_ctx, llama_batch_get_one(tokens.data() + i, chunk)) != 0) return env->NewStringUTF("خطأ أثناء معالجة المدخلات.");
        }
    }

    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.05f) llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(std::random_device{}()));
    }

    std::string full_output, utf8_pending;
    int limit = std::min(maxTokens > 0 ? maxTokens : 512, n_ctx - n_prompt_tokens - 4);
    for (int step = 0; step < limit; ++step) {
        if (g_stop_requested.load()) break;
        llama_token next_id = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, next_id)) break;
        char buf[256];
        int plen = llama_token_to_piece(vocab, next_id, buf, sizeof(buf), 0, false);
        if (plen > 0) {
            utf8_pending.append(buf, plen);
            std::string ready = extract_valid_utf8(utf8_pending);
            if (!ready.empty()) {
                full_output += ready;
                bool hit = false;
                trim_stop_markers(full_output, hit);
                if (hit) break;
                if (callback && on_token_mid) {
                    jstring jp = env->NewStringUTF(ready.c_str());
                    env->CallVoidMethod(callback, on_token_mid, jp);
                    env->DeleteLocalRef(jp);
                }
            }
        }
        if (llama_decode(g_ctx, llama_batch_get_one(&next_id, 1)) != 0) break;
    }
    llama_sampler_free(smpl);
    return env->NewStringUTF(full_output.c_str());
}

extern "C" JNIEXPORT jstring JNICALL Java_com_example_localai_NativeEngine_generateReply(JNIEnv* env, jobject thiz, jstring prompt, jstring imagePath, jint threads, jint maxTokens) {
    return Java_com_example_localai_NativeEngine_generateReplyStream(env, thiz, prompt, nullptr, 0, 0, threads, maxTokens, 0.7f, nullptr);
}
extern "C" JNIEXPORT void JNICALL Java_com_example_localai_NativeEngine_stopGeneration(JNIEnv*, jobject) { g_stop_requested.store(true); }
extern "C" JNIEXPORT void JNICALL Java_com_example_localai_NativeEngine_unloadModel(JNIEnv*, jobject) {
    g_stop_requested.store(true);
    std::lock_guard<std::mutex> lock(g_mutex);
    free_loaded_locked();
}
