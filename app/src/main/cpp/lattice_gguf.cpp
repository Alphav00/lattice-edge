// JNI bridge for dev.lattice.edge.engine.LlamaCppJniBackend (issue #31).
// One model + one context at a time; GgufEngine's Mutex serialises calls, g_mu guards the globals too.
// All text crosses JNI as UTF-8 byte arrays: JNI's NewStringUTF/GetStringUTFChars use modified
// UTF-8, which corrupts 4-byte characters such as emoji.
#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "lattice_gguf"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr uint32_t kContextTokens = 8192;
constexpr uint32_t kBatchTokens = 512;

// Return codes of nativeGenerate below zero; mirrored in LlamaCppJniBackend.
constexpr jint kErrNotLoaded = -1;
constexpr jint kErrTokenize = -2;
constexpr jint kErrDecode = -3;
constexpr jint kErrSink = -4;
constexpr jint kErrPromptTooLong = -5;

std::mutex g_mu;
bool g_backend_ready = false;
llama_model *g_model = nullptr;
llama_context *g_ctx = nullptr;
// Tokens now held in the KV cache for sequence 0, in order. The next turn keeps the part of its prompt
// that matches this and processes only the rest (the same prefix reuse llama.cpp's own server does).
std::vector<llama_token> g_cached;

void free_locked() {
    g_cached.clear();
    if (g_ctx != nullptr) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model != nullptr) { llama_model_free(g_model); g_model = nullptr; }
}

std::string bytes_to_string(JNIEnv *env, jbyteArray arr) {
    if (arr == nullptr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

jbyteArray string_to_bytes(JNIEnv *env, const char *data, size_t len) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
    if (arr != nullptr && len > 0) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte *>(data));
    }
    return arr;
}

// Length of the longest prefix of s that does not end inside a UTF-8 multi-byte sequence.
size_t utf8_complete_prefix(const std::string &s) {
    const size_t n = s.size();
    for (size_t back = 1; back <= 4 && back <= n; ++back) {
        const auto c = static_cast<unsigned char>(s[n - back]);
        if ((c & 0xC0) == 0x80) continue;  // continuation byte: keep looking for the lead byte
        size_t need = 1;
        if ((c & 0xE0) == 0xC0) need = 2;
        else if ((c & 0xF0) == 0xE0) need = 3;
        else if ((c & 0xF8) == 0xF0) need = 4;
        return back >= need ? n : n - back;
    }
    return n;  // malformed tail; let the Kotlin decoder substitute U+FFFD
}

// Calls sink.onBytes(byte[]) -> boolean. Returns false when Kotlin asks to stop or threw.
bool emit(JNIEnv *env, jobject sink, jmethodID on_bytes, const char *data, size_t len) {
    jbyteArray arr = string_to_bytes(env, data, len);
    if (arr == nullptr) return false;
    const jboolean keep_going = env->CallBooleanMethod(sink, on_bytes, arr);
    env->DeleteLocalRef(arr);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return keep_going == JNI_TRUE;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_lattice_edge_engine_LlamaCppJniBackend_nativeLoad(
        JNIEnv *env, jobject /*thiz*/, jbyteArray path_utf8, jint threads) {
    std::lock_guard<std::mutex> lock(g_mu);
    free_locked();
    if (!g_backend_ready) {
        llama_backend_init();
        g_backend_ready = true;
    }
    const std::string path = bytes_to_string(env, path_utf8);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;  // CPU build: no GPU backend is compiled in
    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (g_model == nullptr) {
        LOGE("model load failed: %s", path.c_str());
        return JNI_FALSE;
    }

    llama_context_params cparams = llama_context_default_params();
    // n_ctx_train guard (PR 249 m1): a model trained on a shorter context degrades past it, so
    // never open a window larger than the model's. Mirrored by GgufEngine.contextFor.
    const int32_t n_ctx_train = llama_model_n_ctx_train(g_model);
    cparams.n_ctx = (n_ctx_train > 0 && static_cast<uint32_t>(n_ctx_train) < kContextTokens)
            ? static_cast<uint32_t>(n_ctx_train) : kContextTokens;
    cparams.n_batch = kBatchTokens;
    cparams.n_ubatch = kBatchTokens;
    cparams.n_threads = std::max(1, static_cast<int>(threads));
    cparams.n_threads_batch = cparams.n_threads;
    g_ctx = llama_init_from_model(g_model, cparams);
    if (g_ctx == nullptr) {
        LOGE("context init failed");
        free_locked();
        return JNI_FALSE;
    }
    LOGI("loaded %s (n_ctx=%u, n_ctx_train=%d, threads=%d)", path.c_str(), llama_n_ctx(g_ctx), n_ctx_train, cparams.n_threads);
    return JNI_TRUE;
}

// Formats a chat with the model's own template (GGUF metadata tokenizer.chat_template).
// Returns null when the model has no template or llama.cpp does not support it.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_lattice_edge_engine_LlamaCppJniBackend_nativeFormatChat(
        JNIEnv *env, jobject /*thiz*/, jobjectArray roles, jobjectArray contents) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_model == nullptr || roles == nullptr || contents == nullptr) return nullptr;
    const char *tmpl = llama_model_chat_template(g_model, nullptr);
    if (tmpl == nullptr) {
        LOGI("chat template: none in model, using generic prompt");
        return nullptr;
    }

    const jsize n = std::min(env->GetArrayLength(roles), env->GetArrayLength(contents));
    std::vector<std::string> role_store, content_store;
    role_store.reserve(n);
    content_store.reserve(n);
    size_t total = 0;
    for (jsize i = 0; i < n; ++i) {
        auto r = static_cast<jbyteArray>(env->GetObjectArrayElement(roles, i));
        auto c = static_cast<jbyteArray>(env->GetObjectArrayElement(contents, i));
        role_store.push_back(bytes_to_string(env, r));
        content_store.push_back(bytes_to_string(env, c));
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
        total += role_store.back().size() + content_store.back().size();
    }
    std::vector<llama_chat_message> msgs;
    msgs.reserve(n);
    for (jsize i = 0; i < n; ++i) {
        msgs.push_back({role_store[i].c_str(), content_store[i].c_str()});
    }

    std::vector<char> buf(2 * total + 256);
    int32_t len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true,
                                            buf.data(), static_cast<int32_t>(buf.size()));
    if (len < 0) {
        LOGI("chat template: not supported by llama.cpp, using generic prompt");
        return nullptr;
    }
    if (static_cast<size_t>(len) > buf.size()) {
        buf.resize(static_cast<size_t>(len));
        len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true,
                                        buf.data(), static_cast<int32_t>(buf.size()));
        if (len < 0) return nullptr;
    }
    return string_to_bytes(env, buf.data(), static_cast<size_t>(len));
}

