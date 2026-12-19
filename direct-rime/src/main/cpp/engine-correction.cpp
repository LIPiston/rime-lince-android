/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "engine.h"
#include <algorithm>
#include <chrono>
#include <cstring>
#include <limits>
#include <sstream>

namespace direct_rime {
namespace {
constexpr int correctionTailInsert = 6; // Zero-based: additional corrections start at slot 7.
std::string text(const char* value) { return value ? value : ""; }
bool spelling(const std::string& value) {
    return value.size() >= 2 && value.size() <= 25 &&
        std::all_of(value.begin(), value.end(), [](char c) { return (c >= 'a' && c <= 'z') || c == '\'' || c == ';'; });
}
bool supported(const std::string& schema) {
    static const std::set<std::string> schemas{"lince", "double_pinyin",
        "double_pinyin_mspy", "double_pinyin_flypy"};
    return schemas.count(schema);
}
// Only a candidate covering the entire, unconfirmed input may replace the whole spelling.
bool wholeCandidate(const RimeContext& ctx) {
    return ctx.menu.num_candidates > 0 && ctx.menu.candidates && ctx.composition.sel_start == 0 &&
        ctx.composition.sel_end == ctx.composition.length && ctx.composition.cursor_pos == ctx.composition.length &&
        ctx.composition.length > 0 &&
        text(ctx.commit_text_preview) == text(ctx.menu.candidates[0].text);
}
}
void Engine::clearCorrection() {
    corrections_.clear(); correctionInput_.clear(); correctionSelectKeys_.clear();
    correctionPage_ = correctionHighlight_ = correctionInsert_ = 0;
}
bool Engine::correctionRootMatches() const {
    if (corrections_.empty() || sessionNoLearning_ || correctionOptions_ != optionsRevision_.load() ||
        !RIME_API_AVAILABLE(api_, get_input) || !RIME_API_AVAILABLE(api_, get_caret_pos)) return false;
    const char* input = api_->get_input(session_);
    return input && correctionInput_ == input && api_->get_caret_pos(session_) == correctionInput_.size();
}
void Engine::buildCorrection(const std::string& variants) {
    clearCorrection();
    if (variants.empty() || variants.size() > 4096 || sessionNoLearning_ || !strokeSequence_.empty() ||
        !RIME_API_AVAILABLE(api_, set_input) || !RIME_API_AVAILABLE(api_, get_input) ||
        !RIME_API_AVAILABLE(api_, get_caret_pos) || !RIME_API_AVAILABLE(api_, select_candidate) ||
        !RIME_API_AVAILABLE(api_, candidate_list_from_index) || !RIME_API_AVAILABLE(api_, candidate_list_next) ||
        !RIME_API_AVAILABLE(api_, candidate_list_end) || api_->get_option(session_, "ascii_mode") ||
        api_->get_option(session_, "private_mode") || api_->get_option(session_, "_no_learning")) return;
    char schema[1024]{};
    if (!api_->get_current_schema(session_, schema, sizeof(schema)) || !supported(schema)) return;
    const auto original = text(api_->get_input(session_));
    if (!spelling(original) || original.size() > 24 || api_->get_caret_pos(session_) != original.size()) return;
    RimeContext root{}; RIME_STRUCT_INIT(RimeContext, root);
    if (!api_->get_context(session_, &root)) return;
    // Invalid trailing spelling can leave the original menu covering only a prefix.
    // The probe must still produce a whole-input candidate before we offer a correction.
    const bool eligible = root.menu.page_no == 0 && root.composition.sel_start == 0 &&
        root.composition.cursor_pos == root.composition.length && root.menu.highlighted_candidate_index <= 0;
    correctionInsert_ = std::min(1, root.menu.num_candidates);
    api_->free_context(&root);
    if (!eligible) return;
    auto originals = rawCandidates(0, 32);
    std::set<std::string> seen;
    for (size_t i = 0; i + 1 < originals.size(); i += 2) seen.insert(originals[i]);
    const auto optionState = options();
    const auto probe = api_->create_session();
    if (!probe) return;
    correctionProbe_.store(probe);
    // One temporary, non-learning session per idle query; never an additional owner/thread.
    struct Cleanup {
        Engine* unused;
        RimeApi* api;
        RimeSessionId id;
        std::atomic<RimeSessionId>& active;
        ~Cleanup() { api->destroy_session(id); active.store(0); }
    } cleanup{this, api_, probe, correctionProbe_};
    api_->set_option(probe, "private_mode", true);
    api_->set_option(probe, "_no_learning", true);
    if (!api_->select_schema(probe, schema)) return;
    for (size_t i = 0; i + 3 < optionState.size(); i += 4) {
        if (optionState[i] != "private_mode" && optionState[i] != "_no_learning")
            api_->set_option(probe, optionState[i].c_str(), optionState[i + 2] == "1");
    }
    api_->set_option(probe, "ascii_mode", false);
    api_->set_option(probe, "private_mode", true);
    api_->set_option(probe, "_no_learning", true);
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(24);
    std::istringstream lines(variants);
    std::string variant;
    int count = 0;
    while (count++ < 96 && std::getline(lines, variant)) {
        if (std::chrono::steady_clock::now() >= deadline) break;
        if (!spelling(variant) || variant == original) continue;
        api_->clear_composition(probe);
        if (!api_->set_input(probe, variant.c_str()) || text(api_->get_input(probe)) != variant) continue;
        RimeContext ctx{}; RIME_STRUCT_INIT(RimeContext, ctx);
        if (!api_->get_context(probe, &ctx)) continue;
        if (wholeCandidate(ctx)) {
            const auto word = text(ctx.menu.candidates[0].text);
            std::u16string decoded;
            // Do not offer an English/raw-code echo as a Chinese correction.
            if (!word.empty() && word.size() <= 512 && utf16(word, decoded) &&
                std::none_of(decoded.begin(), decoded.end(), [](char16_t c) { return c < 0x2e80; }) && seen.insert(word).second)
                corrections_.push_back({variant, word, "纠错 · " + variant});
        }
        api_->free_context(&ctx);
        // Keep slots 3–6 for original candidates. With fewer than five originals,
        // there is no contiguous slot 7, so only the promoted correction is shown.
        if (!corrections_.empty() && originals.size() / 2 < correctionTailInsert - 1) break;
    }
    if (!corrections_.empty()) {
        correctionInput_ = original;
        correctionOptions_ = optionsRevision_.load();
        clearStroke();
    }
}
int Engine::correctionIndex(int64_t global) const {
    if (global == correctionInsert_) return 0;
    if (global >= correctionTailInsert && global < correctionTailInsert + static_cast<int64_t>(corrections_.size()) - 1)
        return static_cast<int>(global - correctionTailInsert + 1);
    return -1;
}
std::vector<std::string> Engine::correctionCandidates(int offset, int limit) {
    std::vector<std::string> result;
    if (!correctionRootMatches() || offset < 0 || limit <= 0 || offset > std::numeric_limits<int>::max() - limit) return result;
    const int fixes = static_cast<int>(corrections_.size());
    const int end = offset + limit;
    for (int i = offset; i < end;) {
        const auto slot = correctionIndex(i);
        if (slot >= 0) {
            const auto& correction = corrections_[slot];
            result.insert(result.end(), {correction.text, correction.comment});
            ++i;
        } else {
            const int boundary = i < correctionInsert_ ? correctionInsert_ : i < correctionTailInsert ? correctionTailInsert : end;
            const int count = std::min(end, boundary) - i;
            const int original = i - (i > correctionInsert_ ? 1 : 0) - (i >= correctionTailInsert ? fixes - 1 : 0);
            const auto words = rawCandidates(original, count);
            result.insert(result.end(), words.begin(), words.end());
            if (static_cast<int>(words.size() / 2) < count) break;
            i += count;
        }
    }
    return result;
}
void Engine::presentCorrection(Snapshot& s, int pageSize, const std::string& selectKeys) {
    if (corrections_.empty()) return;
    if (!correctionRootMatches() || s.ascii || !s.commit.empty() || !s.strokeSequence.empty()) { clearCorrection(); return; }
    correctionPageSize_ = std::clamp(pageSize, 1, 256);
    correctionSelectKeys_ = selectKeys;
    auto words = correctionCandidates(correctionPage_ * correctionPageSize_, correctionPageSize_ + 1);
    s.lastPage = words.size() / 2 <= static_cast<size_t>(correctionPageSize_);
    const auto labels = s.labels;
    s.candidates.clear(); s.comments.clear(); s.labels.clear();
    const auto count = std::min(words.size() / 2, static_cast<size_t>(correctionPageSize_));
    for (size_t i = 0; i < count; ++i) {
        s.candidates.push_back(words[i * 2]); s.comments.push_back(words[i * 2 + 1]);
        s.labels.push_back(i < labels.size() ? labels[i] : i < selectKeys.size() ?
            selectKeys.substr(i, 1) + " " : std::to_string((i + 1) % 10) + " ");
    }
    correctionHighlight_ = count ? std::clamp(correctionHighlight_, 0, static_cast<int>(count) - 1) : 0;
    s.highlighted = count ? correctionHighlight_ : -1;
    s.page = correctionPage_;
    // Original first choice stays first, so its preview is still correct until the highlight moves.
    if (correctionPage_ || correctionHighlight_) s.preview.clear();
    s.strokeAvailable = false;
}
bool Engine::selectCorrection(int index, bool pageLocal, bool forget) {
    if (index < 0 || !correctionRootMatches() || (pageLocal && index >= correctionPageSize_)) return false;
    const int64_t global = index + (pageLocal ? static_cast<int64_t>(correctionPage_) * correctionPageSize_ : 0);
    const int slot = correctionIndex(global);
    if (slot < 0) {
        const auto extra = static_cast<int64_t>(corrections_.size()) - 1;
        const auto target = static_cast<size_t>(global - (global > correctionInsert_ ? 1 : 0) -
            (global >= correctionTailInsert ? extra : 0));
        clearCorrection();
        if (forget) return RIME_API_AVAILABLE(api_, delete_candidate) && api_->delete_candidate(session_, target);
        return api_->select_candidate(session_, target);
    }
    // A correction was queried in a private session. Recompose in the real session, verify the
    // displayed word again, then select it through librime so normal learning remains effective.
    if (forget) return false;
    const auto correction = corrections_[static_cast<size_t>(slot)];
    const auto original = correctionInput_;
    clearCorrection(); clearStroke();
    if (!api_->set_input(session_, correction.input.c_str())) { api_->set_input(session_, original.c_str()); return false; }
    RimeContext ctx{}; RIME_STRUCT_INIT(RimeContext, ctx);
    bool verified = false;
    if (api_->get_context(session_, &ctx)) {
        verified = wholeCandidate(ctx) && text(ctx.menu.candidates[0].text) == correction.text &&
            text(api_->get_input(session_)) == correction.input;
        api_->free_context(&ctx);
    }
    if (verified && api_->select_candidate(session_, 0)) return true;
    api_->set_input(session_, original.c_str());
    return false;
}
bool Engine::correctionAction(int action, int index) {
    if (corrections_.empty()) return false;
    if (!correctionRootMatches()) { clearCorrection(); return true; }
    if (action == 1 || action == 11 || action == 5 || action == 12) {
        selectCorrection(index, action == 1 || action == 5, action == 5 || action == 12);
        return true;
    }
    if (action == 2) {
        if (index < 0) correctionPage_ = std::max(0, correctionPage_ - 1);
        else if (correctionPage_ < std::numeric_limits<int>::max() / 256 - 1 &&
            !correctionCandidates((correctionPage_ + 1) * correctionPageSize_, 1).empty()) ++correctionPage_;
        correctionHighlight_ = 0;
        return true;
    }
    if (action == 13) return true;
    // Stroke filtering is based on the original menu. A gesture exits correction first.
    if (action == 16) { clearCorrection(); return true; }
    if (action == 14 || action == 15) return true; // No sequence bindings on synthetic items.
    clearCorrection();
    return false;
}
bool Engine::correctionKey(int sym, int mask) {
    if (corrections_.empty()) return false;
    if (!correctionRootMatches()) { clearCorrection(); return true; }
    const bool modified = (mask & ((1 << 0) | (1 << 2) | (1 << 3) | (1 << 6) | (1 << 26))) != 0;
    int slot = -1;
    int digit = sym >= '0' && sym <= '9' ? sym - '0' : sym >= 0xffb0 && sym <= 0xffb9 ? sym - 0xffb0 : -1;
    if (digit >= 0 && correctionSelectKeys_.empty()) slot = digit ? digit - 1 : 9;
    else if (sym > 0 && sym < 128) {
        const auto found = correctionSelectKeys_.find(static_cast<char>(sym));
        if (found != std::string::npos) slot = static_cast<int>(found);
    }
    if (!modified && (sym == ' ' || sym == 0xff80 || slot >= 0)) {
        selectCorrection(slot >= 0 ? slot : correctionHighlight_, true);
        return true;
    }
    const bool prior = sym == 0xff55 || sym == 0xff9a || sym == '-';
    const bool next = sym == 0xff56 || sym == 0xff9b || sym == '=';
    if (!modified && (prior || next)) { correctionAction(2, prior ? -1 : 1); return true; }
    if (!modified && (sym == 0xff52 || sym == 0xff54)) {
        auto words = correctionCandidates(correctionPage_ * correctionPageSize_, correctionPageSize_);
        correctionHighlight_ = std::clamp(correctionHighlight_ + (sym == 0xff52 ? -1 : 1), 0,
            std::max(0, static_cast<int>(words.size() / 2) - 1));
        return true;
    }
    // Enter keeps the schema's raw-input binding. Edits, cursor movement and shortcuts leave the overlay.
    clearCorrection();
    return false;
}
} // namespace direct_rime
