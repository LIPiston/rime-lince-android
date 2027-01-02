#pragma once
#include <rime_api.h>
#include "stroke-filter.h"
#include "correction-audit.h"
#include "scored-decode.h"
#include "scored-lm.h"
#include <atomic>
#include <array>
#include <cstdint>
#include <optional>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

namespace direct_rime {
// No Android/Fcitx dependencies: exercise the safety contract against a fake RimeApi.
enum Gate { Ready = 0, Maintenance = 1, NoSession = 2, Stale = 3, DeployFailed = 4 };
struct Snapshot {
    int64_t generation = 0, revision = 0, optionsRevision = 0, tabsRevision = 0;
    // -1: absent; otherwise (pre-operation UTF-16 code units << 1) | starts-with-slash.
    int64_t inputStatistics = -1;
    bool handled = true, ascii = false, lastPage = true;
    Gate gate = NoSession;
    int cursor = 0, page = 0, highlighted = -1;
    std::string commit, preedit, schema, schemaName, preview;
    std::vector<std::string> candidates, comments, tabs, labels;
    std::string strokeSequence;
    bool strokeAvailable = false, strokeTruncated = false;
    int64_t strokeEpoch = 0;
    // Permission for the Android host-context scorer. This is derived from the live
    // native session, never from an Android editor flag alone.
    bool hostContextAllowed = false;
    int64_t hostContextPolicyRevision = 0;
    bool canReusePresentation(const Snapshot& previous) const;
    bool canCachePresentation() const;
};
struct Tab {
    std::string label;
    size_t span;
    bool operator==(const Tab& other) const { return label == other.label && span == other.span; }
};
struct RawInput { std::string text; int caret; };

struct EngineLog {
#ifdef DIRECT_RIME_HAS_LOG_HANDLER
    decltype(&RimeSetLogHandler) setHandler = nullptr;
    void (*write)(RimeLogLevel, const char*) = nullptr;
#endif
};

class Engine {
public:
    explicit Engine(RimeApi* api, EngineLog log = {}, ScoredDecodeResolver scoredDecode = nullptr);
    // minLogLevel is librime's min_log_level (0=INFO, 2=ERROR). The logger is process-wide,
    // so only the first start after a process launch can change it.
    void start(const std::string& shared, const std::string& user,
               const std::string& version = "development", bool fullCheck = false,
               int minLogLevel = 2);
    void stop();
    Snapshot begin(int64_t generation, const std::string& program, bool noLearning = false,
                   bool reuseAcrossApps = false, bool resetAscii = false);
    Snapshot end(int64_t generation);
    // Owner-scoped settings inspection never consumes an editor generation.
    Snapshot beginSettings();
    void endSettings();
    Snapshot key(int64_t generation, int sym, int mask, bool release, bool statistics = false);
    // Candidate/tab indices belong to a particular snapshot, never a later composition.
    Snapshot action(int64_t generation, int64_t revision, int action, int index,
                    const std::string& value, bool statistics = false);
    // Independent private scored-decode entry (no action code 21). Falls back atomically
    // to the legacy buildCorrection path on any non-OK result or contract failure.
    Snapshot scoredCorrection(int64_t generation, int64_t revision, const std::string& payload);
    std::optional<RawInput> rawInput(int64_t generation, int64_t revision);
    // Opt-in observation before a candidate commit; returns raw, chosen, correction,
    // absolute index and the current correction context.
    std::vector<std::string> candidateUsage(int64_t generation, int64_t revision, int index, bool pageLocal);
    // Opt-in observation before Enter commits the raw spelling.
    std::vector<std::string> candidateUsageEnter(int64_t generation, int64_t revision, int mask);
    std::vector<std::string> candidateUsageKey(int64_t generation, int64_t revision, int sym, int mask);
    bool deploy();
    // True only when the live schema enables translator/contextual_suggestions and its
    // grammar/language <lang>.gram exists in the user or shared data directory.
    bool contextualModelActive(const std::string& schema);
    // Owner-only capability read for the selected engine; no session or decode query.
    bool supportsScoredCorrection();
    // Owner-only Debug neural reranker configuration. Loads or releases the app-private
    // weight blob; returns the numeric stats array (see ScoredLmStats).
    std::array<int64_t, 16> configureScoredLm(bool enabled, const std::string& path);
    std::array<int64_t, 16> scoredLmStats() const;
    // True when the last forced deployment reported failures but left a usable workspace.
    bool deploymentDegraded() const;
    // Strict result for committing a bundled resource transaction; does not create a session.
    bool deploymentSucceeded() const;
    std::string uvvStatistics();
    std::vector<std::string> schemas();
    std::vector<std::string> schemaEntries();
    std::vector<std::string> options();
    std::vector<std::string> prewarmAssets();
    // Wanxiang super_sequence returns four slots/defaults: up, down, reset, pin.
    // EVO returns ["evo-editor-bindings-v1", rawKey, rawAction, ...] in iterator order,
    // including noop/unknown actions and unreadable actions as empty strings. No bindings
    // returns empty. The frontend resolves keys/collisions and selects candidate actions.
    std::vector<std::string> sequenceKeys(bool evo);
    std::string schemaSelection();
    // Schema activated for a new session; falls back to the first enabled schema when no
    // input session exists yet (for example, while the settings page is open).
    std::string currentSchema();
    // Selected option followed by enabled options in the deployed schema. Identity is supplied
    // by the authorized engine slot; arbitrary option round-trips are not capability detection.
    std::vector<std::string> inputTypeState(const std::string& schema, bool evo);
    bool selectInputType(const std::string& schema, const std::string& option, bool evo,
                         int64_t expectedGeneration = -1);
    bool selectSchemas(const std::vector<std::string>& ids);
    bool sync();
    bool restoreUserDictionary(const std::string& snapshot);
    std::string syncDir() const;
    std::vector<std::string> candidates(int64_t generation, int offset, int limit);
    // Diagnostic cross-check of LC1 coverage metadata. Uses isolated probe/oracle
    // sessions; never mutates the real session, input, selection or pending commit.
    // Wire rows are COV1 header lines followed by fixed-column R<TAB>... lines.
    std::vector<std::string> auditCorrectionCoverage(int64_t generation, int64_t revision,
                                                     int timeoutMs = 1000);
    // Diagnostic gate: the audit entry is inert unless an explicit test/diagnostic
    // call enables it. Ordinary builds and ordinary calls never create probe sessions.
    void setCoverageAuditEnabled(bool enabled);
    void configurePredictionLearning(int64_t generation, const std::string& session);
    std::string predictionLearningEvent(int64_t generation);
    void acknowledgePredictionLearning(int64_t generation, const std::string& token, bool accepted);
    void resetPredictionLearning(int64_t generation);
    bool clearPredictionLearning(int64_t generation);
    std::vector<int64_t> sessionStats() const;
    // ns: core/session, read_commit/context/status, input_tabs, core thread CPU.
    // Then core deltas: minor/major faults, voluntary/involuntary context switches.
    // Additional owner-thread IO ns: open/read/write/sync/stat, then call count.
    std::array<int64_t, 16> operationTiming() const;
    // Numeric-only stage diagnostics for the last correction query; never contains input text.
    struct CorrectionDiagnostics {
        int64_t originalProbeUs = 0, variantProbeUs = 0, candidateReadUs = 0;
        int variantsTried = 0, secondaryHits = 0;
        bool budgetExhausted = false;
        // Private scored-decode diagnostics: pure numbers only, never input or candidate text.
        int scoredStatus = -1;        // -1 not attempted; else query/status or local code
        int scoredFallback = 0;       // ScoredFallback enum value (0 = none)
        int scoredQueried = 0;        // 0/1: C ABI query was called
        int scoredCandidates = 0;     // returned candidate_count
        int scoredAccepted = 0;       // survived validation + competition admission
        int64_t scoredElapsedUs = 0;  // measured around query()
        int scoredExpansions = 0;     // from result
        int scoredGrammarActive = -1; // result grammar_active or -1 when not queried
    };
    CorrectionDiagnostics correctionDiagnostics() const { return correctionDiagnostics_; }
private:
    struct StatusCache {
        int64_t generation;
        RimeSessionId session;
        int64_t optionsRevision;
        std::string schema, schemaName;
        bool ascii;
    };
    bool predictionLearningAllowed(int64_t generation) const;
    std::string predictionLearningSession_;
    void owner() const;
    Gate gate(int64_t generation) const;
    Snapshot snapshot(int64_t generation, bool handled = true, int64_t inputStatistics = -1);
    bool highlightLanded(size_t index, bool pageLocal);
    void clearStroke(bool advanceEpoch = true);
    void rebuildStrokeView();
    void presentStroke(Snapshot& snapshot, int pageSize, const std::string& selectKeys);
    std::optional<size_t> strokeTarget(int index, bool pageLocal);
    bool strokeRootMatches() const;
    bool verifyStrokeTarget(const StrokeCandidate& target);
    bool selectStroke(int index, bool pageLocal);
    void moveStrokePage(bool backward);
    // True means the key belongs to the filtered view and must never reach Rime's raw menu.
    bool strokeKey(int sym, int mask);
    // Frontend correction menu. All queries and selections stay on this Engine's owner.
    void clearCorrection();
    void buildCorrection(const std::string& variants);
    void buildScoredCorrection(const std::string& payload);
    struct CorrectionContext {
        std::string schema, original;
        std::vector<std::string> originals;
        std::map<std::string, int> originalIndices;
        std::map<std::string, double> originalWeights;
        std::vector<int> protectedOriginals;
        std::optional<double> originalTopWeight;
        std::vector<std::string> optionState;
        bool modelActive = false;
        bool hasWholeOriginal = false;
        double keyboardCostWeight = 0.0;
        double flipMargin = 0.0;
        std::optional<double> dropWindow;
    };
    bool correctionPrecondition(CorrectionContext& context);
    RimeSessionId openCorrectionProbe(const std::string& schema, const std::vector<std::string>& optionState);
    bool prepareCorrectionOriginals(RimeSessionId probe, CorrectionContext& context);
    std::optional<double> considerCorrectionCandidate(const CorrectionContext& context,
        const std::string& spelling, const std::string& word, double weight,
        double spellingCost, bool secondary, const std::optional<double>& primaryScore);
    void finalizeCorrection(const CorrectionContext& context, int scanLimit);
    enum class ScoredBindingState { Unresolved, Unavailable, VersionMismatch, Ready };
    struct ScoredDecodeCache {
        ScoredDecodeApi api{};
        uint32_t abiVersion = 0;
        ScoredBindingState state = ScoredBindingState::Unresolved;
    };
    ScoredBindingState resolveScoredDecode();
    ScoredLm scoredLm_;
    bool correctionRootMatches() const;
    int correctionIndex(int64_t global) const;
    int64_t correctionOriginalIndex(int64_t index) const;
    std::vector<std::string> rawCandidates(int offset, int limit, RimeSessionId session = 0);
    std::vector<std::string> correctionCandidates(int offset, int limit);
    void presentCorrection(Snapshot& snapshot, int pageSize, const std::string& selectKeys);
    bool correctionAction(int action, int index);
    bool correctionKey(int sym, int mask);
    bool selectCorrection(int index, bool pageLocal, bool forget = false);
    void invalidateStatusCache();
    bool readStatus(Snapshot& snapshot);
    int64_t captureInputStatistics(bool requested) const;
    void clearSession();
    void bindSession(bool noLearning, bool reuse, bool resetAscii = false);
    void configureLog(bool enable);
    void refreshLogPolicy(); // Owner-only Rime reads; callbacks consume atomics only.
    void initialize(bool fullCheck);
    void acceptUsableDeployment();
    bool deploymentUsable();
    bool fixSchemaListOrder();
    // librime writes var/option/<name> only when its own switcher menu toggles
    // an option listed in switcher/save_options. This frontend sets options
    // directly, so mirror that rule; otherwise every new native session (another
    // app's editor) reverts the user's switch to the schema default.
    void applyInputTypePreference();
    void setOption(const std::string& option, bool value);
    void loadSaveOptions();
    void seedInitialOptions();
    bool saveableOption(const std::string& option);
    // A long-lived reused session keeps librime's shared user ConfigData alive, so closing
    // the public handle does not serialize it. Flush through the public tree after writes.
    bool flushUserConfig(RimeConfig& config);
    void logSaveOptionFlushFailure(const char* stage);
    // Notifications only enqueue option names. After the outer key/action, memory is
    // compared with this cache so context-only resets are not persisted while Switcher's
    // own save_options writes are still flushed.
    void primeUserOptionCache();
    void flushNotifiedSaveOptions();
    void clearSaveOptionTracking();
    void rememberOption(const std::string& option, bool value);
    static void notification(void* context, RimeSessionId, const char* type, const char* value);
    RimeApi* api_;
    EngineLog log_;
    const std::thread::id owner_;
    const ScoredDecodeResolver scoredDecodeResolver_ = nullptr;
    ScoredDecodeCache scoredDecode_;
    bool started_ = false, setup_ = false, active_ = false, settingsSession_ = false;
    // Current input-type learning policy; it may change within one editor generation.
    std::atomic<bool> sessionNoLearning_{false};
    std::atomic<bool> logSuppressed_{false};
    std::atomic<int64_t> logPolicyRevision_{-1};
    bool logPrivateMode_ = false, logNoLearning_ = false; // Owner-only option cache.
    // Cover creation, queries, destruction and exception unwinding of private probes.
    std::atomic<unsigned> logSuppressionDepth_{0};
    class PrivateLogScope {
    public:
        explicit PrivateLogScope(Engine& engine) : depth_(engine.logSuppressionDepth_) { ++depth_; }
        ~PrivateLogScope() { --depth_; }
        PrivateLogScope(const PrivateLogScope&) = delete;
        PrivateLogScope& operator=(const PrivateLogScope&) = delete;
    private:
        std::atomic<unsigned>& depth_;
    };
    bool hostContextAllowed_ = false;
    int64_t hostContextPolicyRevision_ = 0;
    int64_t hostContextOptionsRevision_ = -1;
    enum class SyncResult { Idle, Waiting, Succeeded, Failed };
    std::atomic<SyncResult> syncResult_{SyncResult::Idle};
    std::atomic<bool> deployFailed_{false};
    // A forced deployment can fail one schema task while still producing the workspace and
    // the remaining schemas; frontends such as Foxy keep using that engine. Track the
    // warning state without blocking input.
    std::atomic<bool> deployDegraded_{false};
    std::atomic<int64_t> optionsRevision_{0};
    RimeSessionId session_ = 0;
    int64_t generation_ = 0, revision_ = 0, tabsRevision_ = 0;
    int64_t sessionsCreated_ = 0, sessionsReused_ = 0, sessionsEnded_ = 0;
    std::string sessionProgram_;
    std::string shared_, user_, version_;
    int minLogLevel_ = 2;
    std::vector<Tab> tabs_;
    static constexpr size_t strokeScanLimit = 2000;
    StrokeDictionary strokeDictionary_;
    std::string strokeSequence_, strokeSelectKeys_;
    std::vector<StrokeCandidate> strokeView_;
    bool strokeAvailable_ = false, strokeViewDirty_ = true, strokeTruncated_ = false;
    int strokePage_ = 0, strokePageSize_ = 5, strokeHighlight_ = 0;
    int64_t strokeEpoch_ = 0;
    // Unfiltered presentation is the root identity; stroke operations do not replace it.
    std::optional<Snapshot> strokeRoot_;
    std::string strokeRootInput_;
    size_t strokeRootCaret_ = 0;
    // A key intercepted on press must not invoke a schema binding on its release either.
    std::set<int> strokeSuppressedReleases_;
    struct CorrectionCandidate {
        std::string input, text, comment;
        int originalIndex = -1; // Hidden original duplicate; also used for stale checks and deletion.
        std::optional<double> score;
        bool secondary = false; // Native rank-2 candidate of this probe spelling; never exposed.
        double orderScore = 0.0; // Final ordering score (same-spelling rank-1 clamp); not the menu score.
    };
    std::vector<CorrectionCandidate> corrections_;
    std::vector<int> correctionPositions_, correctionPromoted_;
    std::string correctionInput_, correctionSelectKeys_;
    CorrectionDiagnostics correctionDiagnostics_;
    int64_t correctionOptions_ = 0;
    int correctionPage_ = 0, correctionPageSize_ = 5, correctionHighlight_ = 0;
    // Native candidate scan width used by selectCorrection to verify a replay.
    int correctionScanLimit_ = 1;
    // Host contract tests inspect the scan-width reset invariant.
    friend struct EngineCorrectionTestPeer;
    // Probe notifications must never invalidate/persist the real editor's options.
    std::atomic<RimeSessionId> correctionProbe_{0};
    // Diagnostic-only coverage audit; disabled unless an explicit test/diagnostic call enables it.
    std::atomic<bool> coverageAuditEnabled_{false};
    std::set<int> correctionSuppressedReleases_;
    std::optional<StatusCache> statusCache_;
    bool saveOptionsLoaded_ = false;
    std::set<std::string> saveOptions_;
    std::mutex optionNotificationMutex_;
    std::set<std::string> pendingOptionNotifications_;
    bool userOptionCacheLoaded_ = false;
    std::map<std::string, std::optional<bool>> userOptionCache_;
    // Cleared on start/stop/deploy; only the owner reads or writes it.
    std::map<std::string, bool> contextualModelCache_;
    bool saveOptionFlushFailureLogged_ = false;
    // Preferences only: never retain composition, commits or a prior editor snapshot.
    std::map<std::string, std::string> inputTypePreferences_;
    std::array<int64_t, 16> timing_{};
};

// Strict UTF-8 decoding for JNI strings and the patched API's occasionally invalid labels.
bool utf16(const std::string& input, std::u16string& output);
}