// Streams up to max_tokens new tokens to sink.onBytes(byte[]). sink returning false cancels:
// it is also polled with an empty array between prompt batches so a long prefill can stop early.
// Returns the number of generated tokens, or a negative kErr* code.
extern "C" JNIEXPORT jint JNICALL
Java_dev_lattice_edge_engine_LlamaCppJniBackend_nativeGenerate(
        JNIEnv *env, jobject /*thiz*/, jbyteArray prompt_utf8, jint max_tokens,
        jfloat temperature, jfloat top_p, jint top_k, jfloat repeat_penalty, jint seed, jobject sink) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_model == nullptr || g_ctx == nullptr) return kErrNotLoaded;

    jclass sink_cls = env->GetObjectClass(sink);
    jmethodID on_bytes = env->GetMethodID(sink_cls, "onBytes", "([B)Z");
    jmethodID on_truncated = env->GetMethodID(sink_cls, "onTruncated", "(I)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(sink_cls);
    if (on_bytes == nullptr) {
        return kErrSink;
    }

    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    const std::string prompt = bytes_to_string(env, prompt_utf8);

    const int32_t needed = -llama_tokenize(vocab, prompt.data(), static_cast<int32_t>(prompt.size()),
                                           nullptr, 0, true, true);
    if (needed <= 0) return kErrTokenize;
    std::vector<llama_token> tokens(static_cast<size_t>(needed));
    if (llama_tokenize(vocab, prompt.data(), static_cast<int32_t>(prompt.size()),
                       tokens.data(), needed, true, true) < 0) {
        return kErrTokenize;
    }

    const int32_t n_ctx = static_cast<int32_t>(llama_n_ctx(g_ctx));
    const int32_t budget = std::clamp(static_cast<int32_t>(max_tokens), 1, n_ctx / 2);
    const auto max_prompt = static_cast<size_t>(n_ctx - budget);
    if (tokens.size() > max_prompt) {
        const size_t drop = tokens.size() - max_prompt;
        LOGE("prompt exceeds context window: %zu tokens > %zu max_prompt (would truncate by %zu)",
             tokens.size(), max_prompt, drop);
        if (on_truncated != nullptr) {
            env->CallVoidMethod(sink, on_truncated, static_cast<jint>(drop));
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        return kErrPromptTooLong;
    }

    // Prefix reuse: keep the cached tokens that match the start of this prompt. The last prompt token is
    // always processed again so the sampler has logits for it. Anything that fails to trim starts clean.
    llama_memory_t mem = llama_get_memory(g_ctx);
    size_t common = 0;
    {
        const size_t limit = std::min(g_cached.size(), tokens.size() - 1);
        while (common < limit && g_cached[common] == tokens[common]) ++common;
    }
    if (common > 0) {
        if (common < g_cached.size() && !llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common), -1)) common = 0;
    }
    if (common == 0) llama_memory_clear(mem, true);
    g_cached.resize(common);
    LOGI("prefix reuse: %zu of %zu prompt tokens", common, tokens.size());
    llama_batch_ext *batch = llama_batch_ext_init(g_ctx);
    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    // Sampling settings from GenerationOptions (#52); Kotlin passes the defaults for unset fields.
    // Penalties run after top-k so they do not scan the whole vocabulary.
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(std::max(1, static_cast<int>(top_k))));
    if (repeat_penalty > 1.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_penalties(
                llama_vocab_n_tokens(vocab), 64, repeat_penalty, 0.0f, 0.0f));
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.05f, 1));
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(seed >= 0 ? static_cast<uint32_t>(seed) : LLAMA_DEFAULT_SEED));
    }

    jint result = 0;
    llama_pos pos = static_cast<llama_pos>(common);
    const size_t batch_cap = llama_n_batch(g_ctx);

    // Prefill in batches; logits only for the last prompt token.
    for (size_t start = common; start < tokens.size() && result == 0; start += batch_cap) {
        if (start > common && !emit(env, sink, on_bytes, "", 0)) { result = 0; goto done; }
        llama_batch_ext_clear(batch);
        const size_t end = std::min(tokens.size(), start + batch_cap);
        for (size_t i = start; i < end; ++i) {
            const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
            if (idx < 0) { result = kErrDecode; goto done; }
            llama_batch_ext_set_pos(batch, idx, &pos);
            ++pos;
            if (i + 1 == tokens.size()) llama_batch_ext_set_output_logits(batch, idx, true);
        }
        if (llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) { result = kErrDecode; goto done; }
        g_cached.insert(g_cached.end(), tokens.begin() + static_cast<std::ptrdiff_t>(start),
                        tokens.begin() + static_cast<std::ptrdiff_t>(end));
    }

    {
        std::string pending;
        std::vector<char> piece(256);
        jint generated = 0;
        // Last tokens of the reply, logged at the end to diagnose stray marker text (#47).
        constexpr size_t kTailLog = 8;
        std::vector<std::pair<llama_token, std::string>> tail_log;
        llama_token stop_token = LLAMA_TOKEN_NULL;
        while (generated < budget) {
            const llama_token tok = llama_sampler_sample(smpl, g_ctx, -1);
            if (llama_vocab_is_eog(vocab, tok)) { stop_token = tok; break; }
            int32_t n = llama_token_to_piece(vocab, tok, piece.data(), static_cast<int32_t>(piece.size()), 0, false);
            if (n < 0) {
                piece.resize(static_cast<size_t>(-n));
                n = llama_token_to_piece(vocab, tok, piece.data(), static_cast<int32_t>(piece.size()), 0, false);
            }
            if (n > 0) pending.append(piece.data(), static_cast<size_t>(n));
            ++generated;
            tail_log.emplace_back(tok, n > 0 ? std::string(piece.data(), static_cast<size_t>(n)) : std::string());
            if (tail_log.size() > kTailLog) tail_log.erase(tail_log.begin());

            const size_t ready = utf8_complete_prefix(pending);
            if (ready > 0) {
                if (!emit(env, sink, on_bytes, pending.data(), ready)) { pending.clear(); break; }
                pending.erase(0, ready);
            }

            llama_batch_ext_clear(batch);
            const int32_t idx = llama_batch_ext_add_token(batch, 0, tok);
            if (idx < 0) { result = kErrDecode; goto done; }
            llama_batch_ext_set_pos(batch, idx, &pos);
            ++pos;
            llama_batch_ext_set_output_logits(batch, idx, true);
            if (llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) { result = kErrDecode; goto done; }
            g_cached.push_back(tok);
        }
        if (!pending.empty()) emit(env, sink, on_bytes, pending.data(), pending.size());
        for (const auto &[id, text] : tail_log) LOGI("tail token %d piece=\"%s\"", id, text.c_str());
        LOGI("generated %d tokens, stop token %d", generated, stop_token);
        result = generated;
    }

