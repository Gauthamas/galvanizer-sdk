// llama.cpp bridge for galvanizer-mapper-slm: one base model, an optional LoRA adapter, a prompt prefix kept in the KV
// cache, then per call only the suffix is processed and decoded under a GBNF grammar (greedy). Same steps as
// scripts/galv_eval_cli.cpp.
#include <jni.h>
#include <string>
#include <vector>
#include <algorithm>
#include <atomic>
#include "llama.h"

struct Slm {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    llama_sampler *smpl = nullptr;
    llama_adapter_lora *lora = nullptr;
    int nPrefix = 0;
    std::atomic<bool> abort{false}; // set by cancel(): stops prefill (abort callback) and decode
};

static bool abortCb(void *d) { return ((Slm *) d)->abort.load(); }

static std::string str(JNIEnv *env, jstring s) {
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

static std::vector<llama_token> tokenize(const llama_vocab *v, const std::string &s, bool addSpecial) {
    int n = -llama_tokenize(v, s.c_str(), (int) s.size(), nullptr, 0, addSpecial, true);
    std::vector<llama_token> t(n);
    llama_tokenize(v, s.c_str(), (int) s.size(), t.data(), n, addSpecial, true);
    return t;
}

static bool decodeAll(llama_context *ctx, std::vector<llama_token> &t) {
    const int nb = (int) llama_n_batch(ctx);
    for (int i = 0; i < (int) t.size(); i += nb) {
        int n = std::min(nb, (int) t.size() - i);
        if (llama_decode(ctx, llama_batch_get_one(t.data() + i, n)) != 0) return false;
    }
    return true;
}

static double ms(int64_t a, int64_t b) { return (b - a) / 1000.0; }

extern "C" JNIEXPORT jlong JNICALL
Java_in_gauthama_galvanizer_slm_LlamaNative_load(JNIEnv *env, jobject, jstring path, jint threads, jint nCtx) {
    llama_backend_init();
    auto *g = new Slm();
    g->model = llama_model_load_from_file(str(env, path).c_str(), llama_model_default_params());
    if (!g->model) { delete g; return 0; }
    auto cp = llama_context_default_params();
    cp.n_ctx = nCtx;
    cp.n_batch = 512;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    g->ctx = llama_init_from_model(g->model, cp);
    if (!g->ctx) { llama_model_free(g->model); delete g; return 0; }
    g->vocab = llama_model_get_vocab(g->model);
    llama_set_abort_callback(g->ctx, abortCb, g);
    return (jlong) g;
}

// path == null detaches. Clears the KV cache (the cached prefix was computed with the old weights). Returns "" or an error.
extern "C" JNIEXPORT jstring JNICALL
Java_in_gauthama_galvanizer_slm_LlamaNative_setAdapter(JNIEnv *env, jobject, jlong h, jstring path) {
    auto *g = (Slm *) h;
    llama_set_adapters_lora(g->ctx, nullptr, 0, nullptr);
    if (g->lora) { llama_adapter_lora_free(g->lora); g->lora = nullptr; }
    llama_memory_seq_rm(llama_get_memory(g->ctx), -1, -1, -1);
    g->nPrefix = 0;
    if (!path) return env->NewStringUTF("");
    g->lora = llama_adapter_lora_init(g->model, str(env, path).c_str());
    if (!g->lora) return env->NewStringUTF("error: adapter did not load");
    float scale = 1.0f;
    if (llama_set_adapters_lora(g->ctx, &g->lora, 1, &scale) != 0) return env->NewStringUTF("error: adapter not set");
    return env->NewStringUTF("");
}

// Prefills the prefix (KV cache reset first) and builds the grammar sampler. Returns "tokens,ms" or "error: ...".
extern "C" JNIEXPORT jstring JNICALL
Java_in_gauthama_galvanizer_slm_LlamaNative_setPrefix(JNIEnv *env, jobject, jlong h, jstring prefix, jstring grammar) {
    auto *g = (Slm *) h;
    g->abort = false;
    llama_memory_seq_rm(llama_get_memory(g->ctx), -1, -1, -1);
    g->nPrefix = 0;
    auto t = tokenize(g->vocab, str(env, prefix), true);
    int64_t t0 = llama_time_us();
    if (!decodeAll(g->ctx, t)) {
        llama_memory_seq_rm(llama_get_memory(g->ctx), -1, -1, -1);
        return env->NewStringUTF(g->abort ? "aborted" : "error: prefix decode (context too small?)");
    }
    double pms = ms(t0, llama_time_us());
    g->nPrefix = (int) t.size();
    if (g->smpl) { llama_sampler_free(g->smpl); g->smpl = nullptr; }
    auto *gr = llama_sampler_init_grammar(g->vocab, str(env, grammar).c_str(), "root");
    if (!gr) return env->NewStringUTF("error: grammar");
    g->smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(g->smpl, gr);
    llama_sampler_chain_add(g->smpl, llama_sampler_init_greedy());
    return env->NewStringUTF((std::to_string(t.size()) + "," + std::to_string(pms)).c_str());
}

// Keeps the cached prefix, processes the suffix, decodes greedily under the grammar.
// Returns "suffixTokens,suffixMs,genTokens,genMs\n<output>" or "error: ...".
extern "C" JNIEXPORT jstring JNICALL
Java_in_gauthama_galvanizer_slm_LlamaNative_run(JNIEnv *env, jobject, jlong h, jstring suffix, jint maxTokens) {
    auto *g = (Slm *) h;
    if (!g->smpl) return env->NewStringUTF("error: no prefix");
    g->abort = false;
    llama_memory_seq_rm(llama_get_memory(g->ctx), 0, g->nPrefix, -1);
    llama_sampler_reset(g->smpl);
    auto t = tokenize(g->vocab, str(env, suffix), false);
    int64_t t0 = llama_time_us();
    if (!decodeAll(g->ctx, t)) return env->NewStringUTF(g->abort ? "aborted" : "error: suffix decode");
    int64_t t1 = llama_time_us();
    std::string out;
    int n = 0;
    char buf[128];
    for (; n < maxTokens; n++) {
        if (g->abort) return env->NewStringUTF("aborted");
        llama_token tok = llama_sampler_sample(g->smpl, g->ctx, -1);
        if (llama_vocab_is_eog(g->vocab, tok)) break;
        int len = llama_token_to_piece(g->vocab, tok, buf, sizeof(buf), 0, false);
        if (len > 0) out.append(buf, len);
        if (llama_decode(g->ctx, llama_batch_get_one(&tok, 1)) != 0) { if (g->abort) return env->NewStringUTF("aborted"); break; }
    }
    int64_t t2 = llama_time_us();
    std::string head = std::to_string(t.size()) + "," + std::to_string(ms(t0, t1)) + "," + std::to_string(n) + "," +
                       std::to_string(ms(t1, t2)) + "\n";
    return env->NewStringUTF((head + out).c_str());
}

// Any thread: stops the running prefill/decode; that call returns "aborted".
extern "C" JNIEXPORT void JNICALL
Java_in_gauthama_galvanizer_slm_LlamaNative_cancel(JNIEnv *, jobject, jlong h) { ((Slm *) h)->abort = true; }

extern "C" JNIEXPORT void JNICALL
Java_in_gauthama_galvanizer_slm_LlamaNative_free(JNIEnv *, jobject, jlong h) {
    auto *g = (Slm *) h;
    if (g->smpl) llama_sampler_free(g->smpl);
    llama_free(g->ctx);
    if (g->lora) llama_adapter_lora_free(g->lora);
    llama_model_free(g->model);
    delete g;
}
