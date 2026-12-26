// Bridge between TalkNet.kt and llama.cpp. Text goes in and out as UTF-8 bytes.
#include <jni.h>
#include <atomic>
#include <mutex>
#include <string>
#include <vector>
#include "llama.h"

namespace {
struct Talk {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::vector<llama_token> held;      // what the model has read so far
    std::vector<llama_token> base;      // the instructions, kept ready so they are read only once
    std::vector<uint8_t> baseState;
    std::atomic<bool> stop{false};
    std::mutex busy;
    double readMs = 0, writeMs = 0;
    int readN = 0, writeN = 0;
};

std::string bytes(JNIEnv * e, jbyteArray a) {
    std::string s(e->GetArrayLength(a), '\0');
    e->GetByteArrayRegion(a, 0, (jsize) s.size(), (jbyte *) s.data());
    return s;
}

std::vector<llama_token> tokens(const Talk & t, const std::string & s) {
    std::vector<llama_token> v(s.size() + 8);
    int n = llama_tokenize(t.vocab, s.data(), (int) s.size(), v.data(), (int) v.size(), false, true);
    v.resize(n > 0 ? n : 0);
    return v;
}

bool starts(const std::vector<llama_token> & full, const std::vector<llama_token> & head) {
    return !head.empty() && head.size() < full.size() && std::equal(head.begin(), head.end(), full.begin());
}

bool read(Talk & t, const std::vector<llama_token> & v, size_t from) {
    const size_t step = 64;             // small steps, so stopping works at once
    llama_batch_ext * b = llama_batch_ext_init(t.ctx);
    bool ok = true;
    for (size_t i = from; ok && i < v.size(); i += step) {
        llama_batch_ext_clear(b);
        const size_t end = std::min(v.size(), i + step);
        for (size_t k = i; k < end; k++) {
            const int at = llama_batch_ext_add_token(b, 0, v[k]);
            const llama_pos pos = (llama_pos) k;
            llama_batch_ext_set_pos(b, at, &pos);
            if (k + 1 == v.size()) llama_batch_ext_set_output_logits(b, at, true);
        }
        ok = !t.stop && llama_process(t.ctx, LLAMA_PROCESS_TYPE_DECODE, b) == 0;
        if (ok) t.held.insert(t.held.end(), v.begin() + i, v.begin() + end);
    }
    llama_batch_ext_free(b);
    return ok;
}

void forget(Talk & t) { llama_memory_clear(llama_get_memory(t.ctx), true); t.held.clear(); }

void close(Talk * t) {
    if (t->ctx) llama_free(t->ctx);
    if (t->model) llama_model_free(t->model);
    delete t;
}
}

extern "C" JNIEXPORT jlong JNICALL Java_com_masterchief_v2_local_TalkNet_open(JNIEnv * e, jclass, jbyteArray path, jint size, jint threads) {
    static std::once_flag once;
    std::call_once(once, [] { llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr); llama_backend_init(); });
    auto * t = new Talk();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.load_mode = LLAMA_LOAD_MODE_NONE;    // read into memory once: mapping the file as well would hold it twice
    t->model = llama_model_load_from_file(bytes(e, path).c_str(), mp);
    if (!t->model) { close(t); return 0; }
    t->vocab = llama_model_get_vocab(t->model);
    auto cp = llama_context_default_params();
    cp.n_ctx = size; cp.n_batch = 64; cp.n_ubatch = 64; cp.n_seq_max = 1;
    cp.n_threads = threads; cp.n_threads_batch = threads;
    cp.abort_callback = [](void * d) { return ((Talk *) d)->stop.load(); };
    cp.abort_callback_data = t;
    t->ctx = llama_init_from_model(t->model, cp);
    if (!t->ctx) { close(t); return 0; }
    return (jlong) t;
}