done:
    if (result < 0) g_cached.clear();  // the cache state is unknown after a failed decode
    llama_sampler_free(smpl);
    llama_batch_ext_free(batch);
    return result;
}

// Timed speed test with a synthetic prompt (#144), no text in or out. Prefills prefill_tokens in
// batches, then greedy-decodes decode_tokens. Returns [prefill ms, first-token ms, decode ms, decoded, prefilled],
// or null when nothing is loaded or a decode fails. The cache is cleared before and after.
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_dev_lattice_edge_engine_LlamaCppJniBackend_nativeBench(
        JNIEnv *env, jobject /*thiz*/, jint prefill_tokens, jint decode_tokens) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (g_model == nullptr || g_ctx == nullptr) return nullptr;
    using Clock = std::chrono::steady_clock;
    const auto ms_since = [](Clock::time_point t) {
        return std::chrono::duration<double, std::milli>(Clock::now() - t).count();
    };

    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    const int32_t n_ctx = static_cast<int32_t>(llama_n_ctx(g_ctx));
    const int32_t n_decode = std::clamp(static_cast<int32_t>(decode_tokens), 1, n_ctx / 4);
    const int32_t n_prefill = std::clamp(static_cast<int32_t>(prefill_tokens), 1, n_ctx - n_decode - 1);
    const int32_t span = std::max(1, std::min(n_vocab - 100, 1000));

    g_cached.clear();
    llama_memory_t mem = llama_get_memory(g_ctx);
    llama_memory_clear(mem, true);
    llama_batch_ext *batch = llama_batch_ext_init(g_ctx);
    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    bool ok = true;
    double prefill_ms = 0.0, first_ms = 0.0, decode_ms = 0.0;
    int32_t decoded = 0;
    llama_pos pos = 0;
    const size_t batch_cap = llama_n_batch(g_ctx);
    const auto t0 = Clock::now();

    for (int32_t start = 0; start < n_prefill && ok; start += static_cast<int32_t>(batch_cap)) {
        llama_batch_ext_clear(batch);
        const int32_t end = std::min(n_prefill, start + static_cast<int32_t>(batch_cap));
        for (int32_t i = start; i < end; ++i) {
            const llama_token t = n_vocab > 101 ? static_cast<llama_token>(100 + (i * 31) % span) : 1;
            const int32_t idx = llama_batch_ext_add_token(batch, 0, t);
            if (idx < 0) { ok = false; break; }
            llama_batch_ext_set_pos(batch, idx, &pos);
            ++pos;
            if (i + 1 == n_prefill) llama_batch_ext_set_output_logits(batch, idx, true);
        }
        if (ok && llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) ok = false;
    }
    if (ok) prefill_ms = ms_since(t0);

    const auto t1 = Clock::now();
    while (ok && decoded < n_decode) {
        const llama_token tok = llama_sampler_sample(smpl, g_ctx, -1);
        ++decoded;
        if (decoded == 1) first_ms = ms_since(t0);
        llama_batch_ext_clear(batch);
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tok);
        if (idx < 0) { ok = false; break; }
        llama_batch_ext_set_pos(batch, idx, &pos);
        ++pos;
        llama_batch_ext_set_output_logits(batch, idx, true);
        if (llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) ok = false;
    }
    if (ok) decode_ms = ms_since(t1);

    llama_sampler_free(smpl);
    llama_batch_ext_free(batch);
    llama_memory_clear(mem, true);
    if (!ok) return nullptr;

    const jdouble out[5] = {prefill_ms, first_ms, decode_ms, static_cast<jdouble>(decoded), static_cast<jdouble>(n_prefill)};
    jdoubleArray arr = env->NewDoubleArray(5);
    if (arr != nullptr) env->SetDoubleArrayRegion(arr, 0, 5, out);
    return arr;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_lattice_edge_engine_LlamaCppJniBackend_nativeUnload(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mu);
    free_locked();
}

