/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "engine.h"
#include <algorithm>
#include <chrono>
#include <cstring>
#include <iomanip>
#include <map>
#include <sstream>

namespace direct_rime {
namespace {

std::string boundedText(const char* value, bool& ok) {
    if (!value) return {};
    const size_t length = strnlen(value, correctionCoverageTextLimit + 1);
    if (length > correctionCoverageTextLimit) { ok = false; return {}; }
    return std::string(value, length);
}

std::string encodeField(const std::string& value) {
    static constexpr char hex[] = "0123456789ABCDEF";
    std::string encoded;
    encoded.reserve(value.size());
    for (const unsigned char c : value) {
        switch (c) {
            case '\\': encoded += "\\\\"; break;
            case '\t': encoded += "\\t"; break;
            case '\n': encoded += "\\n"; break;
            case '\r': encoded += "\\r"; break;
            default:
                if (c < 0x20 || c == 0x7f) {
                    encoded += "\\x";
                    encoded.push_back(hex[c >> 4]);
                    encoded.push_back(hex[c & 0x0f]);
                } else {
                    encoded.push_back(static_cast<char>(c));
                }
        }
    }
    return encoded;
}

std::string weightText(double value) {
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << std::setprecision(17) << value;
    return out.str();
}

}  // namespace

size_t correctionUtf8Codepoints(const std::string& value) {
    size_t count = 0;
    for (unsigned char byte : value) {
        if ((byte & 0xc0) != 0x80) ++count;
    }
    return count;
}
// UTF-16 code units through the strict converter: supplementary-plane characters
// occupy two units, as Java's String length does.
size_t correctionUtf16Units(const std::string& value) {
    std::u16string decoded;
    if (utf16(value, decoded)) return decoded.size();
    return 0;
}

std::vector<std::string> Engine::auditCorrectionCoverage(
    int64_t generation, int64_t revision, int timeoutMs) {
    owner();
    PrivateLogScope privateLogs(*this);
    using Clock = std::chrono::steady_clock;
    const auto started = Clock::now();
    timeoutMs = std::clamp(timeoutMs, 0, 5000);
    const auto deadline = started + std::chrono::milliseconds(timeoutMs);
    const auto expired = [&] { return Clock::now() >= deadline; };

    std::map<std::string, std::string> headers;
    auto header = [&](const std::string& key, const std::string& value) { headers[key] = value; };
    header("realRows", "0");
    header("realScanned", "0");
    header("realTruncated", "0");
    header("probeScanned", "0");
    header("probeTruncated", "0");
    header("probeTimedOut", "0");
    header("oracleScanned", "0");
    header("oracleTruncated", "0");
    header("oracleTimedOut", "0");
    header("probeOptionParity", "0");
    header("oracleOptionParity", "0");
    header("probeCorrespondence", "unavailable");
    header("oracleCorrespondence", "unavailable");
    header("realOptionsPrivate", "0");
    header("realOptionsNoLearning", "0");
    header("realOptionsAscii", "0");
    header("probePrivate", "0");
    header("probeNoLearning", "0");
    header("oraclePrivate", "0");
    header("oracleNoLearning", "0");
    header("oracleFilterOff", "0");
    header("realVsProbeMenuDiff", "unavailable");
    header("realVsOracleMenuDiff", "unavailable");
    header("sessionUnchanged", "1");
    // Structural invariant, not an observation: the real session is only read via
    // get_current_schema/get_input/get_caret_pos/get_context/get_option and
    // candidate_list_*; no commit, select, input, option or key API is called on it.
    // The observed half is sessionUnchanged (state equality before and after).
    header("commitConserved", "1");
    header("commitConservedBasis", "structural-read-only");
    header("timeoutMs", std::to_string(timeoutMs));
    header("generation", std::to_string(generation));
    header("revision", std::to_string(revision));

    struct Row {
        int realIndex = -1;
        CoverageKind kind = CoverageKind::AvailableUnknown;
        std::string realText, realComment;
        int probeIndex = -1;
        int metadataStart = -1, metadataEnd = -1;
        std::string probeStart, probeEnd, probeWeight, probeComment;
        std::string oracleStatus = "not-run", oracleCommit, oracleRemaining;
        std::string reason;
    };
    std::vector<Row> rows;

    auto emit = [&]() {
        std::vector<std::string> lines;
        lines.reserve(1 + headers.size() + rows.size());
        lines.emplace_back("COV1");
        for (const auto& entry : headers)
            lines.push_back(entry.first + "=" + encodeField(entry.second));
        for (const auto& row : rows) {
            std::string line = "R\t" + std::to_string(row.realIndex) + "\t" +
                coverageKindName(row.kind) + "\t" + encodeField(row.realText) + "\t" +
                encodeField(row.realComment) + "\t" + std::to_string(row.probeIndex) + "\t" +
                row.probeStart + "\t" + row.probeEnd + "\t" + row.probeWeight + "\t" +
                encodeField(row.probeComment) + "\t" + row.oracleStatus + "\t" +
                encodeField(row.oracleCommit) + "\t" + encodeField(row.oracleRemaining) + "\t" +
                encodeField(row.reason);
            lines.push_back(std::move(line));
        }
        return lines;
    };
    auto finish = [&](const std::string& status, const std::string& reason) {
        header("status", status);
        header("reason", reason);
        header("realRows", std::to_string(rows.size()));
        return emit();
    };

    // Diagnostic gate: an ordinary call without the explicit test/diagnostic enable
    // is refused before any session, input or revision is touched.
    if (!coverageAuditEnabled_.load()) {
        header("status", "unavailable");
        header("reason", "diagnostic-disabled");
        header("realRows", "0");
        return emit();
    }

    // The diagnostic must never observe a stale editor. It also needs no new
    // editor generation, no input epoch, and no key dispatch.
    if (generation != generation_ || revision != revision_ || gate(generation) != Ready || !session_) {
        header("sessionUnchanged", "0");
        return finish("stale", "editor-stale");
    }
    if (!RIME_API_AVAILABLE(api_, set_input) || !RIME_API_AVAILABLE(api_, get_input) ||
        !RIME_API_AVAILABLE(api_, get_caret_pos) || !RIME_API_AVAILABLE(api_, get_current_schema) ||
        !RIME_API_AVAILABLE(api_, get_context) || !RIME_API_AVAILABLE(api_, free_context) ||
        !RIME_API_AVAILABLE(api_, get_option) || !RIME_API_AVAILABLE(api_, set_option) ||
        !RIME_API_AVAILABLE(api_, create_session) || !RIME_API_AVAILABLE(api_, destroy_session) ||
        !RIME_API_AVAILABLE(api_, select_schema) || !RIME_API_AVAILABLE(api_, candidate_list_from_index) ||
        !RIME_API_AVAILABLE(api_, candidate_list_next) || !RIME_API_AVAILABLE(api_, candidate_list_end) ||
        !RIME_API_AVAILABLE(api_, select_candidate) || !RIME_API_AVAILABLE(api_, get_commit) ||
        !RIME_API_AVAILABLE(api_, free_commit) || !RIME_API_AVAILABLE(api_, clear_composition) ||
        !RIME_API_AVAILABLE(api_, highlight_candidate) ||
        !RIME_API_AVAILABLE(api_, get_candidate_preview) ||
        !RIME_API_AVAILABLE(api_, free_candidate_preview)) {
        return finish("unavailable", "missing-api");
    }

    struct RealState {
        std::string input, schema, preedit, preview, selectKeys;
        std::vector<std::pair<std::string, std::string>> candidates;
        size_t caret = 0;
        int compositionLength = 0, cursorPos = 0, selStart = 0, selEnd = 0;
        int pageSize = 0, pageNo = 0, highlighted = 0, numCandidates = 0;
        bool lastPage = false;
        bool operator==(const RealState& other) const {
            return input == other.input && schema == other.schema && preedit == other.preedit &&
                preview == other.preview && selectKeys == other.selectKeys &&
                candidates == other.candidates && caret == other.caret &&
                compositionLength == other.compositionLength && cursorPos == other.cursorPos &&
                selStart == other.selStart && selEnd == other.selEnd &&
                pageSize == other.pageSize && pageNo == other.pageNo &&
                highlighted == other.highlighted && numCandidates == other.numCandidates &&
                lastPage == other.lastPage;
        }
    };
    auto captureRealState = [&](RealState& state) {
        state = {};
        char schema[1024]{};
        if (!api_->get_current_schema(session_, schema, sizeof(schema))) return false;
        const char* input = api_->get_input(session_);
        if (!input) return false;
        state.input = input;
        state.schema = schema;
        state.caret = api_->get_caret_pos(session_);
        RimeContext context{}; RIME_STRUCT_INIT(RimeContext, context);
        if (!api_->get_context(session_, &context)) return false;
        bool ok = true;
        state.preedit = boundedText(context.composition.preedit, ok);
        state.preview = boundedText(context.commit_text_preview, ok);
        state.selectKeys = boundedText(context.menu.select_keys, ok);
        state.compositionLength = context.composition.length;
        state.cursorPos = context.composition.cursor_pos;
        state.selStart = context.composition.sel_start;
        state.selEnd = context.composition.sel_end;
        state.pageSize = context.menu.page_size;
        state.pageNo = context.menu.page_no;
        state.highlighted = context.menu.highlighted_candidate_index;
        state.numCandidates = context.menu.num_candidates;
        state.lastPage = context.menu.is_last_page != 0;
        if (state.numCandidates < 0 || state.numCandidates > correctionCoverageScanLimit ||
            (state.numCandidates > 0 && !context.menu.candidates)) {
            ok = false;
        } else {
            state.candidates.reserve(static_cast<size_t>(state.numCandidates));
            for (int i = 0; ok && i < state.numCandidates; ++i) {
                const auto& candidate = context.menu.candidates[i];
                auto word = boundedText(candidate.text, ok);
                auto comment = boundedText(candidate.comment, ok);
                if (ok) state.candidates.emplace_back(std::move(word), std::move(comment));
            }
        }
        api_->free_context(&context);
        return ok;
    };
    const auto optionsRevisionBefore = optionsRevision_.load();
    const bool realPrivate = api_->get_option(session_, "private_mode");
    const bool realNoLearning = api_->get_option(session_, "_no_learning");
    const bool realAscii = api_->get_option(session_, "ascii_mode");
    header("realOptionsPrivate", realPrivate ? "1" : "0");
    header("realOptionsNoLearning", realNoLearning ? "1" : "0");
    header("realOptionsAscii", realAscii ? "1" : "0");
    RealState before;
    if (!captureRealState(before)) return finish("invalid-menu", "real-context-unreadable");
    // Identity and rejection fields are emitted before any refusal so the raw audit
    // stream shows why a case was refused; LC1 start/end remain raw-input byte spans.
    header("schema", before.schema);
    header("input", before.input);
    header("inputBytes", std::to_string(before.input.size()));
    header("inputCodepoints", std::to_string(correctionUtf8Codepoints(before.input)));
    header("inputUtf16Units", std::to_string(correctionUtf16Units(before.input)));
    header("caretBytes", std::to_string(before.caret));
    header("compositionLength", std::to_string(before.compositionLength));
    header("compositionCursorPos", std::to_string(before.cursorPos));
    header("compositionSelStart", std::to_string(before.selStart));
    header("compositionSelEnd", std::to_string(before.selEnd));
    header("pageNo", std::to_string(before.pageNo));
    header("highlighted", std::to_string(before.highlighted));
    header("realNumCandidates", std::to_string(before.numCandidates));
    if (!correctionSchemaSupported(before.schema)) return finish("unsupported", "schema");
    // caret_pos is a raw-input byte offset, but RimeComposition spans the preedit:
    // its length is the preedit byte span ("ni hao" is 6), not raw input ("nihao" is 5).
    // Audit eligibility compares selection/caret against the composition span itself.
    // Preserve the production correction input budget (engine-correction.cpp:24 bytes).
    if (before.input.size() > 24) return finish("unsupported", "input-too-long");
    if (!correctionSpelling(before.input) ||
        before.caret != before.input.size() || before.compositionLength <= 0 ||
        before.selStart != 0 || before.selEnd != before.compositionLength ||
        before.cursorPos != before.compositionLength ||
        before.pageNo != 0 || before.highlighted > 0) {
        return finish("unsupported", "composition");
    }
    if (realAscii) return finish("unsupported", "ascii-mode");

    struct ScanResult {
        std::vector<CoverageCandidate> candidates;
        bool truncated = false, timedOut = false, error = false;
    };
    auto scanMenu = [&](RimeSessionId id, int limit) {
        ScanResult scan;
        RimeCandidateListIterator iterator{};
        if (!api_->candidate_list_from_index(id, &iterator, 0)) return scan;
        bool canEnd = true;
        struct IteratorGuard {
            RimeApi* api;
            RimeCandidateListIterator* iterator;
            bool* canEnd;
            ~IteratorGuard() { if (*canEnd) api->candidate_list_end(iterator); }
        } guard{api_, &iterator, &canEnd};
        if (expired()) { scan.timedOut = true; return scan; }
        int expected = 0;
        while (true) {
            if (expired()) { scan.timedOut = true; break; }
            canEnd = false;
            const bool hasCandidate = api_->candidate_list_next(&iterator);
            canEnd = true;
            if (!hasCandidate) break;
            if (scan.candidates.size() >= static_cast<size_t>(limit)) {
                scan.truncated = true;
                break;
            }
            if (iterator.index != expected++) { scan.error = true; break; }
            bool ok = true;
            auto word = boundedText(iterator.candidate.text, ok);
            auto comment = boundedText(iterator.candidate.comment, ok);
            if (!ok) { scan.error = true; break; }
            scan.candidates.push_back({iterator.index, std::move(word), std::move(comment)});
        }
        return scan;
    };
    auto markRows = [&](CoverageKind kind, const std::string& reason) {
        for (auto& row : rows) {
            row.kind = kind;
            row.probeIndex = -1;
            row.probeStart.clear(); row.probeEnd.clear(); row.probeWeight.clear();
            row.probeComment.clear();
            row.reason = reason;
        }
    };

    const auto realScan = scanMenu(session_, correctionCoverageRealLimit);
    header("realScanned", std::to_string(realScan.candidates.size()));
    header("realTruncated", realScan.truncated ? "1" : "0");
    if (realScan.error) return finish("invalid-menu", "real-menu-invalid");
    if (realScan.timedOut) return finish("timeout", "real-scan-timeout");
    rows.reserve(realScan.candidates.size());
    for (const auto& candidate : realScan.candidates) {
        Row row;
        row.realIndex = candidate.index;
        row.realText = candidate.text;
        row.realComment = candidate.comment;
        rows.push_back(std::move(row));
    }
    header("realRows", std::to_string(rows.size()));

    RealState after;
    if (optionsRevision_.load() != optionsRevisionBefore || !captureRealState(after) || !(after == before)) {
        header("sessionUnchanged", "0");
        markRows(CoverageKind::Stale, "session-changed");
        return finish("stale", "real-session-changed");
    }

    const auto optionState = options();
    if (generation_ != generation || revision_ != revision ||
        optionsRevision_.load() != optionsRevisionBefore) {
        header("sessionUnchanged", "0");
        markRows(CoverageKind::Stale, "session-changed");
        return finish("stale", "real-session-changed");
    }
    auto optionValue = [&](const std::string& name, bool correctionProbe) {
        if (name == "ascii_mode") return false;
        if (name == "private_mode" || name == "_no_learning") return true;
        if (name == "_lince_correction_probe") return correctionProbe;
        for (size_t i = 0; i + 3 < optionState.size(); i += 4)
            if (optionState[i] == name) return optionState[i + 2] == "1";
        return static_cast<bool>(api_->get_option(session_, name.c_str()));
    };
    auto preparePrivateSession = [&](RimeSessionId id, const std::string& schema,
                                     bool correctionProbe, bool& optionParity) {
        // Privacy flags go on before schema selection so it cannot learn;
        // schema activation may reset options, so apply the captured state after it.
        api_->set_option(id, "private_mode", true);
        api_->set_option(id, "_no_learning", true);
        const bool schemaReady = api_->select_schema(id, schema.c_str());
        for (size_t i = 0; i + 3 < optionState.size(); i += 4) {
            const auto& name = optionState[i];
            if (name == "private_mode" || name == "_no_learning" || name == "ascii_mode" ||
                name == "_lince_correction_probe") continue;
            api_->set_option(id, name.c_str(), optionState[i + 2] == "1");
        }
        api_->set_option(id, "private_mode", true);
        api_->set_option(id, "_no_learning", true);
        api_->set_option(id, "ascii_mode", false);
        api_->set_option(id, "_lince_correction_probe", correctionProbe);
        bool parity = schemaReady;
        for (size_t i = 0; i + 3 < optionState.size(); i += 4) {
            const auto& name = optionState[i];
            if (static_cast<bool>(api_->get_option(id, name.c_str())) !=
                optionValue(name, correctionProbe)) parity = false;
        }
        for (const char* name : {"ascii_mode", "private_mode", "_no_learning",
                                 "_lince_correction_probe"}) {
            if (static_cast<bool>(api_->get_option(id, name)) != optionValue(name, correctionProbe))
                parity = false;
        }
        optionParity = parity;
        return schemaReady;
    };
    struct SessionGuard {
        RimeApi* api;
        RimeSessionId id;
        std::atomic<RimeSessionId>* active;
        ~SessionGuard() {
            if (id) api->destroy_session(id);
            if (active) active->store(0);
        }
    };

    // Isolated private probe with the LC1 metadata filter enabled.
    ScanResult probeScan;
    bool probeError = false, probeTimedOut = false, probePrivate = false, probeNoLearning = false;
    bool probeFilter = false, probeAscii = false, probeParity = false;
    bool probeOptionsProven = false, probePrefixAligned = false;
    if (const auto probe = api_->create_session()) {
        correctionProbe_.store(probe);
        SessionGuard cleanup{api_, probe, &correctionProbe_};
        const bool schemaReady = preparePrivateSession(probe, before.schema, true, probeParity);
        probePrivate = api_->get_option(probe, "private_mode");
        probeNoLearning = api_->get_option(probe, "_no_learning");
        probeAscii = api_->get_option(probe, "ascii_mode");
        probeFilter = api_->get_option(probe, "_lince_correction_probe");
        if (!schemaReady || !api_->set_input(probe, before.input.c_str()) ||
            std::string(api_->get_input(probe) ? api_->get_input(probe) : "") != before.input) {
            probeError = true;
        } else if (expired()) {
            probeTimedOut = true;
        } else {
            probeScan = scanMenu(probe, correctionCoverageScanLimit);
            probeError = probeScan.error;
            probeTimedOut = probeScan.timedOut;
        }
    } else {
        probeError = true;
    }
    header("probeScanned", std::to_string(probeScan.candidates.size()));
    header("probeTruncated", probeScan.truncated ? "1" : "0");
    header("probeTimedOut", probeTimedOut ? "1" : "0");
    header("probePrivate", probePrivate ? "1" : "0");
    header("probeNoLearning", probeNoLearning ? "1" : "0");
    probeOptionsProven = probeParity && probePrivate && probeNoLearning && !probeAscii && probeFilter;
    header("probeOptionParity", probeOptionsProven ? "1" : "0");
    if (!probeError && !probeTimedOut) {
        probePrefixAligned = coveragePrefixAligned(realScan.candidates, probeScan.candidates);
        // A completed probe menu shorter than the real scan is a real difference;
        // longer probe scans only reflect the real 32-row window (truncation flags).
        const bool probeShort = !probeScan.truncated &&
            probeScan.candidates.size() < realScan.candidates.size();
        header("realVsProbeMenuDiff", (!probePrefixAligned || probeShort) ? "1" : "0");
        header("probeCorrespondence",
            (probeOptionsProven && probePrefixAligned) ? "1" : "0");
    }

    if (optionsRevision_.load() != optionsRevisionBefore || !captureRealState(after) || !(after == before) ||
        generation_ != generation || revision_ != revision) {
        header("sessionUnchanged", "0");
        markRows(CoverageKind::Stale, "session-changed");
        return finish("stale", "real-session-changed");
    }
    if (probeError) {
        markRows(CoverageKind::AvailableUnknown, "probe-error");
        return finish("probe-error", "probe-error");
    }
    if (probeTimedOut) {
        markRows(CoverageKind::Timeout, "probe-timeout");
        return finish("timeout", "probe-timeout");
    }

    // Map each real candidate by positional correspondence with the private probe.
    // The probe's own native index is recorded separately; a unique equal text
    // elsewhere is never substituted for an aligned position.
    std::map<int, const CoverageCandidate*> probeByIndex;
    for (const auto& candidate : probeScan.candidates) probeByIndex.emplace(candidate.index, &candidate);
    for (auto& row : rows) {
        const auto classification = classifyCoverage(static_cast<size_t>(row.realIndex),
            realScan.candidates, probeScan.candidates, before.input.size(),
            probeScan.truncated, probeOptionsProven, probePrefixAligned);
        row.kind = classification.kind;
        row.reason = classification.reason;
        if (classification.probeIndex >= 0) {
            row.probeIndex = classification.probeIndex;
            const auto found = probeByIndex.find(classification.probeIndex);
            if (found != probeByIndex.end()) row.probeComment = found->second->comment;
            if (classification.metadata.state == CoverageMetadata::State::Valid) {
                row.metadataStart = classification.metadata.start;
                row.metadataEnd = classification.metadata.end;
                row.probeStart = std::to_string(classification.metadata.start);
                row.probeEnd = std::to_string(classification.metadata.end);
                row.probeWeight = weightText(classification.metadata.weight);
            }
        }
    }

    // Independent oracle: no LC1 filter and no metadata parsing. It replays the
    // same raw input in a throwaway private session, verifies candidate identity
    // at the real native index (aligned menus + exact text), selects only in
    // that session, and cross-checks commit/remaining input against the native
    // candidate-preview span. The audited real session is never selected in.
    bool oracleRan = false, oracleTimedOut = false, oracleBroken = false;
    bool oraclePrivate = false, oracleNoLearning = false, oracleFilter = false, oracleAscii = false;
    bool oracleParity = false, oraclePrefixAligned = false;
    ScanResult oracleScan;
    struct OracleResult {
        std::string status = "not-run", commit, remaining;
    };
    std::vector<OracleResult> oracleResults(rows.size());

    if (!rows.empty()) {
        const auto oracle = api_->create_session();
        if (!oracle) {
            oracleBroken = true;
        } else {
            correctionProbe_.store(oracle);
            SessionGuard cleanup{api_, oracle, &correctionProbe_};
            const bool schemaReady = preparePrivateSession(oracle, before.schema, false, oracleParity);
            oraclePrivate = api_->get_option(oracle, "private_mode");
            oracleNoLearning = api_->get_option(oracle, "_no_learning");
            oracleAscii = api_->get_option(oracle, "ascii_mode");
            oracleFilter = api_->get_option(oracle, "_lince_correction_probe");
            if (!schemaReady || !api_->set_input(oracle, before.input.c_str()) ||
                std::string(api_->get_input(oracle) ? api_->get_input(oracle) : "") != before.input) {
                oracleBroken = true;
            } else if (expired()) {
                oracleTimedOut = true;
            } else {
                oracleRan = true;
                oracleScan = scanMenu(oracle, correctionCoverageScanLimit);
                if (oracleScan.error) oracleBroken = true;
                oracleTimedOut = oracleScan.timedOut;
            }
            const bool oracleOptionsProven =
                oracleParity && oraclePrivate && oracleNoLearning && !oracleAscii && !oracleFilter;
            if (oracleRan && !oracleBroken && !oracleTimedOut) {
                oraclePrefixAligned = coveragePrefixAligned(realScan.candidates, oracleScan.candidates);
                const bool oracleShort = !oracleScan.truncated &&
                    oracleScan.candidates.size() < realScan.candidates.size();
                header("realVsOracleMenuDiff", (!oraclePrefixAligned || oracleShort) ? "1" : "0");
                header("oracleCorrespondence",
                    (oracleOptionsProven && oraclePrefixAligned) ? "1" : "0");
                const auto resetOracle = [&]() -> bool {
                    // A partial selection leaves composition state that set_input
                    // alone does not restore; clear and consume any pending commit.
                    api_->clear_composition(oracle);
                    RimeCommit discarded{}; RIME_STRUCT_INIT(RimeCommit, discarded);
                    if (api_->get_commit(oracle, &discarded)) api_->free_commit(&discarded);
                    if (!api_->set_input(oracle, before.input.c_str())) return false;
                    const char* restored = api_->get_input(oracle);
                    return restored && std::string(restored) == before.input;
                };
                for (size_t rowIndex = 0; rowIndex < rows.size(); ++rowIndex) {
                    auto& row = rows[rowIndex];
                    auto& result = oracleResults[rowIndex];
                    if (expired()) {
                        oracleTimedOut = true;
                        result.status = "timeout";
                        break;
                    }
                    if (oracleScan.truncated) {
                        // The truncated oracle menu cannot prove uniqueness or absence.
                        result.status = "unknown-truncated";
                        continue;
                    }
                    if (!oracleOptionsProven) {
                        result.status = "oracle-options";
                        continue;
                    }
                    if (!oraclePrefixAligned) {
                        result.status = "oracle-correspondence";
                        continue;
                    }
                    if (row.realIndex < 0 ||
                        static_cast<size_t>(row.realIndex) >= oracleScan.candidates.size()) {
                        result.status = "missing-oracle";
                        continue;
                    }
                    const auto& target = oracleScan.candidates[static_cast<size_t>(row.realIndex)];
                    if (target.index != row.realIndex || target.text != row.realText) {
                        result.status = "oracle-candidate-changed";
                        continue;
                    }
                    const auto matchesOracle = static_cast<size_t>(std::count_if(
                        oracleScan.candidates.begin(), oracleScan.candidates.end(),
                        [&](const CoverageCandidate& item) { return item.text == row.realText; }));
                    if (row.kind == CoverageKind::Duplicate || matchesOracle > 1) {
                        result.status = "ambiguous-oracle";
                        continue;
                    }
                    if (!resetOracle()) {
                        result.status = "oracle-error";
                        oracleBroken = true;
                        break;
                    }
                    // Verify the native candidate at the same index still matches.
                    {
                        RimeCandidateListIterator iterator{};
                        bool canEnd = api_->candidate_list_from_index(
                            oracle, &iterator, static_cast<size_t>(target.index));
                        bool matched = false;
                        if (canEnd) {
                            struct IteratorGuard {
                                RimeApi* api;
                                RimeCandidateListIterator* iterator;
                                bool* canEnd;
                                ~IteratorGuard() { if (*canEnd) api->candidate_list_end(iterator); }
                            } guard{api_, &iterator, &canEnd};
                            if (api_->candidate_list_next(&iterator) && iterator.index == target.index) {
                                bool ok = true;
                                matched = boundedText(iterator.candidate.text, ok) == target.text &&
                                    boundedText(iterator.candidate.comment, ok) == target.comment && ok;
                            }
                        }
                        if (!matched) {
                            result.status = "oracle-candidate-changed";
                            continue;
                        }
                    }
                    // Highlight the target so the native preview reports the raw
                    // suffix left after this candidate's end() span.
                    api_->highlight_candidate(oracle, static_cast<size_t>(target.index));
                    RimeCandidatePreview preview{}; RIME_STRUCT_INIT(RimeCandidatePreview, preview);
                    if (!api_->get_candidate_preview(oracle, &preview)) {
                        result.status = "oracle-error";
                        continue;
                    }
                    bool previewOk = true;
                    const auto previewSelected = boundedText(preview.selected_text, previewOk);
                    const auto previewAfter = boundedText(preview.text_after_selection, previewOk);
                    api_->free_candidate_preview(&preview);
                    if (!previewOk) {
                        result.status = "oracle-error";
                        continue;
                    }
                    if (previewSelected != row.realText) {
                        result.status = "oracle-candidate-changed";
                        continue;
                    }
                    const bool suffixMatches = previewAfter.size() <= before.input.size() &&
                        before.input.compare(before.input.size() - previewAfter.size(),
                            previewAfter.size(), previewAfter) == 0;
                    const size_t expectedEnd = before.input.size() - previewAfter.size();
                    const bool metadataSpanMatches = row.metadataEnd < 0 ||
                        (suffixMatches && row.metadataStart == 0 &&
                         static_cast<size_t>(row.metadataEnd) == expectedEnd);
                    if (!api_->select_candidate(oracle, static_cast<size_t>(target.index))) {
                        result.status = "oracle-select-failed";
                        continue;
                    }
                    RimeCommit commitStruct{}; RIME_STRUCT_INIT(RimeCommit, commitStruct);
                    bool commitOk = true, hasCommit = false;
                    if (api_->get_commit(oracle, &commitStruct)) {
                        hasCommit = true;
                        if (commitStruct.text) result.commit = boundedText(commitStruct.text, commitOk);
                        api_->free_commit(&commitStruct);
                    }
                    if (!commitOk) {
                        result.status = "oracle-error";
                        continue;
                    }
                    const char* inputNow = api_->get_input(oracle);
                    const std::string remainingInput = inputNow ? inputNow : "";
                    if (previewAfter.empty()) {
                        if (hasCommit && result.commit == row.realText &&
                            remainingInput.empty() && metadataSpanMatches) {
                            result.status = "verified-complete";
                            result.remaining.clear();
                        } else {
                            result.status = "verified-mismatch";
                            result.remaining = remainingInput;
                        }
                    } else {
                        RimeContext afterContext{}; RIME_STRUCT_INIT(RimeContext, afterContext);
                        bool composing = false;
                        if (api_->get_context(oracle, &afterContext)) {
                            composing = afterContext.composition.length > 0;
                            api_->free_context(&afterContext);
                        }
                        if (!hasCommit && remainingInput == before.input && composing &&
                            suffixMatches && metadataSpanMatches) {
                            result.status = "verified-partial";
                            result.remaining = previewAfter;
                        } else {
                            result.status = "verified-mismatch";
                            result.remaining = previewAfter;
                        }
                    }
                }
            }
            for (auto& result : oracleResults) {
                if (result.status != "not-run") continue;
                if (oracleBroken) result.status = "oracle-error";
                else if (oracleTimedOut) result.status = "timeout";
                else if (!oracleRan) result.status = "unavailable";
                else if (oracleScan.truncated) result.status = "unknown-truncated";
                else result.status = "unavailable";
            }
        }
        if (oracleBroken) {
            for (auto& result : oracleResults) if (result.status == "not-run") result.status = "oracle-error";
        }
        for (size_t rowIndex = 0; rowIndex < rows.size(); ++rowIndex) {
            rows[rowIndex].oracleStatus = oracleResults[rowIndex].status;
            rows[rowIndex].oracleCommit = oracleResults[rowIndex].commit;
            rows[rowIndex].oracleRemaining = oracleResults[rowIndex].remaining;
        }
    }
    header("oracleScanned", std::to_string(oracleScan.candidates.size()));
    header("oracleTruncated", oracleScan.truncated ? "1" : "0");
    header("oracleTimedOut", oracleTimedOut ? "1" : "0");
    header("oraclePrivate", oraclePrivate ? "1" : "0");
    header("oracleNoLearning", oracleNoLearning ? "1" : "0");
    header("oracleFilterOff", !oracleFilter ? "1" : "0");
    header("oracleOptionParity",
        oracleParity && oraclePrivate && oracleNoLearning && !oracleAscii && !oracleFilter ? "1" : "0");

    if (optionsRevision_.load() != optionsRevisionBefore || !captureRealState(after) || !(after == before) ||
        generation_ != generation || revision_ != revision) {
        header("sessionUnchanged", "0");
        for (auto& row : rows) {
            row.kind = CoverageKind::Stale;
            row.reason = "session-changed";
            row.oracleStatus = "stale";
        }
        return finish("stale", "real-session-changed");
    }
    if (oracleTimedOut || oracleBroken) return finish("timeout", oracleBroken ? "oracle-error" : "oracle-timeout");
    header("status", "ok");
    header("reason", "ok");
    header("realRows", std::to_string(rows.size()));
    return emit();
}

void Engine::setCoverageAuditEnabled(bool enabled) {
    owner();
    coverageAuditEnabled_.store(enabled);
}

}  // namespace direct_rime
