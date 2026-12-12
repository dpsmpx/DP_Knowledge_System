// Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0
#include <jni.h>
#include <llama.h>
#include <unistd.h>
#include <cstdio>
#include <cstdint>
#include <chrono>
#include <cmath>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {
constexpr int kPromptTokens = 512, kNewTokens = 128, kMaxAnswer = 12000;
using Clock = std::chrono::steady_clock;
uint64_t millis(Clock::time_point from) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - from).count();
}
void put32(std::vector<uint8_t>& out, uint32_t v) {
    for (int i = 3; i >= 0; --i) out.push_back(static_cast<uint8_t>(v >> (i * 8)));
}
void put64(std::vector<uint8_t>& out, uint64_t v) {
    for (int i = 7; i >= 0; --i) out.push_back(static_cast<uint8_t>(v >> (i * 8)));
}
}

// A one-shot isolated worker, CPU only, one already SHA-verified regular FD.
// No path lookup, network, automatic model selection, streaming or private text.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_net_gsantner_markor_knowledge_KnowledgeLocalGenerationService_generate(
        JNIEnv* env, jclass, jint descriptor, jbyteArray prompt_bytes) {
    try {
        if (descriptor < 0 || !prompt_bytes) return nullptr;
        const jsize length = env->GetArrayLength(prompt_bytes);
        if (length < 1 || length > 16000) return nullptr;
        std::string prompt(static_cast<size_t>(length), '\0');
        env->GetByteArrayRegion(prompt_bytes, 0, length, reinterpret_cast<jbyte*>(prompt.data()));
        if (env->ExceptionCheck() || prompt.find('\0') != std::string::npos) return nullptr;

        const int duplicate = dup(descriptor);
        if (duplicate < 0) return nullptr;
        FILE* file = fdopen(duplicate, "rb");
        if (!file) { close(duplicate); return nullptr; }
        std::unique_ptr<FILE, decltype(&fclose)> input(file, &fclose);
        if (fseeko(input.get(), 0, SEEK_SET) != 0) return nullptr;
        // Suppress native model/parser logs, including potential content.
        llama_log_set([](enum ggml_log_level, const char*, void*) {}, nullptr);
        llama_backend_init();

        const auto started = Clock::now();
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.check_tensors = true;
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
                llama_model_load_from_file_ptr(input.get(), mp), &llama_model_free);
        if (!model || llama_model_has_encoder(model.get()) || !llama_model_has_decoder(model.get()))
            return nullptr;
        if (llama_model_n_cls_out(model.get()) != 1 || llama_model_cls_label(model.get(), 0))
            return nullptr;
        const auto* vocab = llama_model_get_vocab(model.get());
        if (!vocab) return nullptr;
        std::vector<llama_token> prompt_tokens(kPromptTokens);
        const int n = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                prompt_tokens.data(), kPromptTokens, false, true);
        if (n < 1 || n > kPromptTokens) return nullptr;
        prompt_tokens.resize(n);

        auto cp = llama_context_default_params();
        cp.n_ctx = 1024;
        cp.n_batch = kPromptTokens;
        cp.n_ubatch = 128;
        cp.n_threads = 2;
        cp.n_threads_batch = 2;
        std::unique_ptr<llama_context, decltype(&llama_free)> context(
                llama_init_from_model(model.get(), cp), &llama_free);
        if (!context) return nullptr;
        auto sp = llama_sampler_chain_default_params();
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
                llama_sampler_chain_init(sp), &llama_sampler_free);
        if (!sampler) return nullptr;
        llama_sampler* greedy = llama_sampler_init_greedy();
        if (!greedy) return nullptr;
        llama_sampler_chain_add(sampler.get(), greedy);
        const uint64_t load_ms = millis(started);
        const auto inference = Clock::now();

        llama_batch batch = llama_batch_get_one(prompt_tokens.data(), n);
        llama_token token = 0;
        std::string answer;
        uint64_t first_ms = 0;
        int generated = 0;
        bool eos = false;
        for (int i = 0; i < kNewTokens; ++i) {
            if (llama_decode(context.get(), batch) != 0) return nullptr;
            token = llama_sampler_sample(sampler.get(), context.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) { eos = true; break; }
            if (generated == 0) first_ms = millis(inference);
            char piece[1024];
            const int count = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
            if (count < 0 || count > static_cast<int>(sizeof(piece))
                    || answer.size() + static_cast<size_t>(count) > kMaxAnswer) return nullptr;
            answer.append(piece, count);
            ++generated;
            batch = llama_batch_get_one(&token, 1);
        }
        if (generated == 0 || answer.empty()) return nullptr;
        const uint64_t total_ms = millis(inference);
        std::vector<uint8_t> frame;
        frame.reserve(40 + answer.size());
        put32(frame, 0x44504731); put32(frame, n); put32(frame, generated); put32(frame, eos ? 0 : 1);
        put64(frame, load_ms); put64(frame, first_ms); put64(frame, total_ms);
        frame.insert(frame.end(), answer.begin(), answer.end());
        jbyteArray result = env->NewByteArray(static_cast<jsize>(frame.size()));
        if (!result) return nullptr;
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(frame.size()),
                reinterpret_cast<const jbyte*>(frame.data()));
        return env->ExceptionCheck() ? nullptr : result;
    } catch (...) {
        return nullptr;
    }
}

