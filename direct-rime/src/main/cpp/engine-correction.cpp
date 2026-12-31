/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "engine.h"
#include <algorithm>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstring>
#include <limits>
#include <locale>
#include <sstream>

namespace direct_rime {
namespace {
constexpr size_t maxCorrections = 3;
constexpr int competitionLimit = 32;
// Single-pass K=2 probe: read the top two native candidates per variant spelling.
constexpr int variantCandidateLimit = 2;
// A rank-2 candidate is an alternative explanation of the same probe spelling.
// It pays a fixed penalty so it only surfaces when the primary is absent or
// weaker, never outranks the primary of its own spelling, and never takes the
// top slot from the original first candidate.
constexpr double secondaryCandidatePenalty = 2.0;
// Keep a same-spelling rank-2 order score strictly below its rank-1 primary.
constexpr double sameSpellingOrderGap = 1e-9;
// W11 heldout-v5 validation (373 rows): skipping full-pinyin variants above
// this edit cost before probing reduced garbage corrections, budget
// exhaustion and latency without losing clean/proper-name recall. Deliberately
// limited to "lince": double-pinyin costs (duplicate 2.0, deletion 3.0,
// insertion 3.5) would make a 2.0 cap drop every single-key deletion/insertion
// variant, so double-pinyin keeps its existing recall until separately measured.
constexpr double maxFullPinyinProbeEditCost = 2.0;
// W22 protocol: Kotlin prepends an exact "#relax-unsegmentable" first line when
// a long unsegmentable full-pinyin input needs a wider pre-probe window. The
// header is ignored unless the contextual model is active and the input is long
// enough, so external callers cannot widen probing on their own.
constexpr double contextualRelaxedFullPinyinProbeEditCost = 4.5;
constexpr size_t contextualRelaxedMinInputLength = 8;
constexpr const char* relaxUnsegmentableHeader = "#relax-unsegmentable";
// Dictionary log weights need a keyboard prior; otherwise a common but less
// plausible edit can outrank a nearby-key explanation. This is a heuristic.
constexpr double keyboardCostWeight = 6.0;
// When the live schema actually enables the contextual language model
// (translator/contextual_suggestions and an existing grammar/language .gram),
// the model's own sentence weights already rank words, so the keyboard prior
// and flip margin can be looser. Otherwise fail closed to the base constants.
constexpr double contextualKeyboardCostWeight = 4.5;
// A complete original spelling is already a plausible explanation. Require
// more than three score points before displacing it; small gains keep the
// correction available further down without changing the user's blind choice.
constexpr double wholeOriginalFlipMargin = 3.0;
constexpr double contextualWholeOriginalFlipMargin = 2.0;
// With the contextual model active, a correction far below the original top
// score is noise; skip it. Only applied when a complete original top weight is
// finite, matching the W15/W16 frozen window semantics.
constexpr double contextualMaxScoreDropFromOriginalTop = 6.0;
// Keep original candidates between corrections when a complete path exists.
// The total recall cap stays unchanged, including corrections after the menu.
constexpr size_t maxCorrectionsBeforeWholeOriginal = 1;
// Prefix-truncation variants were frequently left unused in opt-in samples.
// The 0.5 edit-cost offset is a conservative 3-point native score penalty.
constexpr double prefixTruncationPenalty = 0.5;
std::string text(const char* value) { return value ? value : ""; }
// Text equality alone cannot distinguish a lowercase dictionary word from a
// raw-code echo. Callers must also require full Phrase coverage in the private
// probe metadata before treating this as an explicit dictionary match.
bool explicitAsciiMatch(const std::string& candidate, const std::string& input) {
    if (candidate.empty() || candidate.size() > 512) return false;
    std::string compact;
    compact.reserve(candidate.size());
    for (const unsigned char c : candidate) {
        if (c >= 0x80) return false;
        if (std::isspace(c)) continue;
        compact.push_back(static_cast<char>(std::tolower(c)));
    }
    if (compact.size() != input.size()) return false;
    for (size_t i = 0; i < compact.size(); ++i)
        if (compact[i] != static_cast<char>(std::tolower(static_cast<unsigned char>(input[i])))) return false;
    return true;
}
// Bounded optimal-string-alignment distance: an adjacent transposition is one edit.
int editCount(const std::string& raw, const std::string& target) {
    int cost[26][26]{};
    for (size_t i = 0; i <= raw.size(); ++i) cost[i][0] = static_cast<int>(i);
    for (size_t j = 0; j <= target.size(); ++j) cost[0][j] = static_cast<int>(j);
    for (size_t i = 1; i <= raw.size(); ++i) for (size_t j = 1; j <= target.size(); ++j) {
        cost[i][j] = std::min({cost[i - 1][j] + 1, cost[i][j - 1] + 1,
            cost[i - 1][j - 1] + (raw[i - 1] != target[j - 1])});
        if (i > 1 && j > 1 && raw[i - 1] == target[j - 2] && raw[i - 2] == target[j - 1])
            cost[i][j] = std::min(cost[i][j], cost[i - 2][j - 2] + 1);
    }
    return cost[raw.size()][target.size()];
}
std::optional<double> probeWeight(const std::string& comment, size_t inputLength, bool whole) {
    // Reuse the audit parser so LC1 and LC2 share one validation contract.
    const auto metadata = parseCoverageMetadata(comment, inputLength);
    if (metadata.state != CoverageMetadata::State::Valid) return std::nullopt;
    if (metadata.end != static_cast<int>(inputLength)) {
        if (whole) return std::nullopt;
        // A prefix cannot be compared as though its log weight explained the
        // remaining input. Complete explanations compete before partial ones.
        return -std::numeric_limits<double>::infinity();
    }
    return metadata.weight;
}
bool outranksOriginal(double correctionScore, double originalWeight, double flipMargin) {
    // Valid prefix metadata yields -infinity: an incomplete explanation does
    // not gain the protection intended for a complete, legal original path.
    return correctionScore > originalWeight +
        (std::isfinite(originalWeight) ? flipMargin : 0.0);
}
}
void Engine::clearCorrection() {
    corrections_.clear(); correctionPositions_.clear(); correctionPromoted_.clear();
    correctionInput_.clear(); correctionSelectKeys_.clear();
    correctionPage_ = correctionHighlight_ = 0;
    correctionScanLimit_ = 1;
}
bool Engine::correctionRootMatches() const {
    if (corrections_.empty() || sessionNoLearning_ || correctionOptions_ != optionsRevision_.load() ||
        !RIME_API_AVAILABLE(api_, get_input) || !RIME_API_AVAILABLE(api_, get_caret_pos)) return false;
    const char* input = api_->get_input(session_);
    return input && correctionInput_ == input && api_->get_caret_pos(session_) == correctionInput_.size();
}
void Engine::buildCorrection(const std::string& variants) {
    clearCorrection();
    correctionDiagnostics_ = {};
    if (variants.empty() || variants.size() > 4096 || sessionNoLearning_ || !strokeSequence_.empty() ||
        !RIME_API_AVAILABLE(api_, set_input) || !RIME_API_AVAILABLE(api_, get_input) ||
        !RIME_API_AVAILABLE(api_, get_caret_pos) || !RIME_API_AVAILABLE(api_, select_candidate) ||
        !RIME_API_AVAILABLE(api_, candidate_list_from_index) || !RIME_API_AVAILABLE(api_, candidate_list_next) ||
        !RIME_API_AVAILABLE(api_, candidate_list_end) || api_->get_option(session_, "ascii_mode") ||
        api_->get_option(session_, "private_mode") || api_->get_option(session_, "_no_learning")) return;
    char schema[1024]{};
    if (!api_->get_current_schema(session_, schema, sizeof(schema)) || !correctionSchemaSupported(schema)) return;
    const auto original = text(api_->get_input(session_));
    if (!correctionSpelling(original) || original.size() > 24 || api_->get_caret_pos(session_) != original.size()) return;
    RimeContext root{}; RIME_STRUCT_INIT(RimeContext, root);
    if (!api_->get_context(session_, &root)) return;
    // Invalid trailing spelling can leave the original menu covering only a prefix.
    // The probe must still produce a whole-input candidate before we offer a correction.
    const bool eligible = root.menu.page_no == 0 && root.composition.sel_start == 0 &&
        root.composition.cursor_pos == root.composition.length && root.menu.highlighted_candidate_index <= 0;
    api_->free_context(&root);
    if (!eligible) return;
    const bool modelActive = contextualModelActive(schema);
    const double activeKeyboardCostWeight = modelActive ? contextualKeyboardCostWeight : keyboardCostWeight;
    const double activeFlipMargin = modelActive ? contextualWholeOriginalFlipMargin : wholeOriginalFlipMargin;
    const std::optional<double> activeDropWindow = modelActive ?
        std::optional<double>(contextualMaxScoreDropFromOriginalTop) : std::nullopt;
    const auto originals = rawCandidates(0, competitionLimit);
    std::map<std::string, int> originalIndices;
    for (size_t i = 0; i + 1 < originals.size(); i += 2) {
        originalIndices.emplace(originals[i], static_cast<int>(i / 2));
    }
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
    api_->set_option(probe, "_lince_correction_probe", true);
    // Obtain comparable original-spelling weights in the same private session.
    // Match text, not indices: probe-only filters may change which items appear.
    std::map<std::string, double> originalWeights;
    const auto originalProbeStart = std::chrono::steady_clock::now();
    if (!api_->set_input(probe, original.c_str()) || text(api_->get_input(probe)) != original) return;
    const auto probedOriginals = rawCandidates(0, competitionLimit, probe);
    std::set<std::string> explicitDictionaryWords;
    for (size_t i = 0; i + 1 < probedOriginals.size(); i += 2) {
        const auto weight = probeWeight(probedOriginals[i + 1], original.size(), false);
        if (weight) {
            const auto found = originalWeights.find(probedOriginals[i]);
            if (found == originalWeights.end()) originalWeights.emplace(probedOriginals[i], *weight);
            else found->second = std::max(found->second, *weight);
        }
        // LC1/LC2 metadata is emitted only for genuine Phrase/Sentence objects. Requiring
        // full coverage distinguishes "gists" from a plain raw-code echo and
        // rejects prefix dictionary matches even if their text happens to fit.
        if (explicitAsciiMatch(probedOriginals[i], original) &&
            probeWeight(probedOriginals[i + 1], original.size(), true))
            explicitDictionaryWords.insert(probedOriginals[i]);
    }
    correctionDiagnostics_.originalProbeUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - originalProbeStart).count();
    std::vector<int> protectedOriginals;
    bool hasWholeOriginal = false;
    for (size_t i = 0; i + 1 < originals.size(); i += 2) {
        if (explicitDictionaryWords.count(originals[i])) protectedOriginals.push_back(static_cast<int>(i / 2));
        const auto weight = originalWeights.find(originals[i]);
        if (weight != originalWeights.end() && std::isfinite(weight->second)) hasWholeOriginal = true;
    }
    std::optional<double> originalTopWeight;
    if (activeDropWindow && hasWholeOriginal && originals.size() >= 2) {
        const auto top = originalWeights.find(originals[0]);
        if (top != originalWeights.end() && std::isfinite(top->second)) originalTopWeight = top->second;
    }
    // Keep a full English dictionary match at the top; lower matches form a
    // barrier before which no corrections can be inserted. This does not skip
    // segmentable Chinese pinyin: “我们在聊一会／我们再聊一会” still competes.
    if (!protectedOriginals.empty() && protectedOriginals.front() == 0) return;
    // External profiles without metadata have no defensible common score scale.
    if (!originals.empty() && originalWeights.empty()) return;
    // Budget variant probing separately so original-spelling lookup does not consume the 24ms window.
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(24);
    const auto variantProbeStart = std::chrono::steady_clock::now();
    struct VariantProbeTimer {
        CorrectionDiagnostics& diagnostics;
        std::chrono::steady_clock::time_point start;
        ~VariantProbeTimer() {
            diagnostics.variantProbeUs = std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::steady_clock::now() - start).count();
        }
    } variantProbeTimer{correctionDiagnostics_, variantProbeStart};
    std::istringstream lines(variants);
    std::string variant;
    // Consume the optional relax header before counting variants; it is neither
    // a probe candidate nor subject to the 96-variant cap.
    bool relaxHeader = false;
    if (std::getline(lines, variant) && variant == relaxUnsegmentableHeader) {
        relaxHeader = true;
    } else {
        lines.clear();
        lines.seekg(0);
    }
    int count = 0;
    const bool fullPinyin = std::string(schema) == "lince";
    const double activeMaxFullPinyinProbeEditCost =
        (relaxHeader && modelActive && fullPinyin &&
         original.size() >= contextualRelaxedMinInputLength) ?
        contextualRelaxedFullPinyinProbeEditCost : maxFullPinyinProbeEditCost;
    // An explicit apostrophe boundary is a deliberate whole-spelling hint: keep
    // originals[0] first while still allowing corrections from slot 2 onward.
    const bool protectApostropheTop = fullPinyin && hasWholeOriginal && original.find('\'') != std::string::npos;
    while (count++ < 96 && std::getline(lines, variant)) {
        if (std::chrono::steady_clock::now() >= deadline) {
            correctionDiagnostics_.budgetExhausted = true;
            break;
        }
        std::optional<double> searchCost;
        const auto delimiter = variant.find('\t');
        if (delimiter != std::string::npos) {
            std::istringstream encodedCost(variant.substr(delimiter + 1));
            encodedCost.imbue(std::locale::classic());
            double value = 0;
            if (!(encodedCost >> value) || encodedCost.peek() != std::char_traits<char>::eof() ||
                !std::isfinite(value) || value < 0 || value > 100) continue;
            searchCost = value;
            variant.resize(delimiter);
        }
        if (fullPinyin && searchCost && *searchCost > activeMaxFullPinyinProbeEditCost) continue;
        if (!correctionSpelling(variant) || variant == original) continue;
        ++correctionDiagnostics_.variantsTried;
        api_->clear_composition(probe);
        if (!api_->set_input(probe, variant.c_str()) || text(api_->get_input(probe)) != variant) continue;
        RimeContext ctx{}; RIME_STRUCT_INIT(RimeContext, ctx);
        if (!api_->get_context(probe, &ctx)) continue;
        // A whole, unconfirmed composition is the precondition for any variant item.
        const bool wholeComposition = ctx.composition.sel_start == 0 &&
            ctx.composition.sel_end == ctx.composition.length &&
            ctx.composition.cursor_pos == ctx.composition.length && ctx.composition.length > 0;
        if (wholeComposition) {
            const auto readStart = std::chrono::steady_clock::now();
            const auto variantCandidates = rawCandidates(0, variantCandidateLimit, probe);
            correctionDiagnostics_.candidateReadUs += std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::steady_clock::now() - readStart).count();
            bool hasPrimaryForVariant = false;
            double primaryScoreForVariant = 0.0;
            for (size_t slot = 0; slot * 2 + 1 < variantCandidates.size(); ++slot) {
                const bool secondary = slot > 0;
                const auto& word = variantCandidates[slot * 2];
                const auto& comment = variantCandidates[slot * 2 + 1];
                std::u16string decoded;
                // Do not offer an English/raw-code echo as a Chinese correction.
                if (word.empty() || word.size() > 512 || !utf16(word, decoded) ||
                    !std::all_of(decoded.begin(), decoded.end(), [](char16_t c) { return c >= 0x2e80; })) continue;
                const auto existing = originalIndices.find(word);
                const auto weight = probeWeight(comment, variant.size(), true);
                if (!weight) continue;
                const bool prefixTruncation = original.size() > variant.size() &&
                    original.compare(0, variant.size(), variant) == 0;
                double score = *weight - activeKeyboardCostWeight *
                    (searchCost.value_or(editCount(original, variant)) +
                     (prefixTruncation ? prefixTruncationPenalty : 0.0));
                if (secondary) score -= secondaryCandidatePenalty;
                // A rank-2 candidate never replaces or promotes the original top candidate.
                if (secondary && existing != originalIndices.end() && existing->second == 0) continue;
                const auto originalWeight = originalWeights.find(word);
                // Same-text promotion must pass the same margin as insertion:
                // hiding the original duplicate must not bypass its protection.
                // A partial duplicate still yields to a complete correction.
                if (existing != originalIndices.end() &&
                    (originalWeight == originalWeights.end() ||
                     !outranksOriginal(score, originalWeight->second, activeFlipMargin))) continue;
                if (activeDropWindow && originalTopWeight &&
                    score < *originalTopWeight - *activeDropWindow) continue;
                // Same-spelling guard: a rank-2 candidate may never outrank the
                // rank-1 candidate from its own probe spelling in final ordering.
                double orderScore = score;
                if (secondary && hasPrimaryForVariant)
                    orderScore = std::min(orderScore, primaryScoreForVariant - sameSpellingOrderGap);
                CorrectionCandidate candidate{variant, word, "纠错 · " + variant,
                    existing == originalIndices.end() ? -1 : existing->second, score, secondary, orderScore};
                const auto duplicate = std::find_if(corrections_.begin(), corrections_.end(),
                    [&](const auto& item) { return item.text == word; });
                if (duplicate == corrections_.end()) {
                    corrections_.push_back(std::move(candidate));
                    if (secondary) ++correctionDiagnostics_.secondaryHits;
                } else {
                    // Cross-spelling dedupe keeps the higher score; an exact tie keeps rank-1.
                    const bool better = score > *duplicate->score ||
                        (score == *duplicate->score && duplicate->secondary && !secondary);
                    if (better) {
                        *duplicate = std::move(candidate);
                        if (secondary) ++correctionDiagnostics_.secondaryHits;
                    }
                }
                if (!secondary) { hasPrimaryForVariant = true; primaryScoreForVariant = score; }
            }
        }
        api_->free_context(&ctx);
    }
