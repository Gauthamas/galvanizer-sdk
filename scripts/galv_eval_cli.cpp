// Desktop mirror of app/src/main/cpp/galv_llama.cpp for accuracy runs on Kaggle: same llama.cpp commit, same prefix
// caching, GBNF grammar + greedy, 48 tokens max. Usage: galv_eval_cli model.gguf prefix.txt grammar.txt suffixes.txt > out.txt
// suffixes.txt: one suffix per line with "\n" written as the two characters \ n. Output: one raw answer per line.
#include <algorithm>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>
#include "llama.h"

static std::string slurp(const char *p) { std::ifstream f(p); std::stringstream s; s << f.rdbuf(); return s.str(); }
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
int main(int argc, char **argv) {
    if (argc < 5) { fprintf(stderr, "usage\n"); return 1; }
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    llama_backend_init();
    auto mp = llama_model_default_params(); mp.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(argv[1], mp);
    if (!model) { fprintf(stderr, "load failed\n"); return 1; }
    auto cp = llama_context_default_params(); cp.n_ctx = 1024; cp.n_batch = 512; cp.n_threads = 4; cp.n_threads_batch = 4;
    llama_context *ctx = llama_init_from_model(model, cp);
    const llama_vocab *vocab = llama_model_get_vocab(model);
    auto pre = tokenize(vocab, slurp(argv[2]), true);
    if (!decodeAll(ctx, pre)) { fprintf(stderr, "prefix decode failed\n"); return 1; }
    int nPrefix = (int) pre.size();
    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    std::string gram = slurp(argv[3]);
    llama_sampler_chain_add(smpl, llama_sampler_init_grammar(vocab, gram.c_str(), "root"));
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    std::ifstream in(argv[4]); std::string line;
    while (std::getline(in, line)) {
        std::string suf; for (size_t i = 0; i < line.size(); i++) { if (line[i] == '\\' && i + 1 < line.size() && line[i + 1] == 'n') { suf += '\n'; i++; } else suf += line[i]; }
        llama_memory_seq_rm(llama_get_memory(ctx), 0, nPrefix, -1);
        llama_sampler_reset(smpl);
        auto t = tokenize(vocab, suf, false);
        std::string out;
        if (decodeAll(ctx, t)) {
            char buf[128];
            for (int n = 0; n < 48; n++) {
                llama_token tok = llama_sampler_sample(smpl, ctx, -1);
                if (llama_vocab_is_eog(vocab, tok)) break;
                int len = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, false);
                if (len > 0) out.append(buf, len);
                if (llama_decode(ctx, llama_batch_get_one(&tok, 1)) != 0) break;
            }
        } else out = "error: decode";
        for (auto &c : out) if (c == '\n' || c == '\t') c = ' ';
        std::cout << out << "\n" << std::flush;
    }
    llama_sampler_free(smpl); llama_free(ctx); llama_model_free(model);
    return 0;
}