// M5: distinct full-vocabulary and two-class Qwen3 conversions.
// The pinned upstream rank graph softmaxes its two classifier outputs.
// Never index a two-class output as if it were the vocabulary.
// Model weights stay loaded once; clear context per pair.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_net_gsantner_markor_knowledge_KnowledgeLocalGenerationService_scorePairs(
        JNIEnv* env, jclass, jint descriptor, jobjectArray prompt_arrays) {
    constexpr int kMaxPairs = 168;
    try {
        if (descriptor < 0 || !prompt_arrays) return nullptr;
        const int kPairs = env->GetArrayLength(prompt_arrays);
        if (kPairs < 1 || kPairs > kMaxPairs) return nullptr;
        const int duplicate = dup(descriptor);
        if (duplicate < 0) return nullptr;
        FILE* file = fdopen(duplicate, "rb");
        if (!file) { close(duplicate); return nullptr; }
        std::unique_ptr<FILE, decltype(&fclose)> input(file, &fclose);
        if (fseeko(input.get(), 0, SEEK_SET) != 0) return nullptr;
        llama_log_set([](enum ggml_log_level, const char*, void*) {}, nullptr);
        llama_backend_init();

        const auto started = Clock::now();
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.check_tensors = true;
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
                llama_model_load_from_file_ptr(input.get(), mp), &llama_model_free);
        if (!model || llama_model_has_encoder(model.get()) || !llama_model_has_decoder(model.get()))
            return nullptr;
        const auto* vocab = llama_model_get_vocab(model.get());
        if (!vocab) return nullptr;
        char architecture[32], pooling[32];
        if (llama_model_meta_val_str(model.get(), "general.architecture",
                    architecture, sizeof(architecture)) != 5
                || std::strcmp(architecture, "qwen3") != 0) return nullptr;
        const int pooling_len = llama_model_meta_val_str(model.get(), "qwen3.pooling_type",
                pooling, sizeof(pooling));
        const uint32_t classes = llama_model_n_cls_out(model.get());
        const char* label0 = llama_model_cls_label(model.get(), 0);
        const char* label1 = llama_model_cls_label(model.get(), 1);
        const bool rank_head = classes == 2 && pooling_len == 1
                && std::strcmp(pooling, "4") == 0;
        llama_token yes = 0, no = 0;
        if (rank_head) {
            // Conversion emits label metadata; don't assume its order.
            if (!label0 || !label1) return nullptr;
            if (std::strcmp(label0, "yes") == 0 && std::strcmp(label1, "no") == 0) {
                yes = 0; no = 1;
            } else if (std::strcmp(label0, "no") == 0 && std::strcmp(label1, "yes") == 0) {
                yes = 1; no = 0;
            } else return nullptr;
        } else {
            // Legacy causal conversion: refuse all ambiguous pooling/head metadata.
            if (classes != 1 || label0 || label1
                    || !(pooling_len == -1 || (pooling_len == 1 && std::strcmp(pooling, "0") == 0)))
                return nullptr;
            if (llama_tokenize(vocab, "yes", 3, &yes, 1, false, false) != 1
                    || llama_tokenize(vocab, "no", 2, &no, 1, false, false) != 1
                    || yes == no || yes < 0 || no < 0
                    || yes >= llama_vocab_n_tokens(vocab) || no >= llama_vocab_n_tokens(vocab))
                return nullptr;
            char piece[32];
            if (llama_token_to_piece(vocab, yes, piece, sizeof(piece), 0, false) != 3
                    || std::memcmp(piece, "yes", 3) != 0
                    || llama_token_to_piece(vocab, no, piece, sizeof(piece), 0, false) != 2
                    || std::memcmp(piece, "no", 2) != 0) return nullptr;
        }

        auto cp = llama_context_default_params();
        cp.n_ctx = 512;
        cp.n_batch = kPromptTokens;
        // Pooled output requires the complete sequence in one microbatch.
        cp.n_ubatch = rank_head ? kPromptTokens : 128;
        cp.n_threads = 2;
        cp.n_threads_batch = 2;
        cp.embeddings = rank_head;
        cp.pooling_type = rank_head ? LLAMA_POOLING_TYPE_RANK : LLAMA_POOLING_TYPE_NONE;
        std::unique_ptr<llama_context, decltype(&llama_free)> context(
                llama_init_from_model(model.get(), cp), &llama_free);
        if (!context || !llama_get_memory(context.get())
                || llama_pooling_type(context.get()) != cp.pooling_type) return nullptr;
        const uint64_t load_ms = millis(started);
        std::vector<uint8_t> frame;
        frame.reserve(16 + kPairs * 16);
        // Different magic makes probability and logit-difference frames unambiguous.
        put32(frame, rank_head ? 0x44505232 : 0x44505231); put32(frame, kPairs); put64(frame, load_ms);
        for (int pair = 0; pair < kPairs; ++pair) {
            const auto pair_start = Clock::now();
            auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(prompt_arrays, pair));
            if (env->ExceptionCheck() || !bytes) return nullptr;
            const jsize length = env->GetArrayLength(bytes);
            if (length < 1 || length > 16000) { env->DeleteLocalRef(bytes); return nullptr; }
            std::string prompt(static_cast<size_t>(length), '\0');
            env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(prompt.data()));
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck() || prompt.find('\0') != std::string::npos) return nullptr;
            std::vector<llama_token> tokens(kPromptTokens);
            const int n = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                    tokens.data(), kPromptTokens, false, true);
            if (n < 1 || n > kPromptTokens) return nullptr;
            llama_memory_clear(llama_get_memory(context.get()), true);
            if (llama_decode(context.get(), llama_batch_get_one(tokens.data(), n)) != 0)
                return nullptr;
            double score;
            if (rank_head) {
                const float* probabilities = llama_get_embeddings_seq(context.get(), 0);
                if (!probabilities || !std::isfinite(probabilities[yes])
                        || !std::isfinite(probabilities[no])
                        || probabilities[yes] < 0 || probabilities[yes] > 1
                        || probabilities[no] < 0 || probabilities[no] > 1
                        || std::abs(static_cast<double>(probabilities[yes])
                                   + probabilities[no] - 1.0) > 0.001) return nullptr;
                score = probabilities[yes];
            } else {
                const float* logits = llama_get_logits_ith(context.get(), -1);
                if (!logits || !std::isfinite(logits[yes]) || !std::isfinite(logits[no])) return nullptr;
                score = static_cast<double>(logits[yes]) - static_cast<double>(logits[no]);
            }
            if (!std::isfinite(score)) return nullptr;
            uint64_t bits = 0;
            static_assert(sizeof(bits) == sizeof(score), "Unexpected double representation");
            std::memcpy(&bits, &score, sizeof(bits));
            put64(frame, bits); put64(frame, millis(pair_start));
        }
        jbyteArray result = env->NewByteArray(static_cast<jsize>(frame.size()));
        if (!result) return nullptr;
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(frame.size()),
                reinterpret_cast<const jbyte*>(frame.data()));
        return env->ExceptionCheck() ? nullptr : result;
    } catch (...) {
        return nullptr;
    }
}
