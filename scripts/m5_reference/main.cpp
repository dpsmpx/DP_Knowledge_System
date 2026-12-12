// Offline Linux CPU reference for the 16 fixed M5 pairs. No note or prompt input.
#include "fixture.hpp"
#include <llama.h>
#include <chrono>
#include <cstdio>
#include <fcntl.h>
#include <iostream>
#include <sys/stat.h>
#include <unistd.h>

namespace {
using namespace m5;
using Clock = std::chrono::steady_clock;
struct CloseFile {
    void operator()(FILE *file) const { fclose(file); }
};
using File = std::unique_ptr<FILE, CloseFile>;

int64_t elapsed(Clock::time_point start) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count();
}

// Inference reads only the verified private snapshot, even if the original
// path is replaced or modified after hashing. No model path reaches llama.cpp.
std::string snapshot(const char *path, FILE *copy) {
    const int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) throw std::runtime_error("Cannot open local model");
    File input(fdopen(fd, "rb"));
    if (!input) {
        close(fd);
        throw std::runtime_error("Cannot read model");
    }
    struct stat st{};
    if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size < 16 || st.st_size > 800LL*1024*1024)
        throw std::runtime_error("Expected a regular GGUF of at most 800 MiB");
    Digest id;
    std::string buffer(256*1024, '\0');
    for (auto left = st.st_size; left > 0; ) {
        if (static_cast<off_t>(buffer.size()) > left) buffer.resize(left);
        if (fread(buffer.data(), 1, buffer.size(), input.get()) != buffer.size()
                || fwrite(buffer.data(), 1, buffer.size(), copy) != buffer.size())
            throw std::runtime_error("Incomplete model snapshot");
        id.add(buffer);
        left -= buffer.size();
    }
    if (fgetc(input.get()) != EOF || ferror(input.get()) || fflush(copy) || fseek(copy, 0, SEEK_SET))
        throw std::runtime_error("Model size changed or snapshot failed");
    const auto sha = id.hex();
    if (sha != q4_sha && sha != q8_sha) throw std::runtime_error("Model outside the M5 catalog");
    return sha;
}

llama_token single_token(const llama_vocab *vocab, const std::string &word) {
    llama_token token;
    char piece[32];
    if (llama_tokenize(vocab, word.data(), word.size(), &token, 1, false, false) != 1
            || token < 0 || token >= llama_vocab_n_tokens(vocab)
            || llama_token_to_piece(vocab, token, piece, sizeof piece, 0, false) != int(word.size())
            || word.compare(0, word.size(), piece, word.size()))
        throw std::runtime_error("Invalid class token");
    return token;
}

struct Head { bool rank; int yes, no; };

Head identify(const llama_model *model, const llama_vocab *vocab) {
    char arch[32], pool[32];
    if (!vocab || llama_model_has_encoder(model) || !llama_model_has_decoder(model)
            || llama_model_meta_val_str(model, "general.architecture", arch, sizeof arch) != 5
            || std::string(arch) != "qwen3")
        throw std::runtime_error("Expected Qwen3 decoder");
    const int n = llama_model_meta_val_str(model, "qwen3.pooling_type", pool, sizeof pool);
    const auto classes = llama_model_n_cls_out(model);
    const char *a = llama_model_cls_label(model, 0), *b = llama_model_cls_label(model, 1);
    if (n == 1 && pool[0] == '4' && classes == 2 && a && b) {
        if (std::string(a) == "yes" && std::string(b) == "no") return {true, 0, 1};
        if (std::string(a) == "no" && std::string(b) == "yes") return {true, 1, 0};
    }
    if ((n == -1 || (n == 1 && pool[0] == '0')) && classes == 1 && !a && !b)
        return {false, single_token(vocab, "yes"), single_token(vocab, "no")};
    throw std::runtime_error("Ambiguous classifier head");
}

std::string evaluate(FILE *file, const std::string &sha, const Fixture &pairs) {
    const auto start = Clock::now();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.check_tensors = true;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file_ptr(file, mp), llama_model_free);
    if (!model) throw std::runtime_error("Model load failed");
    const auto *vocab = llama_model_get_vocab(model.get());
    const auto head = identify(model.get(), vocab);
    auto cp = llama_context_default_params();
    cp.n_ctx = cp.n_batch = 512;
    cp.n_ubatch = head.rank ? 512 : 128;
    cp.n_threads = cp.n_threads_batch = 2;
    cp.embeddings = head.rank;
    cp.pooling_type = head.rank ? LLAMA_POOLING_TYPE_RANK : LLAMA_POOLING_TYPE_NONE;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
        llama_init_from_model(model.get(), cp), llama_free);
    if (!ctx || !llama_get_memory(ctx.get()) || llama_pooling_type(ctx.get()) != cp.pooling_type)
        throw std::runtime_error("Unexpected CPU context");
    const auto load_ms = elapsed(start);
    Measurements results{};
    for (size_t i = 0; i < pairs.size(); ++i) {
        const auto begin = Clock::now();
        const auto &text = pairs[i].prompt;
        llama_token tokens[512];
        const int n = llama_tokenize(vocab, text.data(), text.size(), tokens, 512, false, true);
        if (n < 1 || n > 512) throw std::runtime_error("Prompt outside token budget");
        llama_memory_clear(llama_get_memory(ctx.get()), true);
        if (llama_decode(ctx.get(), llama_batch_get_one(tokens, n)))
            throw std::runtime_error("Decode failed");
        const auto *values = head.rank ? llama_get_embeddings_seq(ctx.get(), 0)
                                       : llama_get_logits_ith(ctx.get(), -1);
        if (!values) throw std::runtime_error("Missing classifier output");
        const double score = classify(head.rank, values[head.yes], values[head.no]);
        results[i] = {score, elapsed(begin)};
    }
    return report(pairs, sha, head.rank, load_ms, results);
}
} // namespace

int main(int argc, char **argv) {
    try {
        const auto pairs = m5::fixture();
        if (argc == 2 && std::string(argv[1]) == "--fixture") {
            std::cout << "corpus_sha256=" << m5::corpus_sha << '\n';
            for (const auto &pair : pairs) std::cout << pair.sha << ',' << pair.grade << '\n';
            return 0;
        }
        if (argc != 3 || std::string(argv[1]) != "--model")
            throw std::runtime_error("Usage: dpks-m5-reference --fixture | --model LOCAL_GGUF");
        File file(tmpfile());
        if (!file) throw std::runtime_error("Private temporary file unavailable");
        const auto sha = snapshot(argv[2], file.get());
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
        alarm(180);
        const auto output = evaluate(file.get(), sha, pairs);
        alarm(0);
        llama_backend_free();
        std::cout << output << std::flush;
        return std::cout ? 0 : 1;
    } catch (const std::exception &error) {
        std::cerr << "M5 reference: " << error.what() << '\n';
        return 2;
    }
}