// n_ctx of the loaded context, or 0 when none is loaded. Read by LlamaCppJniBackend.contextTokens.
extern "C" JNIEXPORT jint JNICALL
Java_dev_lattice_edge_engine_LlamaCppJniBackend_nativeContextTokens(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mu);
    return g_ctx == nullptr ? 0 : static_cast<jint>(llama_n_ctx(g_ctx));
}

// Exact token count using the loaded model's vocabulary, or -1 when no model is loaded.
extern "C" JNIEXPORT jint JNICALL
Java_dev_lattice_edge_engine_LlamaCppJniBackend_nativeCountTokens(
        JNIEnv *env, jobject /*thiz*/, jbyteArray text_utf8) {
    // Never wait: g_mu is held for a whole generation or load, and the keyboard calls this from
    // the UI thread. Busy means -1, and the caller falls back to the estimate.
    std::unique_lock<std::mutex> lock(g_mu, std::try_to_lock);
    if (!lock.owns_lock()) return -1;
    if (g_model == nullptr) return -1;
    const std::string text = bytes_to_string(env, text_utf8);
    if (text.empty()) return 0;
    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    if (vocab == nullptr) return -1;
    const int32_t rc = llama_tokenize(
            vocab, text.data(), static_cast<int32_t>(text.size()), nullptr, 0, false, true);
    if (rc == INT32_MIN) return -1;
    return rc < 0 ? static_cast<jint>(-rc) : static_cast<jint>(rc);
}