/** The reply, or null when it was stopped, didn't fit or failed. */
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_masterchief_v2_local_TalkNet_ask(JNIEnv * e, jclass, jlong h, jbyteArray instructions, jbyteArray chat, jint most) {
    auto & t = *(Talk *) h;
    std::lock_guard<std::mutex> lock(t.busy);
    t.readMs = t.writeMs = 0; t.readN = t.writeN = 0;
    const auto base = tokens(t, bytes(e, instructions));
    const auto rest = tokens(t, bytes(e, chat));
    auto full = base;
    full.insert(full.end(), rest.begin(), rest.end());
    if (base.empty() || rest.empty() || full.size() + most > llama_n_ctx(t.ctx)) return nullptr;

    const int64_t a = ggml_time_us();
    if (!starts(full, t.held)) {
        forget(t);
        if (base == t.base && llama_state_seq_set_data(t.ctx, t.baseState.data(), t.baseState.size(), 0) > 0) {
            t.held = base;
        } else {
            forget(t);
            t.base.clear();
            if (!read(t, base, 0)) { forget(t); return nullptr; }
            t.readN += (int) base.size();
            t.baseState.resize(llama_state_seq_get_size(t.ctx, 0));
            t.baseState.resize(llama_state_seq_get_data(t.ctx, t.baseState.data(), t.baseState.size(), 0));
            t.base = base;
        }
    }
    t.readN += (int) (full.size() - t.held.size());
    if (!read(t, full, t.held.size())) { forget(t); return nullptr; }
    const int64_t b = ggml_time_us();
    t.readMs = (b - a) / 1000.0;

    auto * s = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(s, llama_sampler_init_penalties(llama_vocab_n_tokens(t.vocab), 64, 1.05f, 0, 0));
    llama_sampler_chain_add(s, llama_sampler_init_min_p(0.1f, 1));
    llama_sampler_chain_add(s, llama_sampler_init_temp(0.1f));
    llama_sampler_chain_add(s, llama_sampler_init_dist(7));
    std::string out;
    bool ok = true;
    for (int i = 0; ok && i < most; i++) {
        const llama_token next = llama_sampler_sample(s, t.ctx, -1);
        if (llama_vocab_is_eog(t.vocab, next)) break;
        char buf[256];
        const int n = llama_token_to_piece(t.vocab, next, buf, sizeof buf, 0, false);
        if (n > 0) out.append(buf, n);
        t.writeN++;
        full.push_back(next);
        ok = read(t, full, full.size() - 1);
    }
    llama_sampler_free(s);
    t.writeMs = (ggml_time_us() - b) / 1000.0;
    if (!ok) { forget(t); return nullptr; }
    jbyteArray r = e->NewByteArray((jsize) out.size());
    if (r) e->SetByteArrayRegion(r, 0, (jsize) out.size(), (const jbyte *) out.data());
    return r;
}

/** The last answer: words read (tokens), ms, words written, ms. */
extern "C" JNIEXPORT jdoubleArray JNICALL Java_com_masterchief_v2_local_TalkNet_stats(JNIEnv * e, jclass, jlong h) {
    auto & t = *(Talk *) h;
    const jdouble v[4] = {(double) t.readN, t.readMs, (double) t.writeN, t.writeMs};
    jdoubleArray r = e->NewDoubleArray(4);
    if (r) e->SetDoubleArrayRegion(r, 0, 4, v);
    return r;
}

extern "C" JNIEXPORT void JNICALL Java_com_masterchief_v2_local_TalkNet_threads(JNIEnv *, jclass, jlong h, jint n) {
    auto & t = *(Talk *) h;
    std::lock_guard<std::mutex> lock(t.busy);
    llama_set_n_threads(t.ctx, n, n);
    forget(t); t.base.clear();      // so the next answer measures reading too
}

extern "C" JNIEXPORT void JNICALL Java_com_masterchief_v2_local_TalkNet_stop(JNIEnv *, jclass, jlong h, jboolean on) { ((Talk *) h)->stop = on; }

extern "C" JNIEXPORT void JNICALL Java_com_masterchief_v2_local_TalkNet_close(JNIEnv *, jclass, jlong h) {
    auto * t = (Talk *) h;
    t->stop = true;
    { std::lock_guard<std::mutex> lock(t->busy); }
    close(t);
}