#if INPUT_DIAGNOSTICS
#ifdef DIRECT_RIME_HAS_LOG_HANDLER
    if (log_.write) {
        std::ostringstream summary;
        summary.imbue(std::locale::classic());
        summary << "correction diagnostics: originalProbeUs=" << correctionDiagnostics_.originalProbeUs
                << " variantProbeUs=" << correctionDiagnostics_.variantProbeUs
                << " candidateReadUs=" << correctionDiagnostics_.candidateReadUs
                << " variantsTried=" << correctionDiagnostics_.variantsTried
                << " budgetExhausted=" << (correctionDiagnostics_.budgetExhausted ? 1 : 0)
                << " secondaryHits=" << correctionDiagnostics_.secondaryHits;
        const auto message = summary.str();
        log_.write(RIME_LOG_INFO, message.c_str());
    }
#endif
#endif
    if (!corrections_.empty()) {
        std::stable_sort(corrections_.begin(), corrections_.end(),
            [](const auto& a, const auto& b) {
                if (a.orderScore != b.orderScore) return a.orderScore > b.orderScore;
                if (a.secondary != b.secondary) return !a.secondary;
                return false;
            });
        if (corrections_.size() > maxCorrections) corrections_.resize(maxCorrections);
        std::vector<int> promoted;
        for (const auto& item : corrections_)
            if (item.originalIndex >= 0 &&
                !(protectApostropheTop && item.originalIndex == 0))
                promoted.push_back(item.originalIndex);
        std::sort(promoted.begin(), promoted.end());
        std::vector<size_t> remaining(corrections_.size());
        for (size_t k = 0; k < remaining.size(); ++k) remaining[k] = k;
        std::vector<CorrectionCandidate> ordered;
        ordered.reserve(corrections_.size());
        std::vector<int> placed;
        int position = 0;
        // Preserve Rime's original order, require a clear lead over complete
        // candidates, and interleave corrections instead of flooding a menu
        // that already has a complete path. Prefix-only input keeps full recall.
        for (size_t i = 0; i + 1 < originals.size(); i += 2) {
            const int originalIndex = static_cast<int>(i / 2);
            if (std::binary_search(promoted.begin(), promoted.end(), originalIndex)) continue;
            const auto weight = originalWeights.find(originals[i]);
            const bool beforeProtected = std::any_of(protectedOriginals.begin(), protectedOriginals.end(),
                [originalIndex](int protectedIndex) { return originalIndex <= protectedIndex; });
            size_t inserted = 0;
            const auto insertionLimit = hasWholeOriginal ? maxCorrectionsBeforeWholeOriginal : maxCorrections;
            // Unscored schema items keep their native priority.
            while (!(protectApostropheTop && i == 0) && !beforeProtected &&
                   !remaining.empty() && weight != originalWeights.end() && inserted < insertionLimit) {
                // A rank-2 candidate never occupies the top menu slot or moves
                // ahead of original[0] (including a promoted original[0]).
                const bool requirePrimary = (position == 0 || i == 0);
                size_t pick = remaining.size();
                for (size_t k = 0; k < remaining.size(); ++k) {
                    if (requirePrimary && corrections_[remaining[k]].secondary) continue;
                    pick = k;
                    break;
                }
                if (pick == remaining.size()) break;
                const auto& candidate = corrections_[remaining[pick]];
                if (!outranksOriginal(*candidate.score, weight->second, activeFlipMargin)) break;
                const size_t slot = remaining[pick];
                remaining.erase(remaining.begin() + static_cast<std::ptrdiff_t>(pick));
                ordered.push_back(std::move(corrections_[slot]));
                placed.push_back(position++);
                ++inserted;
            }
            ++position;
        }
        for (const size_t slot : remaining) {
            ordered.push_back(std::move(corrections_[slot]));
            placed.push_back(position++);
        }
        corrections_ = std::move(ordered);
        correctionPositions_ = std::move(placed);
        for (const auto& item : corrections_)
            if (item.originalIndex >= 0 && !(protectApostropheTop && item.originalIndex == 0))
                correctionPromoted_.push_back(item.originalIndex);
        std::sort(correctionPromoted_.begin(), correctionPromoted_.end());
        correctionInput_ = original;
        correctionOptions_ = optionsRevision_.load();
        correctionScanLimit_ = variantCandidateLimit;
        clearStroke();
    }
}
int Engine::correctionIndex(int64_t global) const {
    const auto found = std::lower_bound(correctionPositions_.begin(), correctionPositions_.end(), global);
    return found != correctionPositions_.end() && *found == global ?
        static_cast<int>(found - correctionPositions_.begin()) : -1;
}
int64_t Engine::correctionOriginalIndex(int64_t index) const {
    index -= std::lower_bound(correctionPositions_.begin(), correctionPositions_.end(), index) - correctionPositions_.begin();
    for (const auto promoted : correctionPromoted_) {
        if (promoted > index) break;
        ++index;
    }
    return index;
}
std::vector<std::string> Engine::correctionCandidates(int offset, int limit) {
    std::vector<std::string> result;
    if (!correctionRootMatches() || offset < 0 || limit <= 0 || offset > std::numeric_limits<int>::max() - limit) return result;
    const int end = offset + limit;
    for (int i = offset; i < end;) {
        const auto slot = correctionIndex(i);
        if (slot >= 0) {
            const auto& correction = corrections_[slot];
            result.insert(result.end(), {correction.text, correction.comment});
            ++i;
        } else {
            const auto next = std::upper_bound(correctionPositions_.begin(), correctionPositions_.end(), i);
            const int count = (next == correctionPositions_.end() ? end : std::min(end, *next)) - i;
            const auto original = correctionOriginalIndex(i);
            if (original > std::numeric_limits<int>::max()) break;
            const auto nextPromoted = std::upper_bound(correctionPromoted_.begin(), correctionPromoted_.end(), original);
            const int contiguous = nextPromoted == correctionPromoted_.end() ? count :
                static_cast<int>(std::min<int64_t>(count, *nextPromoted - original));
            const auto words = rawCandidates(static_cast<int>(original), contiguous);
            result.insert(result.end(), words.begin(), words.end());
            if (static_cast<int>(words.size() / 2) < contiguous) break;
            i += contiguous;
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
    const auto highlighted = static_cast<int64_t>(correctionPage_) * correctionPageSize_ + correctionHighlight_;
    const auto correction = correctionIndex(highlighted);
    if (correction >= 0) s.preview = corrections_[correction].text;
    else if (highlighted || correctionOriginalIndex(0) != 0) s.preview.clear();
    s.strokeAvailable = false;
}
bool Engine::selectCorrection(int index, bool pageLocal, bool forget) {
    if (index < 0 || !correctionRootMatches() || (pageLocal && index >= correctionPageSize_)) return false;
    const int64_t global = index + (pageLocal ? static_cast<int64_t>(correctionPage_) * correctionPageSize_ : 0);
    const int slot = correctionIndex(global);
    if (slot < 0) {
        const auto target = static_cast<size_t>(correctionOriginalIndex(global));
        clearCorrection();
        if (forget) return RIME_API_AVAILABLE(api_, delete_candidate) && api_->delete_candidate(session_, target);
        return api_->select_candidate(session_, target);
    }
    const auto correction = corrections_[static_cast<size_t>(slot)];
    if (correction.originalIndex >= 0) {
        const auto target = rawCandidates(correction.originalIndex, 1);
        if (target.empty() || target[0] != correction.text) { clearCorrection(); return false; }
        if (forget) {
            clearCorrection();
            return RIME_API_AVAILABLE(api_, delete_candidate) &&
                api_->delete_candidate(session_, static_cast<size_t>(correction.originalIndex));
        }
    }
    // A correction was queried in a private session. Recompose in the real session, verify the
    // displayed word again, then select it through librime so normal learning remains effective.
    // Even an original candidate with identical text may cover only a prefix of the raw input.
    if (forget) return false;
    const auto original = correctionInput_;
    const auto target = correction;
    const int scanLimit = correctionScanLimit_;
    clearCorrection(); clearStroke();
    if (!api_->set_input(session_, target.input.c_str())) { api_->set_input(session_, original.c_str()); return false; }
    RimeContext ctx{}; RIME_STRUCT_INIT(RimeContext, ctx);
    bool wholeComposition = false, inputMatches = false, verified = false;
    std::string commitPreview;
    int menuCandidates = 0;
    if (api_->get_context(session_, &ctx)) {
        wholeComposition = ctx.composition.sel_start == 0 &&
            ctx.composition.sel_end == ctx.composition.length &&
            ctx.composition.cursor_pos == ctx.composition.length && ctx.composition.length > 0;
        inputMatches = text(api_->get_input(session_)) == target.input;
        commitPreview = text(ctx.commit_text_preview);
        menuCandidates = ctx.menu.num_candidates;
        api_->free_context(&ctx);
    }
    if (wholeComposition && inputMatches) {
        const auto candidates = rawCandidates(0, scanLimit);
        int targetIdx = -1;
        for (int i = 0; i + 1 < static_cast<int>(candidates.size()); i += 2) {
            if (candidates[i] == target.text) { targetIdx = i / 2; break; }
        }
        if (targetIdx == 0) verified = commitPreview == target.text;
        else if (targetIdx > 0) verified = targetIdx < menuCandidates;
        if (verified && api_->select_candidate(session_, static_cast<size_t>(targetIdx))) return true;
    }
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
