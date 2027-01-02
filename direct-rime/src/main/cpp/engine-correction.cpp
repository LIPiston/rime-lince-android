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
// Private scored-decode results are validated against the global replay window used by
// selectCorrection; legacy builds keep their K=2 replay window unchanged.
constexpr int scoredCorrectionScanLimit = 32;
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
// Owns one temporary private probe session; destroyed before any legacy fallback probe exists.
struct CorrectionProbeOwner {
    RimeApi* api = nullptr;
    RimeSessionId id = 0;
    std::atomic<RimeSessionId>* active = nullptr;
    CorrectionProbeOwner() = default;
    CorrectionProbeOwner(RimeApi* api, RimeSessionId id, std::atomic<RimeSessionId>* active)
        : api(api), id(id), active(active) {}
    CorrectionProbeOwner(const CorrectionProbeOwner&) = delete;
    CorrectionProbeOwner& operator=(const CorrectionProbeOwner&) = delete;
    ~CorrectionProbeOwner() { reset(); }
    void reset() {
        if (api && id) {
            api->destroy_session(id);
            active->store(0);
        }
        api = nullptr;
        id = 0;
        active = nullptr;
    }
};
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
bool Engine::correctionPrecondition(CorrectionContext& context) {
    if (sessionNoLearning_ || !strokeSequence_.empty() ||
        !RIME_API_AVAILABLE(api_, set_input) || !RIME_API_AVAILABLE(api_, get_input) ||
        !RIME_API_AVAILABLE(api_, get_caret_pos) || !RIME_API_AVAILABLE(api_, select_candidate) ||
        !RIME_API_AVAILABLE(api_, candidate_list_from_index) || !RIME_API_AVAILABLE(api_, candidate_list_next) ||
        !RIME_API_AVAILABLE(api_, candidate_list_end) || api_->get_option(session_, "ascii_mode") ||
        api_->get_option(session_, "private_mode") || api_->get_option(session_, "_no_learning")) return false;
    char schema[1024]{};
    if (!api_->get_current_schema(session_, schema, sizeof(schema)) || !correctionSchemaSupported(schema))
        return false;
    context.schema = schema;
    context.original = text(api_->get_input(session_));
    if (!correctionSpelling(context.original) || context.original.size() > 24 ||
        api_->get_caret_pos(session_) != context.original.size()) return false;
    RimeContext root{}; RIME_STRUCT_INIT(RimeContext, root);
    if (!api_->get_context(session_, &root)) return false;
    // Invalid trailing spelling can leave the original menu covering only a prefix.
    // The probe must still produce a whole-input candidate before we offer a correction.
    const bool eligible = root.menu.page_no == 0 && root.composition.sel_start == 0 &&
        root.composition.cursor_pos == root.composition.length && root.menu.highlighted_candidate_index <= 0;
    api_->free_context(&root);
    if (!eligible) return false;
    context.modelActive = contextualModelActive(context.schema);
    context.keyboardCostWeight = context.modelActive ? contextualKeyboardCostWeight : keyboardCostWeight;
    context.flipMargin = context.modelActive ? contextualWholeOriginalFlipMargin : wholeOriginalFlipMargin;
    context.dropWindow = context.modelActive ?
        std::optional<double>(contextualMaxScoreDropFromOriginalTop) : std::nullopt;
    context.originals = rawCandidates(0, competitionLimit);
    context.originalIndices.clear();
    for (size_t i = 0; i + 1 < context.originals.size(); i += 2) {
        context.originalIndices.emplace(context.originals[i], static_cast<int>(i / 2));
    }
    context.optionState = options();
    return true;
}
RimeSessionId Engine::openCorrectionProbe(const std::string& schema,
                                         const std::vector<std::string>& optionState) {
    const auto probe = api_->create_session();
    if (!probe) return 0;
    correctionProbe_.store(probe);
    // One temporary, non-learning session per idle query; never an additional owner/thread.
    CorrectionProbeOwner cleanup{api_, probe, &correctionProbe_};
    api_->set_option(probe, "private_mode", true);
    api_->set_option(probe, "_no_learning", true);
    if (!api_->select_schema(probe, schema.c_str())) return 0;
    for (size_t i = 0; i + 3 < optionState.size(); i += 4) {
        if (optionState[i] != "private_mode" && optionState[i] != "_no_learning")
            api_->set_option(probe, optionState[i].c_str(), optionState[i + 2] == "1");
    }
    api_->set_option(probe, "ascii_mode", false);
    api_->set_option(probe, "private_mode", true);
    api_->set_option(probe, "_no_learning", true);
    api_->set_option(probe, "_lince_correction_probe", true);
    cleanup.api = nullptr;
    cleanup.id = 0;
    cleanup.active = nullptr;
    return probe;
}
bool Engine::prepareCorrectionOriginals(RimeSessionId probe, CorrectionContext& context) {
    // Obtain comparable original-spelling weights in the same private session.
    // Match text, not indices: probe-only filters may change which items appear.
    std::map<std::string, double> originalWeights;
    const auto originalProbeStart = std::chrono::steady_clock::now();
    if (!api_->set_input(probe, context.original.c_str()) ||
        text(api_->get_input(probe)) != context.original) return false;
    const auto probedOriginals = rawCandidates(0, competitionLimit, probe);
    std::set<std::string> explicitDictionaryWords;
    for (size_t i = 0; i + 1 < probedOriginals.size(); i += 2) {
        const auto weight = probeWeight(probedOriginals[i + 1], context.original.size(), false);
        if (weight) {
            const auto found = originalWeights.find(probedOriginals[i]);
            if (found == originalWeights.end()) originalWeights.emplace(probedOriginals[i], *weight);
            else found->second = std::max(found->second, *weight);
        }
        // LC1/LC2 metadata is emitted only for genuine Phrase/Sentence objects. Requiring
        // full coverage distinguishes "gists" from a plain raw-code echo and
        // rejects prefix dictionary matches even if their text happens to fit.
        if (explicitAsciiMatch(probedOriginals[i], context.original) &&
            probeWeight(probedOriginals[i + 1], context.original.size(), true))
            explicitDictionaryWords.insert(probedOriginals[i]);
    }
    correctionDiagnostics_.originalProbeUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - originalProbeStart).count();
    context.originalWeights = std::move(originalWeights);
    context.protectedOriginals.clear();
    context.hasWholeOriginal = false;
    for (size_t i = 0; i + 1 < context.originals.size(); i += 2) {
        if (explicitDictionaryWords.count(context.originals[i]))
            context.protectedOriginals.push_back(static_cast<int>(i / 2));
        const auto weight = context.originalWeights.find(context.originals[i]);
        if (weight != context.originalWeights.end() && std::isfinite(weight->second))
            context.hasWholeOriginal = true;
    }
    context.originalTopWeight.reset();
    if (context.dropWindow && context.hasWholeOriginal && context.originals.size() >= 2) {
        const auto top = context.originalWeights.find(context.originals[0]);
        if (top != context.originalWeights.end() && std::isfinite(top->second))
            context.originalTopWeight = top->second;
    }
    // Keep a full English dictionary match at the top; lower matches form a
    // barrier before which no corrections can be inserted. This does not skip
    // segmentable Chinese pinyin: “我们在聊一会／我们再聊一会” still competes.
    if (!context.protectedOriginals.empty() && context.protectedOriginals.front() == 0) return false;
    // External profiles without metadata have no defensible common score scale.
    if (!context.originals.empty() && context.originalWeights.empty()) return false;
    return true;
}
std::optional<double> Engine::considerCorrectionCandidate(const CorrectionContext& context,
        const std::string& spelling, const std::string& word, double weight,
        double spellingCost, bool secondary, const std::optional<double>& primaryScore) {
    const auto existing = context.originalIndices.find(word);
    const bool prefixTruncation = context.original.size() > spelling.size() &&
        context.original.compare(0, spelling.size(), spelling) == 0;
    double score = weight - context.keyboardCostWeight *
        (spellingCost + (prefixTruncation ? prefixTruncationPenalty : 0.0));
    if (secondary) score -= secondaryCandidatePenalty;
    // A rank-2 candidate never replaces or promotes the original top candidate.
    if (secondary && existing != context.originalIndices.end() && existing->second == 0)
        return std::nullopt;
    const auto originalWeight = context.originalWeights.find(word);
    // Same-text promotion must pass the same margin as insertion:
    // hiding the original duplicate must not bypass its protection.
    // A partial duplicate still yields to a complete correction.
    if (existing != context.originalIndices.end() &&
        (originalWeight == context.originalWeights.end() ||
         !outranksOriginal(score, originalWeight->second, context.flipMargin))) return std::nullopt;
    if (context.dropWindow && context.originalTopWeight &&
        score < *context.originalTopWeight - *context.dropWindow) return std::nullopt;
    // Same-spelling guard: a rank-2 candidate may never outrank the
    // rank-1 candidate from its own probe spelling in final ordering.
    double orderScore = score;
    if (secondary && primaryScore)
        orderScore = std::min(orderScore, *primaryScore - sameSpellingOrderGap);
    CorrectionCandidate candidate{spelling, word, "纠错 · " + spelling,
        existing == context.originalIndices.end() ? -1 : existing->second, score, secondary, orderScore};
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
    return score;
}
void Engine::finalizeCorrection(const CorrectionContext& context, int scanLimit) {
    if (corrections_.empty()) return;
    const bool fullPinyin = context.schema == "lince";
    // An explicit apostrophe boundary is a deliberate whole-spelling hint: keep
    // originals[0] first while still allowing corrections from slot 2 onward.
    const bool protectApostropheTop = fullPinyin && context.hasWholeOriginal &&
        context.original.find('\'') != std::string::npos;
    const auto& originals = context.originals;
    const auto& originalWeights = context.originalWeights;
    const auto& protectedOriginals = context.protectedOriginals;
    const auto& activeFlipMargin = context.flipMargin;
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
        const auto insertionLimit = context.hasWholeOriginal ? maxCorrectionsBeforeWholeOriginal : maxCorrections;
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
    correctionInput_ = context.original;
    correctionOptions_ = optionsRevision_.load();
    correctionScanLimit_ = scanLimit;
    clearStroke();
}
void Engine::buildCorrection(const std::string& variants) {
    PrivateLogScope privateLogs(*this);
    clearCorrection();
    correctionDiagnostics_ = {};
    if (variants.empty() || variants.size() > 4096) return;
    CorrectionContext context;
    if (!correctionPrecondition(context)) return;
    const auto probe = openCorrectionProbe(context.schema, context.optionState);
    if (!probe) return;
    CorrectionProbeOwner cleanup{api_, probe, &correctionProbe_};
    if (!prepareCorrectionOriginals(probe, context)) return;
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
    const bool fullPinyin = context.schema == "lince";
    const double activeMaxFullPinyinProbeEditCost =
        (relaxHeader && context.modelActive && fullPinyin &&
         context.original.size() >= contextualRelaxedMinInputLength) ?
        contextualRelaxedFullPinyinProbeEditCost : maxFullPinyinProbeEditCost;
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
        if (!correctionSpelling(variant) || variant == context.original) continue;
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
            std::optional<double> primaryScoreForVariant;
            for (size_t slot = 0; slot * 2 + 1 < variantCandidates.size(); ++slot) {
                const bool secondary = slot > 0;
                const auto& word = variantCandidates[slot * 2];
                const auto& comment = variantCandidates[slot * 2 + 1];
                std::u16string decoded;
                // Do not offer an English/raw-code echo as a Chinese correction.
                if (word.empty() || word.size() > 512 || !utf16(word, decoded) ||
                    !std::all_of(decoded.begin(), decoded.end(), [](char16_t c) { return c >= 0x2e80; })) continue;
                const auto weight = probeWeight(comment, variant.size(), true);
                if (!weight) continue;
                const auto accepted = considerCorrectionCandidate(context, variant, word, *weight,
                    searchCost.value_or(editCount(context.original, variant)), secondary, primaryScoreForVariant);
                if (accepted && !secondary) primaryScoreForVariant = *accepted;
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
    finalizeCorrection(context, variantCandidateLimit);
}
bool Engine::supportsScoredCorrection() {
    owner();
    return started_ && resolveScoredDecode() == ScoredBindingState::Ready;
}
std::array<int64_t, 16> Engine::configureScoredLm(bool enabled, const std::string& path) {
    owner();
    scoredLm_.configure(enabled, path);
    return scoredLmStatsArray(scoredLm_.stats());
}
std::array<int64_t, 16> Engine::scoredLmStats() const {
    owner();
    return scoredLmStatsArray(scoredLm_.stats());
}
Engine::ScoredBindingState Engine::resolveScoredDecode() {
    if (scoredDecode_.state != ScoredBindingState::Unresolved) return scoredDecode_.state;
    ScoredDecodeApi api{};
    if (scoredDecodeResolver_) {
        try {
            api = scoredDecodeResolver_();
        } catch (...) {
            api = {};
        }
    }
    if (!api.abi_version || !api.query || !api.free_result) {
        scoredDecode_.state = ScoredBindingState::Unavailable;
        return scoredDecode_.state;
    }
    uint32_t abiVersion = 0;
    try {
        abiVersion = api.abi_version();
    } catch (...) {
        abiVersion = 0;
    }
    scoredDecode_.api = api;
    scoredDecode_.abiVersion = abiVersion;
    if (abiVersion != LINCE_SCORED_DECODE_ABI_VERSION) {
        scoredDecode_.state = ScoredBindingState::VersionMismatch;
        return scoredDecode_.state;
    }
    scoredDecode_.state = ScoredBindingState::Ready;
    return scoredDecode_.state;
}
void Engine::buildScoredCorrection(const std::string& payload) {
    PrivateLogScope privateLogs(*this);
    clearCorrection();
    correctionDiagnostics_ = {};
    // Pure numeric diagnostics; never carries input or candidate text.
    struct ScoredRun {
        int status = -1, fallback = 0, queried = 0, candidates = 0, accepted = 0;
        int64_t elapsedUs = 0;
        int expansions = 0, grammarActive = -1;
    } run;
    const auto applyRun = [&] {
        correctionDiagnostics_.scoredStatus = run.status;
        correctionDiagnostics_.scoredFallback = run.fallback;
        correctionDiagnostics_.scoredQueried = run.queried;
        correctionDiagnostics_.scoredCandidates = run.candidates;
        correctionDiagnostics_.scoredAccepted = run.accepted;
        correctionDiagnostics_.scoredElapsedUs = run.elapsedUs;
        correctionDiagnostics_.scoredExpansions = run.expansions;
        correctionDiagnostics_.scoredGrammarActive = run.grammarActive;
    };
    auto parsed = parseScoredPayload(payload);
    CorrectionProbeOwner probe;
    const auto fallbackLegacy = [&](int code) {
        run.fallback = code;
        // Drop every partial scored state before re-entering the legacy builder so
        // the presentation can never mix residual scored rows with fallback rows.
        probe.reset();
        if (parsed.hasLegacy) buildCorrection(parsed.legacy);
        else clearCorrection();
        applyRun();
    };
    if (!parsed.valid) {
        fallbackLegacy(parsed.hasLegacy ? ScoredFallbackPayloadInvalid : ScoredFallbackPayloadNoLegacy);
        return;
    }
    CorrectionContext context;
    if (!correctionPrecondition(context)) {
        fallbackLegacy(ScoredFallbackPrecondition);
        return;
    }
    if (context.schema != "lince" || context.original.size() < 3 || context.original.size() > 24 ||
        !std::all_of(context.original.begin(), context.original.end(),
            [](char c) { return c >= 'a' && c <= 'z'; })) {
        fallbackLegacy(ScoredFallbackUnsupportedMode);
        return;
    }
    if (parsed.raw != context.original) {
        fallbackLegacy(ScoredFallbackPayloadInvalid);
        return;
    }
    if (((parsed.flags & LINCE_SCORED_QUERY_MODEL_ACTIVE) != 0) != context.modelActive) {
        fallbackLegacy(ScoredFallbackPayloadInvalid);
        return;
    }
    const auto binding = resolveScoredDecode();
    if (binding != ScoredBindingState::Ready) {
        fallbackLegacy(binding == ScoredBindingState::VersionMismatch ?
            ScoredFallbackAbiMismatch : ScoredFallbackMissingSymbol);
        return;
    }
    const auto probeSession = openCorrectionProbe(context.schema, context.optionState);
    if (!probeSession) {
        fallbackLegacy(ScoredFallbackPrecondition);
        return;
    }
    probe.api = api_;
    probe.id = probeSession;
    probe.active = &correctionProbe_;
    if (!prepareCorrectionOriginals(probeSession, context)) {
        probe.reset();
        clearCorrection();
        run.fallback = ScoredFallbackPrecondition;
        applyRun();
        return;
    }
    std::vector<uint32_t> keyOffsets;
    std::vector<uint8_t> keyChars;
    std::vector<double> keyCosts;
    std::vector<uint32_t> keyFlags;
    keyOffsets.reserve(parsed.keys.size() + 1);
    keyOffsets.push_back(0);
    for (const auto& key : parsed.keys) {
        for (const auto& candidate : key.candidates) {
            keyChars.push_back(static_cast<uint8_t>(candidate.ch));
            keyCosts.push_back(candidate.cost);
            keyFlags.push_back(candidate.flags);
        }
        keyOffsets.push_back(static_cast<uint32_t>(keyChars.size()));
    }
    lince_scored_query_v1 query{};
    query.data_size = static_cast<int32_t>(sizeof(query) - sizeof(int32_t));
    query.abi_version = LINCE_SCORED_DECODE_ABI_VERSION;
    query.flags = parsed.flags;
    query.raw_len = static_cast<uint32_t>(context.original.size());
    query.key_count = static_cast<uint32_t>(parsed.keys.size());
    query.key_candidate_count = static_cast<uint32_t>(keyChars.size());
    query.max_spellings = parsed.maxSpellings;
    query.max_sentences = parsed.maxSentences;
    query.beam_width = parsed.beamWidth;
    query.budget_ms = parsed.budgetMs;
    query.session = static_cast<uintptr_t>(probeSession);
    query.raw = context.original.data();
    query.key_offsets = keyOffsets.data();
    query.key_chars = keyChars.data();
    query.key_costs = keyCosts.data();
    query.key_flags = keyFlags.data();
    query.edit_cost_duplicate = parsed.editDuplicate;
    query.edit_cost_deletion = parsed.editDeletion;
    query.edit_cost_insertion = parsed.editInsertion;
    query.edit_cost_nearby_deletion = parsed.editNearbyDeletion;
    query.edit_cost_transposition = parsed.editTransposition;

    lince_scored_result_v1 result = LINCE_SCORED_RESULT_V1_INIT;
    // Exactly one free_result call for every entered query, paired with the same binding.
    struct ResultGuard {
        void (*free_result)(lince_scored_result_v1*) = nullptr;
        lince_scored_result_v1* value = nullptr;
        void release() {
            if (free_result && value) free_result(value);
            free_result = nullptr;
            value = nullptr;
        }
        ~ResultGuard() { release(); }
    } guard{scoredDecode_.api.free_result, &result};
    int32_t returned = LINCE_SCORED_STATUS_OK;
    bool threw = false;
    const auto queryStart = std::chrono::steady_clock::now();
    try {
        returned = scoredDecode_.api.query(&query, &result);
    } catch (...) {
        threw = true;
    }
    run.elapsedUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - queryStart).count();
    run.queried = 1;
    run.status = threw ? LINCE_SCORED_STATUS_INTERNAL : static_cast<int>(returned);
    run.candidates = static_cast<int>(std::min<uint32_t>(result.candidate_count, 1000000u));
    run.expansions = static_cast<int>(std::min<uint32_t>(result.expansions, 1000000u));
    run.grammarActive = threw ? -1 : static_cast<int>(std::min<uint32_t>(result.grammar_active, 2u));
    if (threw) {
        guard.release();
        fallbackLegacy(ScoredFallbackException);
        return;
    }
    if (returned != result.status) {
        guard.release();
        fallbackLegacy(ScoredFallbackResultInvalid);
        return;
    }
    if (returned != LINCE_SCORED_STATUS_OK) {
        const int code = returned == LINCE_SCORED_STATUS_UNSUPPORTED ? ScoredFallbackUnsupported :
            returned == LINCE_SCORED_STATUS_INVALID_ARGUMENT ? ScoredFallbackInvalidArgument :
            returned == LINCE_SCORED_STATUS_PRIVACY_REQUIRED ? ScoredFallbackPrivacy :
            returned == LINCE_SCORED_STATUS_BUDGET_EXHAUSTED ? ScoredFallbackBudget :
            returned == LINCE_SCORED_STATUS_INTERNAL ? ScoredFallbackInternal :
            ScoredFallbackResultInvalid;
        guard.release();
        fallbackLegacy(code);
        return;
    }
    const int validation = validateScoredResult(query, result);
    if (validation != ScoredFallbackNone) {
        guard.release();
        fallbackLegacy(validation);
        return;
    }
    struct DecodedCandidate {
        std::string spelling, text;
        double totalWeight = 0.0, dictionaryWeight = 0.0, grammarWeight = 0.0, spellingCost = 0.0;
        uint32_t flags = 0;
    };
    std::vector<DecodedCandidate> decoded;
    decoded.reserve(result.candidate_count);
    for (uint32_t index = 0; index < result.candidate_count; ++index) {
        const auto& candidate = result.candidates[index];
        DecodedCandidate item;
        item.spelling.assign(result.strings + candidate.spelling_off, candidate.spelling_len);
        item.text.assign(result.strings + candidate.text_off, candidate.text_len);
        item.totalWeight = candidate.total_weight;
        item.dictionaryWeight = candidate.dictionary_weight;
        item.grammarWeight = candidate.grammar_weight;
        item.spellingCost = candidate.spelling_cost;
        item.flags = candidate.flags;
        decoded.push_back(std::move(item));
    }
    guard.release();
    probe.reset();
    if (decoded.empty()) {
        clearCorrection();
        applyRun();
        return;
    }
    // Optional local neural rerank (U1) over the same decoded candidates. Missing,
    // malformed, over-budget or non-finite results fall back atomically to the
    // legacy total weights; diagnostics stay numeric only.
    std::vector<double> u1Scores(decoded.size(), 0.0);
    bool u1Applied = false;
    if (run.grammarActive == 1 && context.modelActive && scoredLm_.enabled() && scoredLm_.loaded()) {
        auto& lmStats = scoredLm_.mutableStats();
        ++lmStats.queries;
        const auto queryStart = std::chrono::steady_clock::now();
        std::vector<std::string> texts;
        std::vector<size_t> textIndices;
        texts.reserve(decoded.size());
        textIndices.reserve(decoded.size());
        for (size_t index = 0; index < decoded.size(); ++index) {
            const auto found = std::find(texts.begin(), texts.end(), decoded[index].text);
            if (found == texts.end()) {
                texts.push_back(decoded[index].text);
                textIndices.push_back(texts.size() - 1);
            } else {
                textIndices.push_back(static_cast<size_t>(found - texts.begin()));
            }
        }
        std::vector<double> localScores;
        const int scoreCode = scoredLm_.scoreTexts(texts, scoredLmBudgetMs, localScores);
        bool valid = scoreCode == ScoredLmScoreOk && localScores.size() == texts.size();
        if (valid) {
            for (size_t index = 0; index < decoded.size(); ++index)
                u1Scores[index] = localScores[textIndices[index]];
            std::vector<ScoredLmCandidate> lmCandidates;
            lmCandidates.reserve(decoded.size());
            for (const auto& candidate : decoded) {
                ScoredLmCandidate item;
                item.totalWeight = candidate.totalWeight;
                item.dictionaryWeight = candidate.dictionaryWeight;
                item.grammarWeight = candidate.grammarWeight;
                item.spellingCost = candidate.spellingCost;
                lmCandidates.push_back(item);
            }
            std::vector<double> totals;
            valid = unifiedTotals(lmCandidates, u1Scores, totals) && totals.size() == decoded.size();
            if (valid) {
                u1Scores.swap(totals);
                u1Applied = true;
                ++lmStats.applied;
            }
        }
        lmStats.lastQueryUs = std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now() - queryStart).count();
        if (!u1Applied) {
            ++lmStats.fallbacks;
            if (scoreCode == ScoredLmScoreBudget) ++lmStats.budgetFallbacks;
            else ++lmStats.invalidFallbacks;
        }
    }
    // Reuse exactly the legacy competition, dedupe, protection, and finalize rules.
    std::map<std::string, double> primaryScores;
    for (size_t index = 0; index < decoded.size(); ++index) {
        const auto& candidate = decoded[index];
        if (!u1Applied && candidate.spelling == context.original) continue;
        const bool secondary = (candidate.flags & LINCE_SCORED_CAND_SECONDARY) != 0;
        std::optional<double> primaryScore;
        const auto known = primaryScores.find(candidate.spelling);
        if (known != primaryScores.end()) primaryScore = known->second;
        const double weight = u1Applied ? u1Scores[index] : candidate.totalWeight;
        const auto accepted = considerCorrectionCandidate(context, candidate.spelling,
            candidate.text, weight, candidate.spellingCost, secondary, primaryScore);
        if (accepted) {
            ++run.accepted;
            if (!secondary) primaryScores.emplace(candidate.spelling, *accepted);
        }
    }
    finalizeCorrection(context, scoredCorrectionScanLimit);
    applyRun();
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
    if (api_->get_context(session_, &ctx)) {
        wholeComposition = ctx.composition.sel_start == 0 &&
            ctx.composition.sel_end == ctx.composition.length &&
            ctx.composition.cursor_pos == ctx.composition.length && ctx.composition.length > 0;
        inputMatches = text(api_->get_input(session_)) == target.input;
        commitPreview = text(ctx.commit_text_preview);
        api_->free_context(&ctx);
    }
    if (wholeComposition && inputMatches) {
        const auto candidates = rawCandidates(0, scanLimit);
        int targetIdx = -1;
        for (int i = 0; i + 1 < static_cast<int>(candidates.size()); i += 2) {
            if (candidates[i] == target.text) { targetIdx = i / 2; break; }
        }
        // Global menu index: context pages may truncate num_candidates, but select_candidate
        // resolves any index in the scanned menu; trust its return value (and commitPreview at 0).
        verified = targetIdx >= 0 && targetIdx < scanLimit &&
            (targetIdx > 0 || commitPreview == target.text);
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
