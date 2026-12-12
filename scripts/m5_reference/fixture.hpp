// Fixed desktop counterpart of KnowledgeLocalRerankBenchmark. UTF-8 bytes matter.
#pragma once

#include <openssl/evp.h>
#include <array>
#include <cmath>
#include <cstdint>
#include <iomanip>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>

namespace m5 {
constexpr char corpus_sha[] = "5204fd201f04b5991392359e56f257e76f9b38c1d2f297019d8221afc2e26c8e";
constexpr char q4_sha[] = "d03631450a5f7888956d5ebcaed5c601a4abc09487fae3d2ed15b2ea94528112";
constexpr char q8_sha[] = "22c9979ce4fbcdc5acdc310c6641c32797eff1aa980b8f7a2db8a8ea23429a48";
constexpr int deadline_ms = 180000;

class Digest {
    std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)> ctx{EVP_MD_CTX_new(), EVP_MD_CTX_free};
public:
    Digest() {
        if (!ctx || EVP_DigestInit_ex(ctx.get(), EVP_sha256(), nullptr) != 1)
            throw std::runtime_error("SHA-256 unavailable");
    }
    void add(const std::string &bytes) {
        if (EVP_DigestUpdate(ctx.get(), bytes.data(), bytes.size()) != 1)
            throw std::runtime_error("Digest update failed");
    }
    void add_u32(uint32_t value) {
        for (int shift : {24, 16, 8, 0})
            add(std::string(1, static_cast<char>(value >> shift)));
    }
    std::string hex() {
        unsigned char bytes[32];
        unsigned int size = 0;
        if (EVP_DigestFinal_ex(ctx.get(), bytes, &size) != 1 || size != sizeof bytes)
            throw std::runtime_error("Digest failed");
        std::ostringstream s;
        for (auto byte : bytes) s << std::hex << std::setw(2) << std::setfill('0') << unsigned(byte);
        return s.str();
    }
};

struct Pair { std::string prompt, sha; int grade; };
using Fixture = std::array<Pair, 16>;

inline Fixture fixture() {
    constexpr const char *queries[] = {
        "How can I restore deleted files from a backup?",
        "Как переключатель велосипеда перемещает цепь?",
        "What happens to attention when sleep is insufficient?",
        "Для чего нужен компас?"
    };
    constexpr const char *documents[] = {
        "Deleted files and backup folders can take up storage space.",
        "Restore a missing file by copying its earlier saved version from a backup.",
        "An editor can delete words inside a document.",
        "A versioned backup preserves past copies for recovery.",
        "Велосипедная цепь нуждается в смазке.",
        "Переключатель перемещает цепь между звёздами при смене передачи.",
        "Переключатель света велосипеда включает фонарь.",
        "Задний переключатель направляет цепь на выбранную звезду кассеты.",
        "People can change attention settings on a phone.",
        "При недостатке сна ухудшается концентрация внимания.",
        "Sleep duration varies across people.",
        "Sleep deprivation can reduce the ability to concentrate.",
        "Компас продаётся в магазине туристического снаряжения.",
        "A compass indicates the direction of magnetic north.",
        "Термометр измеряет температуру.",
        "Компас помогает определить стороны света при навигации."
    };
    constexpr int grades[] = {0,2,0,1, 0,2,0,1, 0,2,0,2, 0,1,0,2};
    const std::string prefix =
        "<|im_start|>system\nJudge whether the Document meets the requirements based on the Query "
        "and the Instruct provided. Note that the answer can only be \"yes\" or \"no\".<|im_end|>\n"
        "<|im_start|>user\n<Instruct>: Given a web search query, retrieve relevant passages that answer the query\n<Query>: ";
    Fixture pairs;
    Digest corpus;
    corpus.add("dpks-rerank-graded-v1\n");
    for (size_t i = 0; i < pairs.size(); ++i) {
        const auto prompt = prefix + queries[i/4] + "\n<Document>: " + documents[i]
                + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        corpus.add_u32(prompt.size());
        corpus.add_u32(grades[i]);
        corpus.add(prompt);
        Digest id;
        id.add(prompt);
        pairs[i] = {prompt, id.hex(), grades[i]};
    }
    if (corpus.hex() != corpus_sha) throw std::runtime_error("M5 fixture changed");
    return pairs;
}

inline double classify(bool rank, double yes, double no) {
    if (!std::isfinite(yes) || !std::isfinite(no)
            || (rank && (yes < 0 || yes > 1 || no < 0 || no > 1 || std::abs(yes+no-1) > .001)))
        throw std::runtime_error("Invalid classifier output");
    return rank ? yes : yes-no;
}

struct Measurement { double score; int64_t ms; };
using Measurements = std::array<Measurement, 16>;

inline std::string report(const Fixture &pairs, const std::string &model, bool rank,
                          int64_t load_ms, const Measurements &scores) {
    if (model != q4_sha && model != q8_sha) throw std::runtime_error("Unexpected model");
    if (load_ms < 0 || load_ms > deadline_ms) throw std::runtime_error("Invalid load timing");
    std::ostringstream out;
    out << "DPKS-M5-PARITY-V1\nmodel_sha256=" << model << "\ncorpus_sha256=" << corpus_sha
        << "\nscore_kind=" << (rank ? "qwen3-rank-pooling-p-yes" : "causal-yes-minus-no-logit")
        << "\nload_ms=" << load_ms << "\nquery,document,prompt_sha256,grade,score,ms\n";
    int64_t total = load_ms;
    for (size_t i = 0; i < pairs.size(); ++i) {
        const auto [score, ms] = scores[i];
        if (!std::isfinite(score) || (rank && (score < 0 || score > 1))
                || ms < 0 || ms > deadline_ms - total)
            throw std::runtime_error("Invalid score or timing");
        total += ms;
        out << i/4 << ',' << i%4 << ',' << pairs[i].sha << ',' << pairs[i].grade << ','
            << std::setprecision(17) << score << ',' << ms << '\n';
    }
    return out.str();
}
} // namespace m5
