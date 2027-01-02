#include "engine.h"
#include <rime_levers_api.h>
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstddef>
#include <cstring>
#include <iostream>
#include <limits>
#include <new>
#include <stdexcept>
#include <thread>
#include <filesystem>
#include <fstream>
#include <cstdlib>
#include <map>
#include <memory>
#include <random>
#include <sstream>

using namespace direct_rime;
#define CHECK(condition) do { if (!(condition)) throw std::runtime_error(#condition); } while (0)
namespace direct_rime {
struct EngineCorrectionTestPeer {
    static int correctionScanLimit(const Engine& engine) { return engine.correctionScanLimit_; }
    static std::vector<int> correctionPositions(const Engine& engine) { return engine.correctionPositions_; }
    static size_t correctionCount(const Engine& engine) { return engine.corrections_.size(); }
    static std::string correctionInput(const Engine& engine) { return engine.correctionInput_; }
};
}
namespace {
class TemporaryDirectory {
public:
    TemporaryDirectory() {
        const auto parent = std::filesystem::canonical(std::filesystem::temp_directory_path());
        std::random_device random;
        for (int attempt = 0; attempt < 32; ++attempt) {
            const auto candidate = parent / ("direct-rime-deploy-" + std::to_string(random()) + "-" + std::to_string(random()));
            std::error_code error;
            // An existing file, directory or link is never reused or removed.
            if (std::filesystem::create_directory(candidate, error)) { path_ = candidate; return; }
            if (error && error != std::errc::file_exists)
                throw std::filesystem::filesystem_error("create private test directory", candidate, error);
        }
        throw std::runtime_error("cannot allocate a private test directory");
    }
    TemporaryDirectory(const TemporaryDirectory&) = delete;
    TemporaryDirectory& operator=(const TemporaryDirectory&) = delete;
    ~TemporaryDirectory() {
        std::error_code error;
        // path_ was assigned only after this scope atomically created the directory.
        if (!path_.empty()) std::filesystem::remove_all(path_, error);
    }
    const std::filesystem::path& path() const { return path_; }
private:
    std::filesystem::path path_;
};

struct FakeConfigNode {
    enum class Type { Null, Scalar, List, Map };
    Type type = Type::Null;
    std::string scalar;
    std::vector<std::shared_ptr<FakeConfigNode>> list;
    std::map<std::string, std::shared_ptr<FakeConfigNode>> map;
};
using FakeConfigNodePtr = std::shared_ptr<FakeConfigNode>;
FakeConfigNodePtr fakeConfigNode(FakeConfigNode::Type type, const std::string& scalar = {}) {
    auto node = std::make_shared<FakeConfigNode>();
    node->type = type;
    node->scalar = scalar;
    return node;
}

struct Fake {
    bool maintenance = false, exists = true, hasSchema = true, failDeploy = false, failLaunch = false, noLearning = false;
    bool privateMode = false, schemaPrivateByDefault = false;
    bool ascii = false, fixSchemaListOrder = false;
    bool internalSaveOptionOnNextKey = false, runtimeOptionOnNextKey = false;
    int userConfigOpenFailures = 0;
    // Mirrors default.yaml's switcher/save_options and the user config it writes.
    std::vector<std::string> saveOptions{"ascii_punct", "s2t"};
    std::map<std::string, bool> initialOptions;
    std::map<std::string, bool> savedOptions;
    int userConfigOpens = 0, userConfigWrites = 0, schemaPreferenceReads = 0;
    std::string preferredSchema;
    int keys = 0, mask = 0, created = 0, destroyed = 0, freedCommit = 0;
    int setups = 0, initialized = 0, finalized = 0, selected = -1, freedTabs = 0, freedCodes = 0;
    int logLevel = -1;
    int statusReads = 0, freedStatus = 0, statusFailures = 0, hostPermissionReads = 0;
    int contextNotifications = 0, tabsNotifications = 0, statusNotifications = 0;
    int tabSource = 0;
    size_t selectedSpan = 0, selectedGlobal = 999, deletedGlobal = 999, caret = 999, tabSpan = 3;
    int freedIterator = 0, cleared = 0, clearedTabs = 0;
    std::string commit, selectedLabel, preedit, clientApp, distribution, version, tabLabel = "ni";
    std::string schema = "test", schemaName = "Test";
    // Ordered regardless of schema_list order: user.yaml restores the previously selected one.
    std::vector<std::pair<std::string, std::string>> schemas{{"test", "Test"}};
    std::string dictionary = "test", stagingDirectory, prebuiltDirectory, syncDirectory = "user/sync";
    // EVO prism fixture: input_types group, translator prism/prisms and the algebra map.
    bool inputTypesPresent = false, enabledPresent = false, resetPresent = false;
    std::vector<std::pair<std::string, std::string>> inputOptions;
    std::vector<std::string> enabledTypes;
    std::string resetType;
    std::map<std::string, bool> inputTypeValues;
    bool genericInputOptions = false, throwInputSelection = false;
    bool prismSet = false, prismsRefSet = false, prismsListSet = false;
    bool contextualSuggestionsPresent = false, contextualSuggestions = false;
    bool schemaOpenFails = false;
    std::string grammarLanguage;
    std::string prismName, prismsRef;
    std::vector<std::pair<std::string, std::string>> prismsList;
    std::vector<std::string> algebraKeys;
    std::string rawInput;
    size_t rawCaret = 0;
    bool syncLaunch = true, syncPending = false, syncThrows = false, userDbHeld = false, failStartup = false;
    int syncCalls = 0, rawReads = 0;
    std::vector<std::string> syncMessages = {"start", "success"};
    RimeNotificationHandler callback = nullptr;
    void* context = nullptr;
    // Schema-driven manual candidate ordering fixture.
    int sym = 0, highlighted = -1;
    int pageNo = 0, pageSize = 5, numCandidates = 5;
    size_t highlightedGlobal = 999;
    bool highlightFails = false, editorBindingsPresent = true;
    std::vector<std::string> processors, editorBindingOrder;
    std::map<std::string, std::string> schemaValues, editorBindings;
    // Distinct handles let the fake model the public user-config tree independently
    // from default.yaml/schema fixtures, just as librime shares one user ConfigData.
    int defaultConfigHandle = 0, userConfigHandle = 0, schemaConfigHandle = 0;
    FakeConfigNodePtr userConfigRoot;
} f;
std::string algebraPath() { return "build/dictionaries/" + f.dictionary + "/algebra"; }
bool fakeHasMap(const std::string& path) {
    if (path == "input_types") return f.inputTypesPresent;
    if (path == "translator") return f.prismSet || f.prismsRefSet || f.prismsListSet;
    if (path == algebraPath()) return !f.algebraKeys.empty();
    const std::string optionPrefix = "input_types/options/@";
    if (path.compare(0, optionPrefix.size(), optionPrefix) == 0) {
        const auto index = std::strtoul(path.c_str() + optionPrefix.size(), nullptr, 10);
        return index < f.inputOptions.size();
    }
    const std::string prismPrefix = "translator/prisms/@";
    if (path.compare(0, prismPrefix.size(), prismPrefix) == 0) {
        const auto index = std::strtoul(path.c_str() + prismPrefix.size(), nullptr, 10);
        return index < f.prismsList.size();
    }
    return false;
}
std::vector<std::string> fakeMapKeys(const std::string& path) {
    if (path == "input_types") {
        std::vector<std::string> keys{"options"};
        if (f.enabledPresent) keys.emplace_back("enabled");
        if (f.resetPresent) keys.emplace_back("reset");
        return keys;
    }
    if (path == "translator") {
        std::vector<std::string> keys;
        if (f.prismSet) keys.emplace_back("prism");
        if (f.prismsRefSet || f.prismsListSet) keys.emplace_back("prisms");
        return keys;
    }
    if (path == algebraPath()) return f.algebraKeys;
    const std::string optionPrefix = "input_types/options/@";
    if (path.compare(0, optionPrefix.size(), optionPrefix) == 0) {
        const auto index = std::strtoul(path.c_str() + optionPrefix.size(), nullptr, 10);
        std::vector<std::string> keys{"option"};
        if (index < f.inputOptions.size() && !f.inputOptions[index].second.empty())
            keys.emplace_back("name");
        return keys;
    }
    const std::string prismPrefix = "translator/prisms/@";
    if (path.compare(0, prismPrefix.size(), prismPrefix) == 0) return {"name", "option"};
    return {};
}
bool fakeHasList(const std::string& path) {
    return (path == "input_types/options" && f.inputTypesPresent) ||
           (path == "input_types/enabled" && f.enabledPresent) ||
           (path == "translator/prisms" && f.prismsListSet);
}
struct FakeConfigIteration {
    std::vector<std::pair<std::string, std::string>> entries;
    std::string key, path;
};
std::vector<std::string> fakePathSegments(const std::string& path) {
    std::vector<std::string> segments;
    size_t begin = path.find_first_not_of('/');
    if (begin == std::string::npos) return segments;
    while (begin < path.size()) {
        const size_t end = path.find('/', begin);
        segments.push_back(path.substr(begin, end == std::string::npos ? end : end - begin));
        if (end == std::string::npos) break;
        begin = end + 1;
    }
    return segments;
}
bool fakeListReference(const std::string& key) {
    if (key.size() < 2 || key[0] != '@') return false;
    const char second = key[1];
    return (second >= '0' && second <= '9') || (second >= 'a' && second <= 'z') ||
           (second >= 'A' && second <= 'Z');
}
std::string fakeJoinPath(const std::string& parent, const std::string& key) {
    if (parent.empty() || parent == "/") return key;
    return parent + "/" + key;
}
FakeConfigNodePtr fakeUserNode(const std::string& path) {
    auto node = f.userConfigRoot;
    if (!node) return nullptr;
    if (path.empty() || path == "/") return node;
    for (const auto& segment : fakePathSegments(path)) {
        if (!node) return nullptr;
        if (fakeListReference(segment)) {
            if (node->type != FakeConfigNode::Type::List) return nullptr;
            char* end = nullptr;
            const auto index = std::strtoul(segment.c_str() + 1, &end, 10);
            if (!end || *end != '\0' || index >= node->list.size()) return nullptr;
            node = node->list[index];
            continue;
        }
        if (node->type != FakeConfigNode::Type::Map) return nullptr;
        const auto child = node->map.find(segment);
        if (child == node->map.end()) return nullptr;
        node = child->second;
    }
    return node;
}
bool fakeSetUserScalar(const std::string& path, const std::string& scalar) {
    if (!f.userConfigRoot) f.userConfigRoot = fakeConfigNode(FakeConfigNode::Type::Map);
    if (f.userConfigRoot->type != FakeConfigNode::Type::Map) return false;
    const auto segments = fakePathSegments(path);
    if (segments.empty()) return false;
    auto node = f.userConfigRoot;
    for (size_t index = 0; index + 1 < segments.size(); ++index) {
        if (fakeListReference(segments[index]) || node->type != FakeConfigNode::Type::Map) return false;
        auto& child = node->map[segments[index]];
        if (!child || child->type == FakeConfigNode::Type::Null)
            child = fakeConfigNode(FakeConfigNode::Type::Map);
        if (child->type != FakeConfigNode::Type::Map) return false;
        node = child;
    }
    if (fakeListReference(segments.back()) || node->type != FakeConfigNode::Type::Map) return false;
    node->map[segments.back()] = fakeConfigNode(FakeConfigNode::Type::Scalar, scalar);
    return true;
}
std::vector<std::pair<std::string, std::string>> fakeConfigEntries(
    const FakeConfigNodePtr& node, const std::string& parent) {
    std::vector<std::pair<std::string, std::string>> entries;
    if (!node) return entries;
    if (node->type == FakeConfigNode::Type::Map) {
        for (const auto& entry : node->map) entries.push_back({entry.first, fakeJoinPath(parent, entry.first)});
        return entries;
    }
    if (node->type == FakeConfigNode::Type::List) {
        for (size_t index = 0; index < node->list.size(); ++index) {
            const auto key = "@" + std::to_string(index);
            entries.push_back({key, fakeJoinPath(parent, key)});
        }
    }
    return entries;
}
void notifyOptionIfRequested(int& count) {
    if (count <= 0) return;
    --count;
    if (f.callback) f.callback(f.context, 7, "option", "test");
}
RimeApi api() {
    RimeApi a{}; RIME_STRUCT_INIT(RimeApi, a);
    a.setup = [](RimeTraits* traits) { ++f.setups; f.logLevel = traits->min_log_level; };
    a.initialize = [](RimeTraits* traits) {
        ++f.initialized; f.distribution = traits->distribution_code_name; f.version = traits->distribution_version;
    };
    a.finalize = [] { ++f.finalized; f.userDbHeld = false; };
    a.set_notification_handler = [](RimeNotificationHandler callback, void* context) { f.callback = callback; f.context = context; };
    a.get_sync_dir_s = [](char* dir, size_t buffer_size) {
        std::strncpy(dir, f.syncDirectory.c_str(), buffer_size);
    };
    a.start_maintenance = [](Bool full) -> Bool {
        if (!full && f.failStartup) {
            if (f.callback) f.callback(f.context, 0, "deploy", "failure");
            return true;
        }
        if (full && f.failLaunch) return false;
        if (full && f.callback) f.callback(f.context, 0, "deploy", f.failDeploy ? "failure" : "success");
        return full;
    };
    a.is_maintenance_mode = []() -> Bool { return f.maintenance; };
    a.join_maintenance_thread = [] {};
    a.create_session = []() -> RimeSessionId {
        ++f.created; f.preedit.clear(); f.inputTypeValues.clear();
        f.noLearning = false; f.privateMode = f.schemaPrivateByDefault;
        if (f.inputTypesPresent && !f.inputOptions.empty()) {
            const auto initial = f.resetPresent ? f.resetType :
                (f.enabledPresent && !f.enabledTypes.empty() ? f.enabledTypes.front() : f.inputOptions.front().first);
            f.inputTypeValues[initial] = true;
        }
        return 7;
    };
    a.find_session = [](RimeSessionId) -> Bool { return f.exists; };
    a.destroy_session = [](RimeSessionId) -> Bool { ++f.destroyed; return true; };
    a.set_option = [](RimeSessionId, const char* key, Bool value) {
        if (!std::strcmp(key, "_no_learning")) f.noLearning = value;
        else if (!std::strcmp(key, "private_mode")) f.privateMode = value;
        else {
            if (!std::strcmp(key, "ascii_mode")) f.ascii = value;
            if (std::any_of(f.inputOptions.begin(), f.inputOptions.end(), [&](const auto& item) { return item.first == key; })) {
                if (value && !f.genericInputOptions) for (auto& item : f.inputTypeValues) item.second = false;
                f.inputTypeValues[key] = value;
                if (f.throwInputSelection) { f.throwInputSelection = false; throw std::runtime_error("input selection failed"); }
            }
            if (f.callback) f.callback(f.context, 7, "option", key);
        }
    };
    a.get_option = [](RimeSessionId, const char* key) -> Bool {
        if (!std::strcmp(key, "_no_learning") || !std::strcmp(key, "private_mode"))
            ++f.hostPermissionReads;
        if (!std::strcmp(key, "_no_learning")) return f.noLearning;
        if (!std::strcmp(key, "private_mode")) return f.privateMode;
        const auto found = f.inputTypeValues.find(key);
        if (found != f.inputTypeValues.end()) return found->second;
        return !std::strcmp(key, "ascii_mode") && f.ascii;
    };
    a.set_property = [](RimeSessionId, const char* key, const char* value) { if (!std::strcmp(key, "client_app")) f.clientApp = value; };
    a.process_key = [](RimeSessionId, int, int mask) -> Bool {
        ++f.keys; f.mask = mask;
        if (f.runtimeOptionOnNextKey || f.internalSaveOptionOnNextKey) {
            const bool persist = f.internalSaveOptionOnNextKey;
            f.runtimeOptionOnNextKey = false; f.internalSaveOptionOnNextKey = false;
            f.ascii = !f.ascii;
            const std::string notification = f.ascii ? "ascii_mode" : "!ascii_mode";
            if (f.callback) f.callback(f.context, 7, "option", notification.c_str());
            // Switcher writes the shared user config after the option notification but
            // before the outer key processing returns.
            if (persist) fakeSetUserScalar("var/option/ascii_mode", f.ascii ? "true" : "false");
        }
        f.preedit = "ni"; return false;
    };
    a.get_input = [](RimeSessionId) -> const char* { ++f.rawReads; return f.rawInput.c_str(); };
    a.get_commit = [](RimeSessionId, RimeCommit* c) -> Bool {
        if (f.commit.empty()) return false;
        c->text = f.commit.data(); return true;
    };
    a.free_commit = [](RimeCommit*) -> Bool { ++f.freedCommit; f.commit.clear(); return true; };
    a.get_context = [](RimeSessionId, RimeContext* c) -> Bool {
        notifyOptionIfRequested(f.contextNotifications);
        static RimeCandidate candidates[] = {{const_cast<char*>("你😀"), const_cast<char*>("注释"), nullptr}};
        c->composition.preedit = f.preedit.data(); c->composition.cursor_pos = static_cast<int>(f.preedit.size());
        c->menu.candidates = candidates; c->menu.num_candidates = f.preedit.empty() ? 0 : 1; c->menu.page_size = 3;
        c->menu.page_no = 1; c->menu.select_keys = const_cast<char*>("abc"); return true;
    };
    a.free_context = [](RimeContext*) -> Bool { return true; };
    a.get_status = [](RimeSessionId, RimeStatus* s) -> Bool {
        ++f.statusReads;
        notifyOptionIfRequested(f.statusNotifications);
        if (f.statusFailures > 0) { --f.statusFailures; return false; }
        s->schema_id = f.schema.data(); s->schema_name = f.schemaName.data(); s->is_ascii_mode = f.ascii; return true;
    };
    a.free_status = [](RimeStatus*) -> Bool { ++f.freedStatus; return true; };
    a.clear_composition = [](RimeSessionId) { ++f.cleared; f.preedit.clear(); };
    a.clear_tabs = [](RimeSessionId) -> Bool { ++f.clearedTabs; return true; };
    a.select_candidate_on_current_page = [](RimeSessionId, size_t i) -> Bool { f.selected = static_cast<int>(i); return true; };
    a.select_candidate = [](RimeSessionId, size_t i) -> Bool { f.selectedGlobal = i; return true; };
    a.delete_candidate = [](RimeSessionId, size_t i) -> Bool { f.deletedGlobal = i; return true; };
    a.set_caret_pos = [](RimeSessionId, size_t i) { f.caret = i; };
    a.candidate_list_from_index = [](RimeSessionId, RimeCandidateListIterator* iter, int offset) -> Bool {
        iter->index = offset - 1; return true;
    };
    a.candidate_list_next = [](RimeCandidateListIterator* iter) -> Bool {
        if (++iter->index >= 4) return false;
        iter->candidate.text = const_cast<char*>("词😀"); iter->candidate.comment = const_cast<char*>("注释"); return true;
    };
    a.candidate_list_end = [](RimeCandidateListIterator*) { ++f.freedIterator; };
    a.select_schema = [](RimeSessionId, const char* schema) -> Bool {
        f.schema = schema;
        if (f.callback) f.callback(f.context, 7, "schema", schema);
        return true;
    };
    a.config_open = [](const char* config_id, RimeConfig* config) -> Bool {
        if (std::strcmp(config_id, "default")) return false;
        config->ptr = &f.defaultConfigHandle; return true;
    };
    a.user_config_open = [](const char* config_id, RimeConfig* config) -> Bool {
        if (std::strcmp(config_id, "user")) return false;
        ++f.userConfigOpens;
        if (f.userConfigOpenFailures > 0) { --f.userConfigOpenFailures; return false; }
        if (!f.userConfigRoot) f.userConfigRoot = fakeConfigNode(FakeConfigNode::Type::Map);
        config->ptr = &f.userConfigHandle; return true;
    };
    a.config_close = [](RimeConfig*) -> Bool { return true; };
    a.schema_open = [](const char*, RimeConfig* config) -> Bool {
        if (f.schemaOpenFails) return false;
        config->ptr = &f.schemaConfigHandle; return true;
    };
    a.config_get_string = [](RimeConfig*, const char* key, char* value, size_t size) -> Bool {
        const std::string name(key);
        if (name == "var/previously_selected_schema") {
            ++f.schemaPreferenceReads;
            if (f.preferredSchema.empty()) return false;
            std::snprintf(value, size, "%s", f.preferredSchema.c_str()); return true;
        }
        if (name == "translator/dictionary") {
            std::snprintf(value, size, "%s", f.dictionary.c_str()); return true;
        }
        if (name == "translator/prism" && f.prismSet) {
            std::snprintf(value, size, "%s", f.prismName.c_str()); return true;
        }
        if (name == "translator/prisms" && f.prismsRefSet) {
            std::snprintf(value, size, "%s", f.prismsRef.c_str()); return true;
        }
        if (name == "input_types/reset" && f.resetPresent) {
            std::snprintf(value, size, "%s", f.resetType.c_str()); return true;
        }
        const std::string enabledPrefix = "input_types/enabled/@";
        if (name.compare(0, enabledPrefix.size(), enabledPrefix) == 0) {
            const auto index = std::strtoul(name.c_str() + enabledPrefix.size(), nullptr, 10);
            if (index < f.enabledTypes.size()) {
                std::snprintf(value, size, "%s", f.enabledTypes[index].c_str()); return true;
            }
            return false;
        }
        const std::string prismPrefix = "translator/prisms/@";
        if (name.compare(0, prismPrefix.size(), prismPrefix) == 0) {
            const size_t slash = name.find('/', prismPrefix.size());
            if (slash == std::string::npos) return false;
            const auto index = std::strtoul(name.substr(prismPrefix.size(), slash - prismPrefix.size()).c_str(), nullptr, 10);
            if (index >= f.prismsList.size()) return false;
            const std::string field = name.substr(slash + 1);
            if (field == "name") {
                std::snprintf(value, size, "%s", f.prismsList[index].first.c_str()); return true;
            }
            if (field == "option") {
                std::snprintf(value, size, "%s", f.prismsList[index].second.c_str()); return true;
            }
        }
        const std::string optionPrefix = "input_types/options/@";
        if (name.compare(0, optionPrefix.size(), optionPrefix) == 0) {
            const size_t slash = name.find('/', optionPrefix.size());
            if (slash == std::string::npos) return false;
            const auto index = std::strtoul(name.substr(optionPrefix.size(), slash - optionPrefix.size()).c_str(), nullptr, 10);
            if (index >= f.inputOptions.size()) return false;
            const std::string field = name.substr(slash + 1);
            if (field == "option") {
                std::snprintf(value, size, "%s", f.inputOptions[index].first.c_str()); return true;
            }
            if (field == "name" && !f.inputOptions[index].second.empty()) {
                std::snprintf(value, size, "%s", f.inputOptions[index].second.c_str()); return true;
            }
        }
        return false;
    };
    a.config_get_bool = [](RimeConfig* config, const char* key, Bool* value) -> Bool {
        if (config && config->ptr == &f.userConfigHandle) {
            const auto node = fakeUserNode(key);
            if (!node || node->type != FakeConfigNode::Type::Scalar) return false;
            if (node->scalar != "true" && node->scalar != "false") return false;
            *value = node->scalar == "true"; return true;
        }
        const std::string initialPrefix = "switcher/initial_options/";
        if (config && config->ptr == &f.defaultConfigHandle &&
            std::string(key).compare(0, initialPrefix.size(), initialPrefix) == 0) {
            const auto found = f.initialOptions.find(std::string(key).substr(initialPrefix.size()));
            if (found == f.initialOptions.end()) return false;
            *value = found->second; return true;
        }
        if (config && config->ptr == &f.schemaConfigHandle) {
            if (f.contextualSuggestionsPresent &&
                std::strcmp(key, "translator/contextual_suggestions") == 0) {
                *value = f.contextualSuggestions; return true;
            }
            return false;
        }
        if (std::strcmp(key, "switcher/fix_schema_list_order")) return false;
        *value = f.fixSchemaListOrder; return true;
    };
    a.config_list_size = [](RimeConfig*, const char* key) -> size_t {
        const std::string name(key);
        if (name == "switcher/save_options") return f.saveOptions.size();
        if (name == "input_types/options") return f.inputOptions.size();
        if (name == "input_types/enabled") return f.enabledTypes.size();
        if (name == "translator/prisms") return f.prismsList.size();
        return 0;
    };
    a.config_begin_map = [](RimeConfigIterator* iterator, RimeConfig* config, const char* key) -> Bool {
        std::vector<std::pair<std::string, std::string>> entries;
        const std::string path(key);
        if (config && config->ptr == &f.userConfigHandle) {
            const auto node = fakeUserNode(path);
            if (!node || node->type != FakeConfigNode::Type::Map) return false;
            entries = fakeConfigEntries(node, path);
        } else {
            if (!fakeHasMap(path)) return false;
            for (const auto& child : fakeMapKeys(path)) entries.push_back({child, fakeJoinPath(path, child)});
        }
        auto* state = new FakeConfigIteration;
        state->entries = std::move(entries);
        iterator->list = nullptr; iterator->map = state; iterator->index = -1;
        iterator->key = nullptr; iterator->path = nullptr;
        return true;
    };
    a.config_begin_list = [](RimeConfigIterator* iterator, RimeConfig* config, const char* key) -> Bool {
        std::vector<std::pair<std::string, std::string>> entries;
        const std::string path(key);
        if (config && config->ptr == &f.userConfigHandle) {
            const auto node = fakeUserNode(path);
            if (!node || node->type != FakeConfigNode::Type::List) return false;
            entries = fakeConfigEntries(node, path);
        } else if (!fakeHasList(path)) {
            return false;
        }
        auto* state = new FakeConfigIteration;
        state->entries = std::move(entries);
        iterator->list = state; iterator->map = nullptr; iterator->index = -1;
        iterator->key = nullptr; iterator->path = nullptr;
        return true;
    };
    a.config_next = [](RimeConfigIterator* iterator) -> Bool {
        auto* state = static_cast<FakeConfigIteration*>(iterator->map ? iterator->map : iterator->list);
        if (!state) return false;
        ++iterator->index;
        if (iterator->index >= static_cast<int>(state->entries.size())) return false;
        state->key = state->entries[iterator->index].first;
        state->path = state->entries[iterator->index].second;
        iterator->key = state->key.c_str(); iterator->path = state->path.c_str();
        return true;
    };
    a.config_end = [](RimeConfigIterator* iterator) {
        delete static_cast<FakeConfigIteration*>(iterator->map ? iterator->map : iterator->list);
        iterator->list = nullptr; iterator->map = nullptr; iterator->index = 0;
        iterator->key = nullptr; iterator->path = nullptr;
    };
    a.config_get_cstring = [](RimeConfig* config, const char* key) -> const char* {
        const std::string name(key);
        if (config && config->ptr == &f.userConfigHandle) {
            const auto node = fakeUserNode(name);
            return node && node->type == FakeConfigNode::Type::Scalar ? node->scalar.c_str() : nullptr;
        }
        if (config && config->ptr == &f.schemaConfigHandle) {
            return name == "grammar/language" && !f.grammarLanguage.empty() ?
                f.grammarLanguage.c_str() : nullptr;
        }
        const std::string prefix = "switcher/save_options/@";
        if (name.compare(0, prefix.size(), prefix)) return nullptr;
        const auto index = std::strtoul(name.c_str() + prefix.size(), nullptr, 10);
        return index < f.saveOptions.size() ? f.saveOptions[index].c_str() : nullptr;
    };
    a.config_set_bool = [](RimeConfig* config, const char* key, Bool value) -> Bool {
        if (config && config->ptr == &f.userConfigHandle &&
            !fakeSetUserScalar(key, value ? "true" : "false")) return false;
        ++f.userConfigWrites;
        f.savedOptions[key] = value; return true;
    };
    a.get_schema_list = [](RimeSchemaList* list) -> Bool {
        static std::vector<std::string> ids, names;
        static std::vector<RimeSchemaListItem> items;
        ids.clear(); names.clear(); items.clear();
        for (const auto& entry : f.schemas) { ids.push_back(entry.first); names.push_back(entry.second); }
        items.reserve(ids.size());
        for (size_t i = 0; i < ids.size(); ++i) items.push_back({ids[i].data(), names[i].data(), nullptr});
        list->list = items.data(); list->size = f.hasSchema ? items.size() : 0; return true;
    };
    a.free_schema_list = [](RimeSchemaList*) {};
    a.get_input_tabs = [](RimeSessionId, size_t, char*** labels, size_t** spans, int** sources, size_t* count) -> Bool {
        notifyOptionIfRequested(f.tabsNotifications);
        static char* l[3]; static size_t p[3]; static int src[] = {0, 0, 1};
        src[2] = f.tabSource;
        l[0] = const_cast<char*>(""); l[1] = const_cast<char*>("\x81"); l[2] = f.tabLabel.data();
        p[0] = 1; p[1] = 2; p[2] = f.tabSpan;
        *labels = l; *spans = p; *sources = src; *count = f.preedit.empty() ? 0 : 3; return true;
    };
    a.free_input_tabs = [](char**, size_t*, int*, size_t) { ++f.freedTabs; };
    a.select_tab = [](RimeSessionId, size_t, const char* label, size_t span) -> Bool {
        f.selectedLabel = label; f.selectedSpan = span; return true;
    };
    a.get_candidate_code = [](RimeSessionId, size_t index, char*** segments, size_t* count, size_t* matching) -> Bool {
        CHECK(index == 3); // Candidate code uses a global index, selection uses the page index.
        static char* seg[] = {const_cast<char*>("ni")}; *segments = seg; *count = 1; *matching = 1; return true;
    };
    a.free_candidate_code = [](char**, size_t) { ++f.freedCodes; };
    return a;
}
void testInputContract() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto initial = engine.begin(1, "editor.one"); CHECK(initial.gate == Ready);
    f.commit = "你😀";
    auto result = engine.key(1, 'n', 0xffffffff, true);
    CHECK(!result.handled && result.gate == Ready && result.commit == "你😀");
    CHECK(f.keys == 1 && f.mask == (1 | 2 | 4 | 8 | 64 | (1 << 26) | (1 << 30)));
    CHECK(f.freedCommit == 1 && result.candidates[0] == "你😀" && f.freedCodes == 0);
    CHECK(result.labels[0] == "a ");
    CHECK(result.tabs.size() == 1 && result.tabs[0] == "ni" && f.freedTabs > 0);
    CHECK(result.optionsRevision == initial.optionsRevision);
    auto selected = engine.action(1, result.revision, 4, 0, "");
    CHECK(f.selectedLabel == "ni" && f.selectedSpan == 3 && selected.commit.empty());
    CHECK(engine.action(1, result.revision, 1, 0, "").gate == Stale && f.selected == -1);
    auto candidateSelected = engine.action(1, selected.revision, 1, 0, ""); CHECK(f.selected == 0);
    auto unchangedTabs = engine.key(1, 'x', 0, true);
    CHECK(unchangedTabs.tabsRevision == candidateSelected.tabsRevision);
    f.tabSpan = 4;
    auto changedTabs = engine.key(1, 'x', 0, true);
    CHECK(changedTabs.tabs.size() == 1 && changedTabs.tabs[0] == "ni" &&
        changedTabs.tabsRevision > unchangedTabs.tabsRevision);
    engine.action(1, changedTabs.revision, 4, 0, ""); CHECK(f.selectedSpan == 4);
    // Third-party table schemas retain their tabs.
    f.tabSource = 1;
    auto thirdPartyTabs = engine.key(1, 'x', 0, true);
    CHECK(thirdPartyTabs.tabs.size() == 1);
    // All built-in pinyin schemas omit the extra spelling/code sidebar, including
    // reverse lookup. Stale/vanished tab actions must not reach the SDK.
    const std::vector<std::string> schemas = {"lince", "double_pinyin",
        "double_pinyin_flypy"};
    auto before = thirdPartyTabs;
    for (const auto& schema : schemas) {
        before = engine.action(1, before.revision, 3, 0, schema);
        for (const int source : {-1, 0, 1}) {
            f.tabSource = source;
            f.tabLabel = "ni'hao";
            f.rawInput = source == 1 ? "uUnihao" : "nihao";
            before = engine.key(1, 'x', 0, true);
            CHECK(before.tabs.empty());
            before = engine.action(1, before.revision, 4, 0, "");
            CHECK(f.selectedSpan == 4);
        }
    }
    f.rawInput.clear();
    before = engine.action(1, before.revision, 3, 0, "third_party");
    auto importedTabs = engine.key(1, 'x', 0, true);
    CHECK(importedTabs.tabs.size() == 1 && importedTabs.tabsRevision > changedTabs.tabsRevision);
    const int processedKeys = f.keys;
    engine.begin(2, "editor.two"); CHECK(f.destroyed == 1);
    f.commit = "must not drain";
    CHECK(engine.key(1, 'a', 0, false).gate == Stale && f.keys == processedKeys && f.commit == "must not drain");
    engine.end(1); CHECK(f.destroyed == 1);
    f.maintenance = true;
    auto gated = engine.key(2, 'a', 0, true); CHECK(gated.gate == Maintenance && gated.handled && f.keys == processedKeys);
    f.maintenance = false; f.exists = false;
    CHECK(engine.key(2, 'a', 0, false).gate == NoSession && f.keys == processedKeys);
    bool wrongThreadRejected = false;
    std::thread thread([&] { try { engine.key(2, 'a', 0, false); } catch (const std::logic_error&) { wrongThreadRejected = true; } });
    thread.join(); CHECK(wrongThreadRejected);
    engine.stop(); engine.stop(); CHECK(f.finalized == 1);
    engine.start("shared", "user"); CHECK(f.setups == 1 && f.logLevel == 2); engine.stop();
}
void testEngineLogLevel() {
    f = {}; auto a = api(); Engine engine(&a);
    engine.start("shared", "user", "development", false, 0);
    CHECK(f.logLevel == 0);
    engine.stop();
    // setup() runs once per process, so a later start keeps the level it already applied.
    engine.start("shared", "user", "development", false, 3);
    CHECK(f.setups == 1 && f.logLevel == 0);
    engine.stop();
    f = {}; auto b = api(); Engine clamped(&b);
    clamped.start("shared", "user", "development", false, 99);
    CHECK(f.setups == 1 && f.logLevel == 3);
    clamped.stop();
#ifdef DIRECT_RIME_HAS_LOG_HANDLER
    static RimeLogHandler handler;
    static void* context;
    static std::vector<std::pair<RimeLogLevel, std::string>> records;
    records.clear();
    f = {}; auto loggedApi = api();
    Engine logged(&loggedApi, {
        [](RimeLogHandler next, void* data) { handler = next; context = data; },
        [](RimeLogLevel level, const char* text) { records.emplace_back(level, text); }});
    logged.start("shared", "user");
    CHECK(handler && context);
    handler(context, RIME_LOG_WARNING, "engine.cc", 1, "ordinary warning");
    auto value = logged.begin(1, "password-editor", true);
    std::thread worker([] { handler(context, RIME_LOG_ERROR, "plugin.cc", 2, "private fixture"); });
    worker.join();
    handler(context, RIME_LOG_FATAL, "plugin.cc", 3, "private fatal fixture");
    value = logged.action(1, value.revision, 8, 0, "private_mode");
    CHECK(f.privateMode); // The editor's no-learning policy cannot be overridden.
    f.privateMode = false; // Model a schema reset before the next owner snapshot.
    handler(context, RIME_LOG_INFO, "plugin.cc", 3, "sensitive candidate");
    value = logged.begin(2, "ordinary-editor", false);
    handler(context, RIME_LOG_INFO, "engine.cc", 4, "resumed");
    CHECK(records.size() == 3);
    CHECK(records[0].first == RIME_LOG_WARNING && records[0].second == "ordinary warning");
    CHECK(records[1].first == RIME_LOG_FATAL && records[1].second == "Fatal engine error during private input");
    CHECK(records[2].first == RIME_LOG_INFO && records[2].second == "resumed");
    value = logged.action(2, value.revision, 8, 1, "private_mode");
    CHECK(f.privateMode && !f.noLearning);
    const auto readsBeforeCallback = f.hostPermissionReads;
    std::thread privateCandidate([] {
        handler(context, RIME_LOG_INFO, "poet.cc", 4, "schema private candidate");
    });
    privateCandidate.join();
    CHECK(records.size() == 3 && f.hostPermissionReads == readsBeforeCallback);
    value = logged.action(2, value.revision, 8, 0, "private_mode");
    handler(context, RIME_LOG_INFO, "poet.cc", 4, "public candidate");
    CHECK(records.size() == 4 && records.back().second == "public candidate");
    // Schema/key notifications close the logging gate immediately; only the
    // owner may read options and reopen it. The callback never queries Rime.
    f.noLearning = true;
    f.callback(f.context, 7, "option", "_no_learning");
    handler(context, RIME_LOG_INFO, "poet.cc", 4, "notification candidate");
    value = logged.action(2, value.revision, 13, 0, "");
    handler(context, RIME_LOG_INFO, "poet.cc", 4, "no-learning candidate");
    CHECK(records.size() == 4);
    value = logged.action(2, value.revision, 8, 0, "_no_learning");
    CHECK(f.noLearning); // UI option writes cannot disable no-learning.
    value = logged.action(2, value.revision, 8, 0, "private_mode");
    handler(context, RIME_LOG_INFO, "poet.cc", 4, "still no-learning candidate");
    CHECK(records.size() == 4);
    f.noLearning = false;
    f.callback(f.context, 7, "option", "!_no_learning");
    value = logged.action(2, value.revision, 13, 0, "");
    handler(context, RIME_LOG_INFO, "poet.cc", 4, "learning resumed");
    CHECK(records.size() == 5 && records.back().second == "learning resumed");
    logged.end(2);
    handler(context, RIME_LOG_ERROR, "engine.cc", 5, "unfinished idle candidate");
    CHECK(records.size() == 5); // clearSession leaves _no_learning enabled.
    logged.stop(); CHECK(!handler && !context);
#endif
}
void testPredictionLearningOwnerContract() {
    f = {}; auto a = api(); Engine engine(&a);
    static std::map<std::string, std::string> properties;
    static bool learning;
    static int reads, acknowledgements, resets;
    properties.clear(); learning = false; reads = acknowledgements = resets = 0;
    const auto baseGet = a.get_option;
    const auto baseSet = a.set_option;
    static decltype(a.get_option) get;
    static decltype(a.set_option) set;
    get = baseGet; set = baseSet;
    a.get_option = [](RimeSessionId id, const char* key) -> Bool {
        if (!std::strcmp(key, "prediction_learning")) return learning;
        return get(id, key);
    };
    a.set_option = [](RimeSessionId id, const char* key, Bool value) {
        if (!std::strcmp(key, "prediction_learning")) learning = value;
        else set(id, key, value);
    };
    a.set_property = [](RimeSessionId, const char* key, const char* value) {
        properties[key] = value;
        if (!std::strcmp(key, "lince_prediction_ack")) ++acknowledgements;
        if (!std::strcmp(key, "lince_prediction_reset")) { ++resets; properties["lince_prediction_event"] = ""; }
        if (!std::strcmp(key, "lince_prediction_session")) properties["lince_prediction_event"] = "";
        if (!std::strcmp(key, "lince_prediction_clear_confirmed")) properties["lince_prediction_clear_result"] = "done";
    };
    a.get_property = [](RimeSessionId, const char* key, char* value, size_t size) -> Bool {
        ++reads;
        const auto found = properties.find(key);
        if (found == properties.end()) return false;
        std::strncpy(value, found->second.c_str(), size); return true;
    };
    engine.start("shared", "user"); engine.begin(1, "editor");
    CHECK(engine.predictionLearningEvent(1).empty() && reads == 0);
    engine.configurePredictionLearning(1, "session-one");
    CHECK(learning && properties["lince_prediction_session"] == "session-one");
    properties["lince_prediction_event"] = "session-one:nonce:1";
    CHECK(engine.predictionLearningEvent(1) == "session-one:nonce:1");
    engine.acknowledgePredictionLearning(0, "session-one:nonce:1", true);
    engine.acknowledgePredictionLearning(1, "other:nonce:1", true);
    CHECK(acknowledgements == 0);
    engine.acknowledgePredictionLearning(1, "session-one:nonce:1", true);
    CHECK(acknowledgements == 1);
    engine.acknowledgePredictionLearning(1, "session-one:nonce:1", false);
    CHECK(resets == 1 && properties["lince_prediction_event"].empty());
    for (const auto* option : {"private_mode", "_no_learning"}) {
        a.set_option(7, option, true);
        const auto before = reads;
        CHECK(engine.predictionLearningEvent(1).empty());
        engine.acknowledgePredictionLearning(1, "session-one:nonce:1", true);
        CHECK(!engine.clearPredictionLearning(1) && reads == before && acknowledgements == 1);
        a.set_option(7, option, false);
    }
    CHECK(engine.clearPredictionLearning(1));
    engine.configurePredictionLearning(1, "");
    CHECK(!learning && engine.predictionLearningEvent(1).empty());
    engine.begin(2, "second-editor", false, true);
    CHECK(properties["lince_prediction_session"].empty());
    engine.configurePredictionLearning(2, "session-two");
    CHECK(learning);
    engine.begin(3, "sensitive-editor", true, true);
    engine.configurePredictionLearning(3, "forbidden");
    CHECK(!learning && properties["lince_prediction_session"].empty());
    const auto before = reads;
    CHECK(engine.predictionLearningEvent(3).empty() && reads == before);
    engine.stop();
}
void testUvvStatisticsIsReadOnly() {
    f = {}; auto a = api(); Engine engine(&a);
    std::map<std::string, std::string> properties;
    std::string response = "lince-uvv-v1\nlince\t20261218\t12\t3\t10\t20000\t80\t22000";
    static std::map<std::string, std::string>* props;
    static std::string* reply;
    props = &properties; reply = &response;
    a.set_property = [](RimeSessionId, const char* key, const char* value) {
        (*props)[key] = value;
        if (std::string(key) == "lince_uvv_request" && std::string(value) == "1")
            (*props)["lince_uvv_snapshot"] = *reply;
    };
    a.get_property = [](RimeSessionId, const char* key, char* value, size_t size) -> Bool {
        const auto found = props->find(key);
        if (found == props->end()) return false;
        std::strncpy(value, found->second.c_str(), size);
        return true;
    };
    CHECK(engine.uvvStatistics().empty() && f.created == 0);
    engine.start("shared", "user");
    CHECK(engine.uvvStatistics() == response);
    CHECK(f.created == 1 && f.destroyed == 1 && f.keys == 0);
    auto before = engine.begin(71, "editor");
    f.preedit = "nihao"; f.commit = "undelivered";
    CHECK(engine.uvvStatistics() == response);
    CHECK(f.preedit == "nihao" && f.commit == "undelivered");
    CHECK(f.created == 2 && f.destroyed == 1 && f.freedCommit == 0);
    CHECK(properties["lince_uvv_snapshot"].empty() && properties["lince_uvv_request"].empty());
    auto after = engine.action(71, before.revision, 13, 0, "");
    CHECK(after.gate == Ready && after.commit == "undelivered");
    response = std::string(262146, 'x');
    CHECK(engine.uvvStatistics().empty());
    response = "wrong-format";
    CHECK(engine.uvvStatistics().empty());
    f.maintenance = true;
    CHECK(engine.uvvStatistics().empty() && f.created == 2);
    f.maintenance = false;
    engine.stop();
}
void testMaintenanceAndAbi() {
    f = {}; auto a = api();
    // A shorter historical API has none of the custom ABI. Never dereference beyond it.
    a.data_size = offsetof(RimeApi, get_input_tabs) - sizeof(a.data_size);
    Engine engine(&a); engine.start("shared", "user", "1.2.3-test");
    CHECK(f.distribution == "rime-lince-android" && f.version == "1.2.3-test");
    auto result = engine.begin(1, "editor"); CHECK(result.tabs.empty() && f.freedTabs == 0);
    CHECK(engine.deploymentSucceeded());
    f.failDeploy = true; CHECK(!engine.deploy()); CHECK(!engine.deploymentSucceeded());
    CHECK(engine.begin(2, "editor").gate == DeployFailed);
    CHECK(engine.key(2, 'a', 0, false).handled && f.keys == 0);
    f.failDeploy = false; CHECK(engine.deploy()); CHECK(engine.deploymentSucceeded());
    CHECK(f.distribution == "rime-lince-android" && f.version == "1.2.3-test");
    CHECK(engine.begin(3, "editor").gate == Ready);
    CHECK(f.setups == 1 && f.initialized == 3 && f.finalized == 2);
    f.failLaunch = true; CHECK(!engine.deploy()); CHECK(!engine.deploymentSucceeded());
    CHECK(engine.begin(4, "editor").gate == DeployFailed);
    f.failLaunch = false; CHECK(engine.deploy());
    CHECK(engine.begin(5, "editor").gate == Ready);
    CHECK(f.setups == 1 && f.initialized == 5 && f.finalized == 4);
    engine.stop();
    f = {}; f.hasSchema = false; auto b = api(); Engine empty(&b); empty.start("shared", "user");
    CHECK(empty.begin(1, "editor").gate == NoSession && f.created == 0); empty.stop();
}
void testFrontendExtensions() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    CHECK(engine.schemaEntries() == std::vector<std::string>({"test", "Test"}));
    CHECK(engine.schemaSelection().empty()); // Levers is optional, including on a shorter API.
    CHECK(engine.currentSchema() == "test"); // No get_current_schema: fall back to the first schema list entry.
    auto words = engine.candidates(1, 1, 10);
    CHECK(words.size() == 6 && words[0] == "词😀" && words[1] == "注释" && f.freedIterator == 1);
    CHECK(engine.candidates(1, -1, 10).empty() && engine.candidates(1, 0, 257).empty());
    value = engine.action(1, value.revision, 11, 3, ""); CHECK(f.selectedGlobal == 3);
    value = engine.action(1, value.revision, 12, 2, ""); CHECK(f.deletedGlobal == 2);
    value = engine.action(1, value.revision, 9, 1, ""); CHECK(f.caret == 1);
    engine.begin(2, "second");
    CHECK(engine.candidates(1, 0, 10).empty() && f.freedIterator == 1);
    engine.stop();
}
RimeApi candidateSequenceApi() {
    auto a = api();
    a.select_schema = [](RimeSessionId, const char*) -> Bool { return true; };
    a.get_current_schema = [](RimeSessionId, char* id, size_t size) -> Bool {
        std::snprintf(id, size, "%s", f.schema.c_str()); return true;
    };
    a.schema_open = [](const char* id, RimeConfig* config) -> Bool { config->ptr = &f; return f.schema == id; };
    a.config_list_size = [](RimeConfig*, const char* key) -> size_t {
        return std::strcmp(key, "engine/processors") ? 0 : f.processors.size();
    };
    a.config_get_cstring = [](RimeConfig*, const char* key) -> const char* {
        const std::string prefix = "engine/processors/@", name(key);
        if (!name.compare(0, prefix.size(), prefix)) {
            const auto index = std::strtoul(name.c_str() + prefix.size(), nullptr, 10);
            return index < f.processors.size() ? f.processors[index].c_str() : nullptr;
        }
        const std::string bindings = "editor/bindings/";
        if (!name.compare(0, bindings.size(), bindings)) {
            const auto binding = name.substr(bindings.size());
            // A literal slash can be unreadable through a slash-delimited C API path.
            if (binding.find('/') != std::string::npos) return nullptr;
            const auto found = f.editorBindings.find(binding);
            return found == f.editorBindings.end() ? nullptr : found->second.c_str();
        }
        const auto found = f.schemaValues.find(name);
        return found == f.schemaValues.end() ? nullptr : found->second.c_str();
    };
    a.config_begin_map = [](RimeConfigIterator* iterator, RimeConfig*, const char* key) -> Bool {
        if (std::strcmp(key, "editor/bindings") || !f.editorBindingsPresent) return false;
        std::vector<std::string> keys(f.editorBindingOrder);
        if (keys.empty()) {
            for (const auto& binding : f.editorBindings) keys.push_back(binding.first);
        }
        auto* state = new FakeConfigIteration;
        for (const auto& binding : keys)
            state->entries.push_back({binding, "editor/bindings/" + binding});
        iterator->list = nullptr; iterator->map = state; iterator->index = -1;
        iterator->key = nullptr; iterator->path = nullptr; return true;
    };
    a.process_key = [](RimeSessionId, int sym, int mask) -> Bool { ++f.keys; f.sym = sym; f.mask = mask; return true; };
    // Mirrors RimeGetContext: highlighted_candidate_index is local to page_no.
    a.get_context = [](RimeSessionId, RimeContext* c) -> Bool {
        static RimeCandidate candidates[10] = {};
        for (auto& candidate : candidates) candidate.text = const_cast<char*>("candidate");
        c->menu.candidates = candidates; c->menu.num_candidates = f.numCandidates;
        c->menu.page_no = f.pageNo; c->menu.page_size = f.pageSize;
        c->menu.highlighted_candidate_index = f.highlighted; return true;
    };
    a.highlight_candidate_on_current_page = [](RimeSessionId, size_t i) -> Bool {
        if (f.highlightFails) return false;
        f.highlighted = static_cast<int>(i); return true;
    };
    a.highlight_candidate = [](RimeSessionId, size_t i) -> Bool {
        if (f.highlightFails) return false;
        f.highlightedGlobal = i; f.pageNo = static_cast<int>(i / f.pageSize);
        f.highlighted = static_cast<int>(i % f.pageSize); return true;
    };
    return a;
}
void testCandidateSequenceKeys() {
    f = {}; auto a = candidateSequenceApi();
    Engine engine(&a); engine.start("shared", "user"); engine.begin(1, "editor");
    f.schema = "wanxiang_pro";
    f.processors = {"ascii_composer", "speller"};
    CHECK(engine.sequenceKeys(false).empty() && engine.sequenceKeys(true).empty());
    f.processors = {"super_sequence", "lua_translator@super_sequence"};
    CHECK(engine.sequenceKeys(false).empty());
    f.processors = {"ascii_composer", "lua_processor@*wanxiang.super_sequence*P", "speller"};
    const std::vector<std::string> defaults = {"Control+j", "Control+k", "Control+l", "Control+p"};
    CHECK(engine.sequenceKeys(false) == defaults && engine.sequenceKeys(true) == defaults);
    f.schemaValues["super_sequence/pin"] = "Control+bracketleft";
    const std::vector<std::string> luaCustom = {"Control+j", "Control+k", "Control+l", "Control+bracketleft"};
    CHECK(engine.sequenceKeys(false) == luaCustom && engine.sequenceKeys(true) == luaCustom);
    f.schema = "luna_pinyin";
    CHECK(engine.sequenceKeys(false).empty() && engine.sequenceKeys(true).empty());
    f.editorBindings = {{"Control+Up", "manual_up"}, {"Control+Down", "manual_down"},
                        {"Shift+Delete", "manual_delete"}, {"Control+Delete", "auto_delete"},
                        {"Control+BackSpace", "delete_candidate"}};
    f.processors = {"ascii_composer", "express_editor"};
    const std::vector<std::string> declared = {"evo-editor-bindings-v1",
        "Control+BackSpace", "delete_candidate", "Control+Delete", "auto_delete",
        "Control+Down", "manual_down", "Control+Up", "manual_up", "Shift+Delete", "manual_delete"};
    CHECK(engine.sequenceKeys(false).empty());
    CHECK(engine.sequenceKeys(true) == declared);
    f.processors = {"fluid_editor"}; CHECK(engine.sequenceKeys(true) == declared);
    f.processors = {"express_editor@custom"}; CHECK(engine.sequenceKeys(true) == declared);
    f.processors = {"lua_processor@express_editor", "not_fluid_editor"};
    CHECK(engine.sequenceKeys(true).empty());
    f.processors = {"express_editor"};
    f.editorBindings = {{"Alt+bracketleft", "manual_up"}, {"Alt+bracketright", "manual_down"},
                        {"Alt+Delete", "auto_delete"}};
    const std::vector<std::string> custom = {"evo-editor-bindings-v1", "Alt+Delete", "auto_delete",
        "Alt+bracketleft", "manual_up", "Alt+bracketright", "manual_down"};
    CHECK(engine.sequenceKeys(true) == custom); // Raw declarations never invent defaults/reset/pin.
    f.editorBindings = {{"Alt+bracketright", "manual_down"}};
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1", "Alt+bracketright", "manual_down"}));
    f.editorBindings = {{"Alt+bracketleft", "manual_up"}};
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1", "Alt+bracketleft", "manual_up"}));
    // Manual reset and automatic deletion remain independent of movement and each other.
    f.editorBindings = {{"Shift+Delete", "manual_delete"}};
    CHECK(engine.sequenceKeys(false).empty());
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1", "Shift+Delete", "manual_delete"}));
    f.editorBindings = {{"Control+Delete", "auto_delete"}};
    CHECK(engine.sequenceKeys(false).empty());
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1", "Control+Delete", "auto_delete"}));
    // Unrelated, unknown, noop and empty actions must reach the frontend too.
    f.editorBindings = {{"Control+BackSpace", "delete_candidate"}, {"F9", "unknown_action"},
                        {"F10", "manual_pin"}, {"F11", "noop"}, {"F12", ""}};
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1",
        "Control+BackSpace", "delete_candidate", "F10", "manual_pin", "F11", "noop",
        "F12", "", "F9", "unknown_action"}));
    // Preserve spelling, unsupported keys and every colliding declaration in iterator order.
    f.editorBindings = {{"Control+period", "manual_up"}, {"Ctrl+period", "noop"},
                        {"Control+.", "manual_down"}, {"Alt+Control+j", "manual_delete"},
                        {"Control+Alt+j", "unknown_action"}, {"Super+F9", "auto_delete"},
                        {"0x1008ff12", "manual_up"}, {"Control+KP_Enter", "manual_down"},
                        {"Control+\\+", "manual_delete"}, {"Shift+Control+j", " manual_up "},
                        {"", "noop"}};
    f.editorBindingOrder = {"Super+F9", "Ctrl+period", "Control+period", "Control+.",
        "Control+Alt+j", "Alt+Control+j", "Control+KP_Enter", "0x1008ff12", "Control+\\+", "Shift+Control+j", ""};
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1",
        "Super+F9", "auto_delete", "Ctrl+period", "noop", "Control+period", "manual_up",
        "Control+.", "manual_down", "Control+Alt+j", "unknown_action", "Alt+Control+j", "manual_delete",
        "Control+KP_Enter", "manual_down", "0x1008ff12", "manual_up", "Control+\\+", "manual_delete",
        "Shift+Control+j", " manual_up ", "", "noop"}));
    // Failed string reads retain raw keys, including a slash key and a missing/non-string value.
    f.editorBindings = {{"Control+slash", "manual_up"}, {"Control+/", "manual_down"},
                        {"Ctrl+Delete", "auto_delete"}};
    f.editorBindingOrder = {"Control+/", "Control+Delete", "Ctrl+Delete", "Control+slash"};
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1",
        "Control+/", "", "Control+Delete", "", "Ctrl+Delete", "auto_delete", "Control+slash", "manual_up"}));
    f.editorBindingOrder.clear();
    f.editorBindings.clear(); CHECK(engine.sequenceKeys(true).empty());
    f.editorBindings = {{"Alt+bracketleft", "manual_up"}, {"Alt+bracketright", "manual_down"},
                        {"Alt+Delete", "auto_delete"}};
    f.editorBindingsPresent = false; CHECK(engine.sequenceKeys(true).empty()); f.editorBindingsPresent = true;
    const auto complete = a;
    auto unavailable = [&] { CHECK(engine.sequenceKeys(true).empty()); a = complete; };
    a.get_current_schema = nullptr; unavailable();
    a.schema_open = nullptr; unavailable();
    a.config_close = nullptr; unavailable();
    a.config_list_size = nullptr; unavailable();
    a.config_get_cstring = nullptr; unavailable();
    a.config_begin_map = nullptr; unavailable();
    a.config_next = nullptr; unavailable();
    a.config_end = nullptr; unavailable();
    // An older API table can retain non-null fixture pointers beyond data_size.
    a.data_size = static_cast<int>(offsetof(RimeApi, config_list_size) - sizeof(a.data_size));
    CHECK(!RIME_API_AVAILABLE(&a, config_list_size)); unavailable();
    CHECK(engine.sequenceKeys(true) == custom);
    // Lua capability keeps four slots and takes precedence over editor bindings and optional APIs.
    f.schema = "wanxiang"; f.schemaValues.clear();
    f.processors = {"lua_processor@*wanxiang.super_sequence*P", "express_editor"};
    CHECK(engine.sequenceKeys(false) == defaults && engine.sequenceKeys(true) == defaults);
    a.config_begin_map = nullptr; CHECK(engine.sequenceKeys(true) == defaults); a = complete;
    engine.stop(); CHECK(engine.sequenceKeys(true).empty());
}
void testCandidateSequence() {
    f = {}; auto a = candidateSequenceApi();
    Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    // Page-local target: highlight first, then the schema key with frontend mask conversion.
    value = engine.action(1, value.revision, 14, 2, "112 4");
    CHECK(f.highlighted == 2 && f.keys == 1 && f.sym == 112 && f.mask == 4 && value.handled);
    value = engine.action(1, value.revision, 15, 7, "106 68");
    CHECK(f.highlightedGlobal == 7 && f.pageNo == 1 && f.highlighted == 2 && f.keys == 2 &&
          f.sym == 106 && f.mask == (4 | 64 | (1 << 26)));
    auto reject = [&](int action, int index, const char* argument) {
        const int keys = f.keys;
        value = engine.action(1, value.revision, action, index, argument);
        CHECK(f.keys == keys);
    };
    // Stale, malformed or unhighlightable targets never send the key.
    CHECK(engine.action(1, value.revision - 1, 14, 0, "112 4").gate == Stale && f.keys == 2);
    reject(14, 0, "bogus"); CHECK(f.highlighted == 2);
    reject(14, -1, "112 4"); reject(14, 0, "0 4");
    f.highlightFails = true; reject(14, 1, "112 4");
    // librime answers false for an already highlighted target; observed landing still permits it.
    f.highlighted = 1;
    value = engine.action(1, value.revision, 14, 1, "112 4"); CHECK(f.keys == 3);
    value = engine.action(1, value.revision, 15, 6, "112 4"); CHECK(f.keys == 4);
    // Same slot on an earlier or later page is not the requested global candidate.
    reject(15, 1, "112 4"); reject(15, 11, "112 4");
    f.pageNo = -1; reject(14, 1, "112 4"); f.pageNo = 1;
    f.pageSize = 0; reject(14, 1, "112 4"); f.pageSize = -1; reject(14, 1, "112 4"); f.pageSize = 5;
    f.numCandidates = 0; reject(14, 1, "112 4");
    f.numCandidates = 6; reject(14, 1, "112 4"); f.numCandidates = 5;
    f.highlighted = -1; reject(14, 1, "112 4");
    f.highlighted = 5; reject(14, 5, "112 4");
    f.highlighted = 3; f.numCandidates = 3; reject(14, 3, "112 4"); f.numCandidates = 5;
    // Missing highlight APIs fail closed even if page and slot already match the target.
    f.highlighted = 2; f.highlightFails = false;
    const auto complete = a;
    a.highlight_candidate = nullptr; reject(15, 7, "112 4"); CHECK(f.highlightedGlobal == 7);
    a = complete; a.highlight_candidate_on_current_page = nullptr; reject(14, 2, "112 4"); a = complete;
    a.data_size = static_cast<int>(offsetof(RimeApi, highlight_candidate) - sizeof(a.data_size));
    CHECK(!RIME_API_AVAILABLE(&a, highlight_candidate)); reject(15, 7, "112 4"); a = complete;
    engine.begin(2, "second");
    CHECK(engine.action(1, value.revision, 14, 0, "112 4").gate == Stale && f.keys == 4);
    engine.stop();
}
void testCandidateDeleteKeys() {
    f = {}; auto a = candidateSequenceApi();
    Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    f.processors = {"express_editor"};
    f.editorBindings = {{"Shift+Delete", "manual_delete"}, {"Control+Delete", "auto_delete"}};
    CHECK(engine.sequenceKeys(true) == std::vector<std::string>({"evo-editor-bindings-v1",
        "Control+Delete", "auto_delete", "Shift+Delete", "manual_delete"}));
    // Both declared Delete bindings use the same target-protected dispatch path.
    value = engine.action(1, value.revision, 14, 2, "65535 1");
    CHECK(f.highlighted == 2 && f.keys == 1 && f.sym == 65535 && f.mask == 1 && value.handled);
    value = engine.action(1, value.revision, 15, 7, "65535 4");
    CHECK(f.highlightedGlobal == 7 && f.pageNo == 1 && f.highlighted == 2 && f.keys == 2 &&
          f.sym == 65535 && f.mask == 4 && value.handled);
    f.highlightFails = true;
    value = engine.action(1, value.revision, 15, 2, "65535 4"); CHECK(f.keys == 2);
    value = engine.action(1, value.revision, 15, 7, "65535 4"); CHECK(f.keys == 3);
    const auto complete = a;
    a.highlight_candidate = nullptr;
    value = engine.action(1, value.revision, 15, 7, "65535 4"); CHECK(f.keys == 3);
    a = complete; a.highlight_candidate_on_current_page = nullptr;
    value = engine.action(1, value.revision, 14, 2, "65535 1"); CHECK(f.keys == 3);
    engine.stop();
}
void testReadOnlyRefresh() {
    f = {}; auto a = api();
    a.get_input = [](RimeSessionId) -> const char* { return f.rawInput.c_str(); };
    a.get_caret_pos = [](RimeSessionId) -> size_t { return f.rawCaret; };
    Engine engine(&a); engine.start("shared", "user");
    auto initial = engine.begin(1, "editor");
    f.preedit = "ni hao"; f.rawInput = "nihao"; f.rawCaret = 3; f.commit = "once";
    auto value = engine.action(1, initial.revision, 13, 6, "");
    CHECK(!value.handled && value.commit == "once" && f.freedCommit == 1);
    CHECK(f.caret == 999 && f.keys == 0 && f.rawCaret == 3);
    auto raw = engine.rawInput(1, value.revision);
    CHECK(raw && raw->text == "nihao" && raw->caret == 3);
    CHECK(!engine.rawInput(2, value.revision) && !engine.rawInput(1, value.revision - 1));
    f.rawCaret = 999; CHECK(!engine.rawInput(1, value.revision)); f.rawCaret = 3;
    // Reading raw coordinates neither consumes commits nor advances the snapshot revision.
    auto next = engine.action(1, value.revision, 13, 0, "");
    CHECK(next.gate == Ready && next.commit.empty() && f.freedCommit == 1 && f.caret == 999);
    a.get_input = nullptr; CHECK(!engine.rawInput(1, next.revision));
    engine.stop();
}
void testRawInputRespectsPrivacyBoundary() {
    f = {}; auto a = api();
    a.get_input = [](RimeSessionId) -> const char* { ++f.rawReads; return f.rawInput.c_str(); };
    a.get_caret_pos = [](RimeSessionId) -> size_t { return f.rawCaret; };
    Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    f.rawInput = "alpha"; f.rawCaret = 5;
    const auto before = f.rawReads;
    CHECK(engine.rawInput(1, value.revision));
    CHECK(f.rawReads == before + 1);
    a.set_option(7, "private_mode", true);
    const auto privateReads = f.rawReads;
    CHECK(!engine.rawInput(1, value.revision) && f.rawReads == privateReads);
    a.set_option(7, "private_mode", false);
    a.set_option(7, "_no_learning", true);
    const auto noLearningReads = f.rawReads;
    CHECK(!engine.rawInput(1, value.revision) && f.rawReads == noLearningReads);
    a.set_option(7, "_no_learning", false);
    engine.end(1);
    const auto settings = engine.beginSettings();
    CHECK(settings.gate == Ready);
    const auto settingsReads = f.rawReads;
    CHECK(!engine.rawInput(1, settings.revision) && f.rawReads == settingsReads);
    engine.endSettings();
    engine.stop();
}
void testCandidateUsageObservation() {
    f = {}; auto a = api();
    a.select_schema = [](RimeSessionId, const char*) -> Bool { return true; };
    a.get_current_schema = [](RimeSessionId, char* id, size_t size) -> Bool {
        std::snprintf(id, size, "%s", f.schema.c_str()); return true;
    };
    a.get_caret_pos = [](RimeSessionId) -> size_t { return f.rawCaret; };
    Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    f.schema = "lince"; f.rawInput = "nihao"; f.rawCaret = 5; f.preedit = "ni hao";
    value = engine.action(1, value.revision, 13, 0, "");
    const auto selected = engine.candidateUsage(1, value.revision, 0, false);
    CHECK(selected == std::vector<std::string>({"nihao", "词😀", "", "0", "0", "", "", "词😀"}));
    CHECK(engine.candidateUsageEnter(1, value.revision, 0) ==
        std::vector<std::string>({"nihao", "nihao", "", "-1", "0", "", "", "词😀"}));
    CHECK(engine.candidateUsageEnter(1, value.revision, 1).empty());
    CHECK(engine.candidateUsageKey(1, value.revision, ' ', 0)[3] == "3");
    CHECK(engine.candidateUsageKey(1, value.revision, '2', 0).empty()); // schema selects a/b/c
    CHECK(engine.candidateUsageKey(1, value.revision, ' ', 4).empty());
    CHECK(engine.candidateUsageKey(1, value.revision, 'x', 0).empty());
    CHECK(engine.candidateUsage(2, value.revision, 0, false).empty());
    CHECK(engine.candidateUsage(1, value.revision - 1, 0, false).empty());
    CHECK(engine.candidateUsage(1, value.revision, 10001, false).empty());
    const auto reads = f.rawReads;
    f.privateMode = true;
    CHECK(engine.candidateUsage(1, value.revision, 0, false).empty());
    CHECK(engine.candidateUsageEnter(1, value.revision, 0).empty());
    f.privateMode = false; f.noLearning = true; CHECK(engine.candidateUsage(1, value.revision, 0, false).empty());
    f.noLearning = false; f.ascii = true; CHECK(engine.candidateUsage(1, value.revision, 0, false).empty());
    f.ascii = false; CHECK(f.rawReads == reads);
    f.rawCaret = 2; CHECK(engine.candidateUsage(1, value.revision, 0, false).empty());
    f.rawInput = "/secret"; f.rawCaret = 7; CHECK(engine.candidateUsage(1, value.revision, 0, false).empty());
    CHECK(f.keys == 0 && f.selected == -1);
    engine.stop();
}
void testCorrectionCoverageRules() {
    const auto probeMetadata = [](const std::string& comment) {
        return parseCoverageMetadata(comment, 8).state == CoverageMetadata::State::Valid;
    };
    CHECK(probeMetadata("LC1:0:8:-2"));
    CHECK(probeMetadata("LC1:0:8:-1.5"));
    CHECK(!probeMetadata("LC1:0:9:-2"));
    CHECK(!probeMetadata("LC1:0:0:-2"));
    CHECK(probeMetadata("LC1:0:8:0"));
    CHECK(!probeMetadata("LC1:0:8:1"));
    CHECK(!probeMetadata("LC1:0:8:nan"));
    CHECK(!probeMetadata("LC1:0:8:-10000"));
    CHECK(!probeMetadata("LC1:0:8:-2x"));
    CHECK(!probeMetadata("LC1:0:8:-2:"));
    CHECK(!probeMetadata("LC2:0:8:-2"));
    CHECK(probeMetadata("LC2:0:8:-2:phrase:2"));
    CHECK(probeMetadata("LC2:0:8:-1.5:sentence:4"));
    CHECK(probeMetadata("LC2:0:8:0:phrase:0"));
    CHECK(!probeMetadata("LC2:0:9:-2:phrase:2"));
    CHECK(!probeMetadata("LC2:0:8:-2:Phrase:2"));
    CHECK(!probeMetadata("LC2:0:8:-2:phrase"));
    CHECK(!probeMetadata("LC2:0:8:-2:phrase:2:extra"));
    CHECK(!probeMetadata("LC2:0:8:-2::2"));
    CHECK(!probeMetadata("LC2:0:8:-2:phrase:-1"));
    CHECK(!probeMetadata("LC2:0:8:1:phrase:2"));
    CHECK(!probeMetadata("LC2:-1:8:-2:phrase:2"));
    CHECK(!probeMetadata("LC1:1:8:-2"));
    CHECK(!probeMetadata(std::string(97, 'x')));
    CHECK(!probeMetadata("LC1:-1:8:-2"));

    const std::vector<CoverageCandidate> real{{0, "完整", ""}, {1, "前缀", ""}, {2, "无元数据", ""},
        {3, "无效", ""}, {4, "重复", ""}, {5, "重复", ""}, {6, "双重复", ""}, {7, "双重复", ""}};
    const std::vector<CoverageCandidate> probe{{0, "完整", "LC1:0:8:-2"},
        {1, "前缀", "LC1:0:7:-3"}, {2, "无元数据", ""}, {3, "无效", "LC1:0:9:-2"},
        {4, "重复", ""}, {5, "重复", ""}, {6, "双重复", ""}, {7, "双重复", ""}};
    CHECK(coveragePrefixAligned(real, probe));
    auto check = [&](size_t index, CoverageKind kind, const char* reason,
                     bool truncated = false, bool options = true, bool aligned = true) {
        const auto result = classifyCoverage(index, real, probe, 8, truncated, options, aligned);
        CHECK(result.kind == kind);
        CHECK(std::string(result.reason) == reason);
        return result;
    };
    CHECK(check(0, CoverageKind::Complete, "complete").probeIndex == 0);
    CHECK(check(1, CoverageKind::Prefix, "prefix").probeIndex == 1);
    CHECK(check(2, CoverageKind::MissingMetadata, "no-lc1").probeIndex == 2);
    CHECK(check(3, CoverageKind::InvalidMetadata, "invalid-lc1").probeIndex == 3);
    CHECK(check(4, CoverageKind::Duplicate, "duplicate-real+probe").probeIndex == -1);
    CHECK(check(6, CoverageKind::Duplicate, "duplicate-real+probe").probeIndex == -1);
    // Truncation overrides a matching text: uniqueness in a truncated scan is unknown.
    CHECK(check(0, CoverageKind::TruncatedUnknown, "probe-truncated", true).probeIndex == -1);
    // Option parity and positional alignment are required before any metadata is trusted.
    CHECK(check(0, CoverageKind::AvailableUnknown, "probe-options", false, false).probeIndex == -1);
    CHECK(check(0, CoverageKind::AvailableUnknown, "probe-correspondence", false, true, false).probeIndex == -1);

    // A completed probe menu that lacks the aligned position is missing; equal text
    // elsewhere is never substituted for the position.
    const std::vector<CoverageCandidate> realShort{{0, "完整", ""}, {1, "前缀", ""}, {2, "缺失", ""}};
    const std::vector<CoverageCandidate> shortProbe{{0, "完整", "LC1:0:8:-2"},
        {1, "前缀", "LC1:0:7:-3"}};
    CHECK(coveragePrefixAligned(realShort, shortProbe));
    const auto missing = classifyCoverage(2, realShort, shortProbe, 8, false, true, true);
    CHECK(missing.kind == CoverageKind::Missing && std::string(missing.reason) == "not-in-probe" &&
        missing.probeIndex == -1);

    // Same text at a different native index is not a match.
    const std::vector<CoverageCandidate> realMoved{{0, "唯一", ""}};
    const std::vector<CoverageCandidate> probeMoved{{0, "其他", ""}, {1, "唯一", "LC1:0:8:-2"}};
    CHECK(!coveragePrefixAligned(realMoved, probeMoved));
    const auto moved = classifyCoverage(0, realMoved, probeMoved, 8, false, true, false);
    CHECK(moved.kind == CoverageKind::AvailableUnknown &&
        std::string(moved.reason) == "probe-correspondence" && moved.probeIndex == -1);

    // A real duplicate without a probe duplicate is also ambiguous.
    const std::vector<CoverageCandidate> realDup{{0, "双重复", ""}, {1, "双重复", ""}};
    const std::vector<CoverageCandidate> singleProbe{{0, "双重复", "LC1:0:8:-2"}};
    const auto dupReal = classifyCoverage(0, realDup, singleProbe, 8, false, true, true);
    CHECK(dupReal.kind == CoverageKind::Duplicate &&
        std::string(dupReal.reason) == "duplicate-real" && dupReal.probeIndex == -1);
    // A probe duplicate without a real duplicate is also ambiguous.
    const std::vector<CoverageCandidate> singleReal{{0, "重复", ""}};
    const std::vector<CoverageCandidate> probeDup{{0, "重复", ""}, {1, "重复", "LC1:0:8:-2"}};
    const auto dupProbe = classifyCoverage(0, singleReal, probeDup, 8, false, true, true);
    CHECK(dupProbe.kind == CoverageKind::Duplicate &&
        std::string(dupProbe.reason) == "duplicate-probe" && dupProbe.probeIndex == -1);

    // Supplementary-plane characters occupy two UTF-16 code units, like Java Strings.
    CHECK(correctionUtf8Codepoints("你😀") == 2);
    CHECK(correctionUtf16Units("你😀") == 3);
    CHECK(correctionUtf16Units("a😀") == 3);
    CHECK(correctionUtf16Units("numenhao") == 8);
    CHECK(correctionUtf16Units("\xc0\xaf") == 0);
}

void testCorrectionCoverageAudit() {
    static const RimeSessionId realSession = 7;
    static RimeSessionId createdReal = 0;
    static std::map<RimeSessionId, std::string> inputs;
    static std::map<RimeSessionId, std::map<std::string, bool>> options;
    static std::map<RimeSessionId, std::string> commits;
    static std::map<RimeSessionId, size_t> highlighted;
    static std::vector<std::pair<std::string, std::string>> realMenu, probeMenu, oracleMenu;
    static bool slowProbe = false, selectedReal = false;
    static int oracleSelects = 0;

    realMenu = {{"完整词A", ""}, {"前缀词B", ""}, {"无注释词C", ""}, {"重复词", ""},
        {"重复词", ""}, {"无效词E", ""}, {"额外探测词", ""}};
    probeMenu = {{"完整词A", "LC1:0:8:-2"}, {"前缀词B", "LC1:0:7:-3"},
        {"无注释词C", ""}, {"重复词", ""}, {"重复词", ""}, {"无效词E", "LC1:0:9:-2"},
        {"额外探测词", "LC1:0:8:-1"}};
    oracleMenu = realMenu;

    inputs.clear(); options.clear(); commits.clear(); highlighted.clear();
    createdReal = 0; slowProbe = false; selectedReal = false; oracleSelects = 0;
    f = {}; f.schema = "lince"; f.schemas = {{"lince", "Lince"}};
    auto a = api();
    a.create_session = []() -> RimeSessionId {
        const auto id = 6 + ++f.created;
        inputs.erase(id); options.erase(id); commits.erase(id); highlighted.erase(id);
        if (!createdReal) createdReal = id;
        return id;
    };
    a.destroy_session = [](RimeSessionId id) -> Bool {
        ++f.destroyed; inputs.erase(id); options.erase(id); commits.erase(id); highlighted.erase(id); return true;
    };
    // Real schema activation resets options; the audit must reapply them afterwards.
    a.select_schema = [](RimeSessionId id, const char*) -> Bool {
        options[id].clear();
        return true;
    };
    a.get_current_schema = [](RimeSessionId, char* schema, size_t size) -> Bool {
        std::strncpy(schema, "lince", size); return true;
    };
    a.set_option = [](RimeSessionId id, const char* key, Bool value) {
        options[id][key] = value;
    };
    a.get_option = [](RimeSessionId id, const char* key) -> Bool {
        return options[id][key];
    };
    a.get_input = [](RimeSessionId id) -> const char* { return inputs[id].c_str(); };
    a.get_caret_pos = [](RimeSessionId id) -> size_t { return inputs[id].size(); };
    a.set_input = [](RimeSessionId id, const char* value) -> Bool {
        inputs[id] = value; commits[id].clear(); highlighted.erase(id); return true;
    };
    a.clear_composition = [](RimeSessionId id) {
        inputs[id].clear(); commits[id].clear(); highlighted.erase(id);
    };
    a.get_commit = [](RimeSessionId id, RimeCommit* commit) -> Bool {
        if (commits[id].empty()) return false;
        commit->text = const_cast<char*>(commits[id].c_str());
        return true;
    };
    a.free_commit = [](RimeCommit*) -> Bool { ++f.freedCommit; return true; };
    static auto menuPointer = [](RimeSessionId id) -> std::vector<std::pair<std::string, std::string>>* {
        if (id == realSession) return &realMenu;
        return options[id]["_lince_correction_probe"] ? &probeMenu : &oracleMenu;
    };
    a.get_context = [](RimeSessionId id, RimeContext* context) -> Bool {
        static RimeCandidate candidates[64];
        auto* menu = menuPointer(id);
        if (!menu || menu->size() > 64) return false;
        for (size_t i = 0; i < menu->size(); ++i) {
            candidates[i].text = const_cast<char*>((*menu)[i].first.data());
            candidates[i].comment = const_cast<char*>((*menu)[i].second.data());
            candidates[i].reserved = nullptr;
        }
        context->composition.preedit = const_cast<char*>(inputs[id].c_str());
        context->composition.length = static_cast<int>(inputs[id].size());
        context->composition.cursor_pos = static_cast<int>(inputs[id].size());
        context->composition.sel_start = 0;
        context->composition.sel_end = static_cast<int>(inputs[id].size());
        context->menu.candidates = candidates;
        context->menu.num_candidates = static_cast<int>(menu->size());
        context->menu.page_size = 5;
        context->menu.page_no = 0;
        context->menu.is_last_page = true;
        context->menu.highlighted_candidate_index = 0;
        context->menu.select_keys = const_cast<char*>("12345");
        context->commit_text_preview = menu->empty() ? nullptr :
            const_cast<char*>((*menu)[0].first.data());
        return true;
    };
    a.candidate_list_from_index = [](RimeSessionId id, RimeCandidateListIterator* iterator, int offset) -> Bool {
        iterator->ptr = reinterpret_cast<void*>(static_cast<uintptr_t>(id));
        iterator->index = offset - 1;
        return true;
    };
    a.candidate_list_next = [](RimeCandidateListIterator* iterator) -> Bool {
        const auto id = static_cast<RimeSessionId>(reinterpret_cast<uintptr_t>(iterator->ptr));
        auto* menu = menuPointer(id);
        if (!menu || ++iterator->index >= static_cast<int>(menu->size())) return false;
        iterator->candidate.text = const_cast<char*>((*menu)[iterator->index].first.data());
        iterator->candidate.comment = const_cast<char*>((*menu)[iterator->index].second.data());
        if (slowProbe && id != realSession && options[id]["_lince_correction_probe"] &&
            iterator->index == 0) {
            slowProbe = false;
            std::this_thread::sleep_for(std::chrono::milliseconds(80));
        }
        return true;
    };
    a.candidate_list_end = [](RimeCandidateListIterator*) { ++f.freedIterator; };
    a.select_candidate = [](RimeSessionId id, size_t index) -> Bool {
        if (id == realSession) { selectedReal = true; return true; }
        auto* menu = menuPointer(id);
        if (!menu || index >= menu->size()) return false;
        ++oracleSelects;
        const auto word = (*menu)[index].first;
        commits[id].clear();
        if (word == "前缀词B") {
            // Partial selection keeps the raw composition unchanged and commits nothing.
        } else {
            commits[id] = word;
            inputs[id].clear();
        }
        return true;
    };
    a.highlight_candidate = [](RimeSessionId id, size_t index) -> Bool {
        auto* menu = menuPointer(id);
        if (!menu || index >= menu->size()) return false;
        highlighted[id] = index;
        return true;
    };
    a.get_candidate_preview = [](RimeSessionId id, RimeCandidatePreview* preview) -> Bool {
        auto* menu = menuPointer(id);
        if (!menu || menu->empty()) return false;
        const auto found = highlighted.find(id);
        const size_t index = found == highlighted.end() ? 0 : found->second;
        if (index >= menu->size()) return false;
        static std::string after;
        const auto& word = (*menu)[index].first;
        after = word == "前缀词B" ? "o" : "";
        preview->selected_text = const_cast<char*>(word.c_str());
        preview->text_before_selection = nullptr;
        preview->text_after_selection = after.empty() ? nullptr : const_cast<char*>(after.c_str());
        return true;
    };
    a.free_candidate_preview = [](RimeCandidatePreview*) -> Bool { return true; };

    Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    CHECK(createdReal == realSession);
    inputs[realSession] = "numenhao";
    options[realSession]["private_mode"] = false;
    options[realSession]["_no_learning"] = false;
    options[realSession]["ascii_mode"] = false;
    const auto rawBefore = inputs[realSession];

    auto audit = [&](int timeoutMs) {
        return engine.auditCorrectionCoverage(1, value.revision, timeoutMs);
    };
    auto parseHeaders = [](const std::vector<std::string>& lines) {
        std::map<std::string, std::string> headers;
        for (size_t i = 1; i < lines.size() && lines[i].rfind("R\t", 0) != 0; ++i) {
            const auto equals = lines[i].find('=');
            CHECK(equals != std::string::npos);
            headers[lines[i].substr(0, equals)] = lines[i].substr(equals + 1);
        }
        return headers;
    };
    auto parseRows = [](const std::vector<std::string>& lines) {
        std::vector<std::vector<std::string>> rows;
        for (const auto& line : lines) {
            if (line.rfind("R\t", 0) != 0) continue;
            std::vector<std::string> fields;
            size_t start = 0;
            while (true) {
                const auto tab = line.find('\t', start);
                fields.push_back(line.substr(start, tab == std::string::npos ? std::string::npos : tab - start));
                if (tab == std::string::npos) break;
                start = tab + 1;
            }
            CHECK(fields.size() == 14);
            rows.push_back(std::move(fields));
        }
        return rows;
    };

    // The diagnostic entry is inert unless an explicit test/diagnostic call enables it.
    const auto disabled = audit(1000);
    const auto disabledHeaders = parseHeaders(disabled);
    CHECK(disabledHeaders.at("status") == "unavailable");
    CHECK(disabledHeaders.at("reason") == "diagnostic-disabled");
    CHECK(disabledHeaders.at("realRows") == "0");
    CHECK(disabledHeaders.at("sessionUnchanged") == "1");
    CHECK(inputs[realSession] == rawBefore);
    CHECK(!selectedReal);
    engine.setCoverageAuditEnabled(true);

    // The 24-byte production correction budget is preserved; 25 bytes is rejected
    // without creating a probe session or touching the real session.
    inputs[realSession] = std::string(25, 'a');
    const auto tooLong = audit(1000);
    const auto tooLongHeaders = parseHeaders(tooLong);
    CHECK(tooLongHeaders.at("status") == "unsupported");
    CHECK(tooLongHeaders.at("reason") == "input-too-long");
    CHECK(tooLongHeaders.at("realRows") == "0");
    CHECK(inputs[realSession] == std::string(25, 'a'));
    CHECK(!selectedReal);
    inputs[realSession] = rawBefore;

    const auto lines = audit(1000);
    CHECK(!lines.empty() && lines[0] == "COV1");
    const auto headers = parseHeaders(lines);
    const auto rows = parseRows(lines);
    CHECK(headers.at("status") == "ok");
    CHECK(headers.at("sessionUnchanged") == "1");
    CHECK(headers.at("commitConserved") == "1");
    CHECK(headers.at("commitConservedBasis") == "structural-read-only");
    CHECK(headers.at("realScanned") == "7");
    CHECK(headers.at("realTruncated") == "0");
    CHECK(headers.at("probeScanned") == "7");
    CHECK(headers.at("probeTruncated") == "0");
    CHECK(headers.at("probeOptionParity") == "1");
    CHECK(headers.at("oracleOptionParity") == "1");
    CHECK(headers.at("probePrivate") == "1");
    CHECK(headers.at("probeNoLearning") == "1");
    CHECK(headers.at("realOptionsPrivate") == "0");
    CHECK(headers.at("oracleFilterOff") == "1");
    CHECK(headers.at("oraclePrivate") == "1");
    CHECK(headers.at("oracleNoLearning") == "1");
    CHECK(headers.at("realVsProbeMenuDiff") == "0");
    CHECK(headers.at("realVsOracleMenuDiff") == "0");
    CHECK(headers.at("probeCorrespondence") == "1");
    CHECK(headers.at("oracleCorrespondence") == "1");
    CHECK(headers.at("oracleScanned") == "7");
    CHECK(headers.at("oracleTruncated") == "0");
    CHECK(headers.at("oracleTimedOut") == "0");
    CHECK(rows.size() == 7);
    for (size_t i = 0; i < rows.size(); ++i)
        CHECK(rows[i][1] == std::to_string(i));
    CHECK(rows[0][2] == "complete" && rows[0][5] == "0" && rows[0][6] == "0" &&
        rows[0][7] == "8" && rows[0][8] == "-2" && rows[0][10] == "verified-complete" &&
        rows[0][11] == "完整词A" && rows[0][12].empty());
    CHECK(rows[1][2] == "prefix" && rows[1][5] == "1" && rows[1][6] == "0" &&
        rows[1][7] == "7" && rows[1][8] == "-3" && rows[1][10] == "verified-partial" &&
        rows[1][11].empty() && rows[1][12] == "o");
    CHECK(rows[2][2] == "missing-metadata" && rows[2][5] == "2" &&
        rows[2][6].empty() && rows[2][7].empty() && rows[2][8].empty() &&
        rows[2][10] == "verified-complete" && rows[2][11] == "无注释词C");
    CHECK(rows[3][2] == "duplicate" && rows[3][5] == "-1" && rows[3][6].empty() &&
        rows[3][10] == "ambiguous-oracle");
    CHECK(rows[4][2] == "duplicate" && rows[4][5] == "-1" &&
        rows[4][10] == "ambiguous-oracle");
    CHECK(rows[5][2] == "invalid-metadata" && rows[5][5] == "5" && rows[5][6].empty() &&
        rows[5][7].empty() && rows[5][8].empty() &&
        rows[5][10] == "verified-complete" && rows[5][11] == "无效词E");
    CHECK(rows[6][2] == "complete" && rows[6][5] == "6" && rows[6][6] == "0" &&
        rows[6][7] == "8" && rows[6][8] == "-1" && rows[6][10] == "verified-complete" &&
        rows[6][11] == "额外探测词" && rows[6][12].empty());
    CHECK(inputs[realSession] == rawBefore);
    CHECK(!selectedReal);
    CHECK(oracleSelects == 5);
    CHECK(f.destroyed == f.created - 1);

    // A stale revision is rejected without creating a session or touching the real input.
    const auto stale = engine.auditCorrectionCoverage(1, value.revision - 1, 1000);
    const auto staleHeaders = parseHeaders(stale);
    CHECK(staleHeaders.at("status") == "stale");
    CHECK(staleHeaders.at("sessionUnchanged") == "0");
    CHECK(inputs[realSession] == rawBefore);

    // Probe timeout is reported as unknown rows and never falls through to the oracle.
    slowProbe = true;
    const auto timedOut = audit(30);
    const auto timeoutHeaders = parseHeaders(timedOut);
    const auto timeoutRows = parseRows(timedOut);
    CHECK(timeoutHeaders.at("status") == "timeout");
    CHECK(timeoutHeaders.at("reason") == "probe-timeout");
    CHECK(timeoutHeaders.at("probeTimedOut") == "1");
    CHECK(timeoutHeaders.at("oracleScanned") == "0");
    CHECK(timeoutRows.size() == 7);
    for (const auto& row : timeoutRows) CHECK(row[2] == "timeout");
    CHECK(inputs[realSession] == rawBefore);
    CHECK(!selectedReal);

    // The next audit is clean again: probe/oracle sessions and options were cleaned up.
    const auto recovered = audit(1000);
    CHECK(parseHeaders(recovered).at("status") == "ok");

    // If the private probe menu diverges at a native index, equal text elsewhere
    // must not be used to link rows; the oracle still independently checks the real menu.
    probeMenu[1].first = "不同词";
    oracleMenu = realMenu;
    const int selectsBeforeMismatch = oracleSelects;
    const auto mismatched = audit(1000);
    const auto mismatchHeaders = parseHeaders(mismatched);
    const auto mismatchRows = parseRows(mismatched);
    CHECK(mismatchHeaders.at("status") == "ok");
    CHECK(mismatchHeaders.at("probeCorrespondence") == "0");
    CHECK(mismatchHeaders.at("realVsProbeMenuDiff") == "1");
    CHECK(mismatchHeaders.at("oracleCorrespondence") == "1");
    for (const auto& row : mismatchRows) {
        CHECK(row[2] == "unavailable");
        CHECK(row[13] == "probe-correspondence");
        CHECK(row[5] == "-1");
    }
    CHECK(oracleSelects > selectsBeforeMismatch);

    // Real-menu scan is bounded at 32; the header reports truncation and the oracle
    // still inspects the full independent menu.
    realMenu.clear(); probeMenu.clear(); oracleMenu.clear();
    for (int i = 0; i < 33; ++i) {
        const auto word = "截断词" + std::to_string(i);
        realMenu.push_back({word, ""});
        probeMenu.push_back({word, "LC1:0:8:-2"});
        oracleMenu.push_back({word, ""});
    }
    const auto truncated = audit(1000);
    const auto truncHeaders = parseHeaders(truncated);
    const auto truncRows = parseRows(truncated);
    CHECK(truncHeaders.at("status") == "ok");
    CHECK(truncHeaders.at("realScanned") == "32");
    CHECK(truncHeaders.at("realTruncated") == "1");
    CHECK(truncHeaders.at("probeScanned") == "33");
    CHECK(truncHeaders.at("probeTruncated") == "0");
    CHECK(truncHeaders.at("oracleScanned") == "33");
    CHECK(truncRows.size() == 32);
    for (const auto& row : truncRows) CHECK(row[2] == "complete");

    // Probe/oracle scans over 256 are truncated: neither a unique scanned match nor
    // an absent match proves coverage or uniqueness.
    realMenu = {{"完整词A", ""}, {"尾词", ""}};
    probeMenu.clear(); oracleMenu.clear();
    probeMenu.push_back({"完整词A", "LC1:0:8:-2"});
    oracleMenu.push_back({"完整词A", ""});
    for (int i = 0; i < 255; ++i) {
        const auto word = "填充词" + std::to_string(i);
        probeMenu.push_back({word, "LC1:0:8:-2"});
        oracleMenu.push_back({word, ""});
    }
    probeMenu.push_back({"尾词", "LC1:0:8:-2"});
    oracleMenu.push_back({"尾词", ""});
    const int selectsBeforeTruncated = oracleSelects;
    const auto scanTruncated = audit(1000);
    const auto scanHeaders = parseHeaders(scanTruncated);
    const auto scanRows = parseRows(scanTruncated);
    CHECK(scanHeaders.at("status") == "ok");
    CHECK(scanHeaders.at("probeScanned") == "256");
    CHECK(scanHeaders.at("probeTruncated") == "1");
    CHECK(scanHeaders.at("oracleScanned") == "256");
    CHECK(scanHeaders.at("oracleTruncated") == "1");
    CHECK(scanRows.size() == 2);
    for (const auto& row : scanRows) {
        CHECK(row[2] == "truncated-unknown");
        CHECK(row[10] == "unknown-truncated");
    }
    CHECK(oracleSelects == selectsBeforeTruncated);

    // Re-disabling refuses future calls without touching the real editor.
    engine.setCoverageAuditEnabled(false);
    const auto disabledAgain = audit(1000);
    CHECK(parseHeaders(disabledAgain).at("reason") == "diagnostic-disabled");
    CHECK(inputs[realSession] == rawBefore);
    engine.stop();
}

void testCorrectionMenu() {
    // Separate probe inputs/options model the temporary private session without touching
    // the live editor. The Chinese fixture tests menu/selection contracts, not decoding.
    static std::map<RimeSessionId, std::string> inputs;
    static std::map<RimeSessionId, std::map<std::string, bool>> options;
    static std::vector<std::string> originals{"原始首选", "原始次选", "原始三选", "原始四选", "原始五选", "原始六选", "原始七选"};
    static std::map<std::string, std::string> decoded{{"nimenhao", "你们好"}, {"nimehhao", "你们号"},
        {"nimenha", "你们哈"}, {"nimenma", "你们吗"}, {"nimenba", "你们吧"}, {"wojintianqulebeijing", "我今天去了北京"}};
    static std::string selectedInput;
    static std::map<std::string, std::string> metadata;
    static std::vector<std::string> originalMetadata;
    // Optional multi-candidate menus keyed by input; probe menus use multiMenus and the
    // live session uses realMenus. Absent entries keep the single-candidate decoded fixture.
    static std::map<std::string, std::vector<std::pair<std::string, std::string>>> multiMenus, realMenus;
    static std::map<std::string, std::string> previewOverrides;
    static std::string rootInput;
    static bool rejectSelection;
    static bool middleCaret;
    static bool confirmedPrefix;
    static std::string currentSchema;
    static bool slowOriginalProbe;
    static bool shortRealMenu;
    inputs.clear(); options.clear(); metadata.clear(); selectedInput.clear();
    multiMenus.clear(); realMenus.clear(); previewOverrides.clear(); rootInput.clear();
    rejectSelection = middleCaret = confirmedPrefix = slowOriginalProbe = shortRealMenu = false;
    currentSchema = "lince";
    f = {}; f.schema = "lince"; f.schemas = {{"lince", "Lince"}};
    auto a = api();
    a.create_session = []() -> RimeSessionId { return 6 + ++f.created; };
    a.select_schema = [](RimeSessionId, const char*) -> Bool { return true; };
    a.get_current_schema = [](RimeSessionId, char* id, size_t size) -> Bool {
        std::strncpy(id, currentSchema.c_str(), size); id[size - 1] = '\0'; return true;
    };
    a.set_option = [](RimeSessionId id, const char* key, Bool value) { options[id][key] = value; };
    a.get_option = [](RimeSessionId id, const char* key) -> Bool { return options[id][key]; };
    a.get_input = [](RimeSessionId id) -> const char* { return inputs[id].c_str(); };
    a.get_caret_pos = [](RimeSessionId id) -> size_t { return inputs[id].size() - (middleCaret ? 1 : 0); };
    a.set_input = [](RimeSessionId id, const char* value) -> Bool { inputs[id] = value; return true; };
    a.clear_composition = [](RimeSessionId id) { inputs[id].clear(); };
    a.get_context = [](RimeSessionId id, RimeContext* ctx) -> Bool {
        static RimeCandidate words[8];
        auto& input = inputs[id];
        const bool probe = options[id]["_lince_correction_probe"];
        const bool variantInput = input != rootInput;
        const auto& activeMenus = probe ? multiMenus : realMenus;
        const auto multi = variantInput ? activeMenus.find(input) : activeMenus.end();
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        const bool corrected = multi != activeMenus.end() || found != decoded.end();
        ctx->composition.preedit = input.data();
        ctx->composition.length = ctx->composition.sel_end = ctx->composition.cursor_pos = static_cast<int>(input.size());
        // Several mistyped syllables leave only the first raw prefix recognized by Rime.
        if (input == "wijinyianqulebeijinf") ctx->composition.sel_end = 1;
        if (confirmedPrefix) ctx->composition.sel_start = 1;
        ctx->menu.page_size = 3;
        const int menuSize = multi != activeMenus.end() ? static_cast<int>(multi->second.size()) :
            found != decoded.end() ? 1 : std::min(3, static_cast<int>(originals.size()));
        ctx->menu.num_candidates = input.empty() ? 0 : menuSize;
        // Models a live menu whose declared candidate count is shorter than the
        // iterator-visible list, so a rank-2 replay can still fall outside it.
        if (!probe && shortRealMenu && ctx->menu.num_candidates > 1) ctx->menu.num_candidates = 1;
        ctx->menu.is_last_page = corrected;
        for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i) {
            const char* word = multi != activeMenus.end() ? multi->second[i].first.c_str() :
                found != decoded.end() ? found->second.c_str() : originals[i].c_str();
            words[i] = {const_cast<char*>(word), nullptr, nullptr};
        }
        if (probe) {
            if (multi != activeMenus.end()) {
                for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i)
                    words[i].comment = const_cast<char*>(multi->second[i].second.c_str());
            } else if (found != decoded.end() && metadata.count(input)) {
                words[0].comment = metadata[input].data();
            }
        }
        ctx->menu.candidates = words;
        ctx->commit_text_preview = ctx->menu.num_candidates ? words[0].text : nullptr;
        const auto preview = previewOverrides.find(input);
        if (preview != previewOverrides.end()) ctx->commit_text_preview = const_cast<char*>(preview->second.c_str());
        return true;
    };
    a.candidate_list_from_index = [](RimeSessionId id, RimeCandidateListIterator* it, int offset) -> Bool {
        it->ptr = reinterpret_cast<void*>(id); it->index = offset - 1; return true;
    };
    a.candidate_list_next = [](RimeCandidateListIterator* it) -> Bool {
        const auto id = reinterpret_cast<RimeSessionId>(it->ptr);
        const auto& input = inputs[id];
        const bool probe = options[id]["_lince_correction_probe"];
        const bool variantInput = input != rootInput;
        const auto& activeMenus = probe ? multiMenus : realMenus;
        const auto multi = variantInput ? activeMenus.find(input) : activeMenus.end();
        if (multi != activeMenus.end()) {
            if (++it->index >= static_cast<int>(multi->second.size())) return false;
            it->candidate = {const_cast<char*>(multi->second[it->index].first.c_str()),
                const_cast<char*>(multi->second[it->index].second.c_str()), nullptr};
            return true;
        }
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        if (found != decoded.end()) {
            if (++it->index >= 1) return false;
            const char* comment = probe && metadata.count(input) ? metadata[input].c_str() : nullptr;
            it->candidate = {const_cast<char*>(found->second.c_str()), const_cast<char*>(comment), nullptr};
            return true;
        }
        if (++it->index >= static_cast<int>(originals.size())) return false;
        if (slowOriginalProbe && probe && it->index == 0) {
            slowOriginalProbe = false;
            std::this_thread::sleep_for(std::chrono::milliseconds(35));
        }
        it->candidate = {originals[it->index].data(), nullptr, nullptr};
        if (probe && static_cast<size_t>(it->index) < originalMetadata.size())
            it->candidate.comment = originalMetadata[it->index].data();
        return true;
    };
    a.select_candidate = [](RimeSessionId id, size_t index) -> Bool {
        selectedInput = inputs[id]; f.selectedGlobal = index; return !rejectSelection;
    };
    EngineLog probeLog{};
#ifdef DIRECT_RIME_HAS_LOG_HANDLER
    static RimeLogHandler probeHandler;
    static void* probeContext;
    static int probeAttempts, deliveredLogs;
    static bool throwProbeInput;
    probeAttempts = deliveredLogs = 0; throwProbeInput = false;
    static const auto emitProbeLog = [](RimeSessionId id) {
        if (id != 7 && probeHandler) {
            ++probeAttempts;
            probeHandler(probeContext, RIME_LOG_INFO, "probe.cc", 1, "private probe candidate");
        }
    };
    static decltype(a.create_session) createProbeSession;
    static decltype(a.set_input) setProbeInput;
    static decltype(a.destroy_session) destroyProbeSession;
    createProbeSession = a.create_session;
    setProbeInput = a.set_input;
    destroyProbeSession = a.destroy_session;
    a.create_session = []() -> RimeSessionId {
        emitProbeLog(7 + f.created); // Log before a private probe ID is available.
        return createProbeSession();
    };
    a.set_input = [](RimeSessionId id, const char* text) -> Bool {
        emitProbeLog(id);
        if (id != 7 && throwProbeInput) {
            throwProbeInput = false;
            throw std::runtime_error("probe input failure");
        }
        return setProbeInput(id, text);
    };
    a.destroy_session = [](RimeSessionId id) -> Bool {
        emitProbeLog(id);
        return destroyProbeSession(id);
    };
    probeLog = {
        [](RimeLogHandler next, void* data) { probeHandler = next; probeContext = data; },
        [](RimeLogLevel, const char* text) {
            // INPUT_DIAGNOSTICS also emits an allowed, text-free numeric summary.
            // Count the private/public canaries rather than that separate diagnostic.
            if (!std::strcmp(text, "private probe candidate") ||
                !std::strcmp(text, "public after probe") ||
                !std::strcmp(text, "public after probe failure")) ++deliveredLogs;
        }};
#endif
    Engine engine(&a, probeLog); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    auto offer = [&](const std::string& raw, const std::string& corrected) {
        rootInput = raw;
        inputs[7] = raw;
        value = engine.action(1, value.revision, 19, 0, corrected);
        CHECK(value.gate == Ready && inputs[7] == raw);
        CHECK(options[7]["private_mode"] == false && options[7]["_no_learning"] == false);
        CHECK(options[6 + f.created]["private_mode"] && options[6 + f.created]["_no_learning"]);
        CHECK(f.destroyed == f.created - 1);
    };
    const auto savedOriginals = originals;
    const std::string variants = "nimenhao\t1\nnimehhao\t1\nnimenha\t1\nnimenma\t1\nnimenba\t1";
    auto resetScores = [&] {
        originals = savedOriginals;
        originalMetadata.clear();
        multiMenus.clear(); realMenus.clear(); previewOverrides.clear(); rootInput.clear();
        for (int i = 0; i < 7; ++i) originalMetadata.push_back("LC1:0:8:" + std::to_string(-2 - i * 10));
        metadata = {{"nimenhao", "LC1:0:8:-2"}, {"nimehhao", "LC1:0:8:-12"},
            {"nimenha", "LC1:0:7:-22"}, {"nimenma", "LC1:0:7:-32"}, {"nimenba", "LC1:0:7:-42"},
            {"wojintianqulebeijing", "LC1:0:20:-2"}};
    };
    auto checkSlices = [&](const std::vector<std::string>& menu) {
        CHECK(engine.candidates(1, 0, 64) == menu);
        for (int offset = 0; offset <= static_cast<int>(menu.size() / 2) + 2; ++offset)
            for (int limit = 1; limit <= 8; ++limit) {
                const auto begin = std::min(static_cast<size_t>(offset * 2), menu.size());
                const auto end = std::min(begin + limit * 2, menu.size());
                CHECK(engine.candidates(1, offset, limit) ==
                    std::vector<std::string>(menu.begin() + begin, menu.begin() + end));
            }
    };
    resetScores();
    offer("numenhao", variants);
#ifdef DIRECT_RIME_HAS_LOG_HANDLER
    CHECK(probeAttempts >= 3);
    CHECK(deliveredLogs == 0);
    probeHandler(probeContext, RIME_LOG_INFO, "engine.cc", 1, "public after probe");
    CHECK(deliveredLogs == 1);
    throwProbeInput = true;
    bool probeThrew = false;
    try { offer("numenhao", variants); }
    catch (const std::runtime_error&) { probeThrew = true; }
    CHECK(probeThrew && f.destroyed == f.created - 1 && deliveredLogs == 1);
    probeHandler(probeContext, RIME_LOG_INFO, "engine.cc", 1, "public after probe failure");
    CHECK(deliveredLogs == 2);
    offer("numenhao", variants);
#endif
    // All three remain available at their actual scores (-8, -18, -28).
    // Each clears the complete original it precedes by four points.
    const std::vector<std::string> menu{originals[0], "", "你们好", "纠错 · nimenhao", originals[1], "",
        "你们号", "纠错 · nimehhao", originals[2], "", "你们哈", "纠错 · nimenha", originals[3], "",
        originals[4], "", originals[5], "", originals[6], ""};
    checkSlices(menu);
    // LC2 metadata shares the LC1 validation and scoring contract.
    originalMetadata[0] = "LC2:0:8:-2:phrase:2";
    metadata["nimenhao"] = "LC2:0:8:-2:phrase:3";
    offer("numenhao", variants);
    checkSlices(menu);
    CHECK(engine.candidateUsage(1, value.revision, 1, false) ==
        std::vector<std::string>({"numenhao", "你们好", "nimenhao", "1", "1", "nimenhao", "你们好", originals[0]}));
    CHECK(engine.candidateUsage(1, value.revision, 2, false) ==
        std::vector<std::string>({"numenhao", originals[1], "", "2", "1", "nimenhao", "你们好", originals[0]}));
    CHECK(engine.candidateUsageEnter(1, value.revision, 0) ==
        std::vector<std::string>({"numenhao", "numenhao", "", "-1", "1", "nimenhao", "你们好", originals[0]}));
    CHECK(value.labels == std::vector<std::string>({"1 ", "2 ", "3 "}) && value.highlighted == 0);
    CHECK(engine.action(1, value.revision - 1, 1, 1, "").gate == Stale && selectedInput.empty());
    value = engine.action(1, value.revision, 2, 1, "");
    CHECK(value.page == 1 && value.candidates == std::vector<std::string>({"你们号", originals[2], "你们哈"}));
    CHECK(value.preview == "你们号");
    CHECK(engine.candidateUsageKey(1, value.revision, '3', 0) ==
        std::vector<std::string>({"numenhao", "你们哈", "nimenha", "5", "1", "nimenhao", "你们好", originals[0]}));
    value = engine.key(1, '3', 0, false);
    CHECK(selectedInput == "nimenha" && f.selectedGlobal == 0);
    offer("numenhao", variants);
    value = engine.action(1, value.revision, 11, 4, "");
    CHECK(selectedInput == "numenhao" && f.selectedGlobal == 2);
    offer("numenhao", variants);
    value = engine.action(1, value.revision, 12, 8, "");
    CHECK(f.deletedGlobal == 5);
    offer("numenhao", variants);
    value = engine.action(1, value.revision, 12, 3, "");
    CHECK(f.deletedGlobal == 5); // A new synthetic word has no original deletion target.

    // A prefix-truncation explanation needs a small score margin to overtake the
    // original menu. With a 3-point penalty this fixture stays behind the -10 top.
    originals = savedOriginals;
    originalMetadata.assign(7, "LC1:0:8:-10");
    metadata = {{"nimenha", "LC1:0:7:-2"}};
    offer("nimenhao", "nimenha\t1");
    CHECK(value.candidates[0] == originals[0]);
    CHECK(engine.candidates(1, 7, 1) == std::vector<std::string>({"你们哈", "纠错 · nimenha"}));
    // Keep the truncation penalty observable with the new flip margin: the
    // penalized -11 score leads -13.5 by only 2.5, whereas dropping the penalty
    // would produce -8 and incorrectly overtake the complete original.
    originalMetadata.assign(7, "LC1:0:8:-13.5");
    offer("nimenhao", "nimenha\t1");
    CHECK(value.candidates[0] == originals[0]);
    CHECK(engine.candidates(1, 7, 1) == std::vector<std::string>({"你们哈", "纠错 · nimenha"}));
    originalMetadata.assign(7, "LC1:0:8:-14.001");
    offer("nimenhao", "nimenha\t1");
    CHECK(value.candidates[0] == "你们哈" && value.comments[0] == "纠错 · nimenha");
    resetScores();

    // A complete ASCII dictionary match is an explicit original path. It may
    // not be replaced by a Chinese correction, while the normal Chinese case
    // above still offers and ranks corrections.
    auto english = [&](const std::string& raw, const std::string& word) {
        originals = savedOriginals;
        originals[0] = word;
        originalMetadata.assign(7, "LC1:0:" + std::to_string(raw.size()) + ":-54");
        offer(raw, "nimenhao\t0"); // A higher-scored Chinese correction must not win.
        CHECK(value.candidates[0] == word && value.comments[0].empty());
        CHECK(engine.candidates(1, 0, 64).size() == originals.size() * 2);
    };
    english("github", "GitHub");
    CHECK(engine.candidateUsage(1, value.revision, 0, false) ==
        std::vector<std::string>({"github", "GitHub", "", "0", "0", "", "", "GitHub"}));
    english("githubpages", "GitHub Pages");
    english("githubcopilot", "GitHub Copilot");
    english("githubactions", "GitHub Actions");
    english("ios", "iOS");
    english("gists", "gists"); // Lowercase dictionary words also have genuine Phrase metadata.
    originalMetadata[0].clear();
    offer("gists", "nimenhao\t0");
    CHECK(value.candidates[0] == "gists" && value.candidates[1] == "你们好"); // Raw echo does not suppress correction.
    originalMetadata[0] = "LC1:0:2:-54";
    offer("gists", "nimenhao\t0");
    CHECK(value.candidates[0] == "你们好"); // A partial ASCII match does not gain protection.
    originalMetadata.assign(7, "LC1:0:6:-54");
    originals[0] = "普通首选";
    originals[1] = "GitHub";
    offer("github", "nimenhao\t0");
    CHECK(value.candidates[0] == "普通首选" && value.candidates[1] == "GitHub");
    CHECK(value.candidates[2] == "你们好"); // Lower matches are barriers, not a global correction veto.
    originals = savedOriginals;
    resetScores();

    // Complete originals keep their blind-choice priority for a tiny lead,
    // a sub-threshold lead, and the exact three-point boundary. The correction
    // remains selectable immediately after the protected original.
    for (const auto* topWeight : {"-8.001", "-10.999", "-11"}) {
        resetScores(); originalMetadata[0] = std::string("LC1:0:8:") + topWeight;
        offer("numenhao", "nimenhao\t1");
        CHECK(value.candidates == std::vector<std::string>({originals[0], "你们好", originals[1]}));
        CHECK(value.comments[0].empty() && value.comments[1] == "纠错 · nimenhao");
        CHECK(value.preview == originals[0]);
        value = engine.key(1, ' ', 0, false);
        CHECK(selectedInput == "numenhao" && f.selectedGlobal == 0);
        offer("numenhao", "nimenhao\t1");
        value = engine.key(1, '2', 0, false);
        CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 0);
    }
    // The margin protects lower complete originals too, not only Top-1.
    resetScores(); originalMetadata[1] = "LC1:0:8:-8.001";
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 4) == std::vector<std::string>({originals[0], "", originals[1], "",
        "你们好", "纠错 · nimenhao", originals[2], ""}));

    // Strong corrections can still lead, but even three strong variants may
    // insert only one item before each surviving original in a complete menu.
    for (const auto* topWeight : {"-40", "-1"}) {
        resetScores(); originalMetadata.assign(7, "LC1:0:8:-50");
        originalMetadata[0] = std::string("LC1:0:8:") + topWeight;
        offer("numenhao", variants);
        const bool correctionFirst = std::string(topWeight) == "-40";
        const std::vector<std::string> interleaved = correctionFirst ?
            std::vector<std::string>{"你们好", "纠错 · nimenhao", originals[0], "", "你们号", "纠错 · nimehhao",
                originals[1], "", "你们哈", "纠错 · nimenha", originals[2], "", originals[3], "",
                originals[4], "", originals[5], "", originals[6], ""} :
            std::vector<std::string>{originals[0], "", "你们好", "纠错 · nimenhao", originals[1], "",
                "你们号", "纠错 · nimehhao", originals[2], "", "你们哈", "纠错 · nimenha",
                originals[3], "", originals[4], "", originals[5], "", originals[6], ""};
        checkSlices(interleaved);
        CHECK(value.preview == (correctionFirst ? "你们好" : originals[0]));
        if (correctionFirst) {
            value = engine.action(1, value.revision, 11, 4, "");
            CHECK(selectedInput == "nimenha" && f.selectedGlobal == 0);
            offer("numenhao", variants);
            value = engine.action(1, value.revision, 11, 5, "");
            CHECK(selectedInput == "numenhao" && f.selectedGlobal == 2);
        }
    }
    // Text equality cannot turn prefix coverage into full coverage. Even when
    // the root context looks complete, LC1 prefix-only input keeps the old
    // aggressive rescue path, with all three corrections before the originals.
    resetScores(); originalMetadata.assign(7, "LC1:0:3:-1");
    offer("numenhao", variants);
    checkSlices({"你们好", "纠错 · nimenhao", "你们号", "纠错 · nimehhao", "你们哈", "纠错 · nimenha",
        originals[0], "", originals[1], "", originals[2], "", originals[3], "", originals[4], "",
        originals[5], "", originals[6], ""});
    CHECK(value.preview == "你们好");

    // Implicit adjacent-transposition cost is still one edit, so a clearly
    // stronger spelling wins without a frontend-supplied weighted cost.
    resetScores(); originalMetadata[0] = "LC1:0:8:-12";
    offer("nimnehao", "nimenhao");
    CHECK(value.candidates[0] == "你们好" && value.preview == "你们好");
    value = engine.key(1, ' ', 0, false);
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 0);

    // The best correction can win first once it clears the new margin.
    // Space and numeric selection must use the displayed menu, and the preview
    // must follow its new first candidate.
    resetScores(); originalMetadata[0] = "LC1:0:8:-12";
    offer("numenhao", variants);
    CHECK(value.candidates[0] == "你们好" && value.preview == "你们好");
    value = engine.key(1, ' ', 0, false);
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 0);
    offer("numenhao", variants);
    value = engine.key(1, '2', 0, false);
    CHECK(selectedInput == "numenhao" && f.selectedGlobal == 0);
    // Exact ties also favor the zero-edit original.
    originalMetadata[0] = "LC1:0:8:-8";
    offer("numenhao", variants);
    CHECK(value.candidates[0] == originals[0] && value.candidates[1] == "你们好");
    for (auto& item : originalMetadata) item = "LC1:0:8:-1";
    offer("numenhao", variants);
    CHECK(value.candidates == std::vector<std::string>(originals.begin(), originals.begin() + 3));
    CHECK(engine.candidates(1, 7, 3) == std::vector<std::string>({"你们好", "纠错 · nimenhao",
        "你们号", "纠错 · nimehhao", "你们哈", "纠错 · nimenha"}));

    // A short native menu still admits up to three competing corrections.
    originals.resize(1); originalMetadata.resize(1);
    offer("numenhao", variants);
    checkSlices({originals[0], "", "你们好", "纠错 · nimenhao", "你们号", "纠错 · nimehhao", "你们哈", "纠错 · nimenha"});
    resetScores();
    // Preserve native original ordering even if a schema's scores are not monotone.
    originalMetadata[1] = "LC1:0:8:-1";
    offer("numenhao", variants);
    CHECK(engine.candidates(1, 0, 5) == std::vector<std::string>({originals[0], "", originals[1], "",
        "你们好", "纠错 · nimenhao", originals[2], "", "你们号", "纠错 · nimehhao"}));

    // A same-text promotion must not remove a complete original first and
    // thereby evade the insertion margin. Keep its original spelling/comment.
    for (int slot : {0, 1, 3}) {
        resetScores(); originals[slot] = "你们好"; originalMetadata[slot] = "LC1:0:8:-8.001";
        offer("numenhao", "nimenhao\t1");
        std::vector<std::string> unchanged;
        for (const auto& word : originals) unchanged.insert(unchanged.end(), {word, ""});
        checkSlices(unchanged);
        CHECK(value.comments == std::vector<std::string>(3, ""));
    }
    resetScores(); originals[0] = "你们好"; originalMetadata[0] = "LC1:0:8:-12";
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == "你们好" && value.comments[0] == "纠错 · nimenhao");
    value = engine.key(1, ' ', 0, false);
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 0);

    // Same-text originals compete at zero edit cost. A complete duplicate wins
    // normally; a partial duplicate is replaced and selected by recomposition.
    resetScores(); originals[3] = "你们好"; originals[5] = "你们号";
    originalMetadata[3] = "LC1:0:3:-1"; originalMetadata[5] = "LC1:0:3:-1";
    offer("numenhao", variants);
    const std::vector<std::string> promoted{originals[0], "", "你们好", "纠错 · nimenhao", originals[1], "",
        "你们号", "纠错 · nimehhao", originals[2], "", "你们哈", "纠错 · nimenha", originals[4], "", originals[6], ""};
    checkSlices(promoted);
    value = engine.action(1, value.revision, 11, 1, "");
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 0);
    offer("numenhao", variants);
    value = engine.action(1, value.revision, 11, 7, "");
    CHECK(selectedInput == "numenhao" && f.selectedGlobal == 6);
    offer("numenhao", variants);
    value = engine.action(1, value.revision, 12, 3, "");
    CHECK(f.deletedGlobal == 5 && inputs[7] == "numenhao");
    offer("numenhao", variants);
    originals[3] = "已经变化";
    const auto previousSelection = f.selectedGlobal;
    value = engine.action(1, value.revision, 1, 1, "");
    CHECK(f.selectedGlobal == previousSelection && inputs[7] == "numenhao");
    for (int slot : {0, 1, 3}) {
        resetScores(); originals[slot] = "你们好"; originalMetadata[slot] = "LC1:0:8:-1";
        offer("numenhao", "nimenhao");
        CHECK(engine.candidates(1, 0, 64).size() == originals.size() * 2);
        CHECK(value.comments == std::vector<std::string>(3, ""));
    }
    resetScores(); originals[0] = "你们好"; originalMetadata[0] = "LC1:0:3:-1";
    offer("numenhao", "nimenhao");
    CHECK(value.candidates[0] == "你们好" && value.comments[0] == "纠错 · nimenhao");
    value = engine.key(1, ' ', 0, false);
    CHECK(selectedInput == "nimenhao");

    resetScores();
    // Malformed or absent metadata must never create an arbitrary insertion.
    for (const auto& invalid : {"LC1:1:8:-1", "LC1:0:7:-1", "LC1:0:8:nan", "LC1:0:8:1", "LC1:0:8:-1 trailing",
        "LC2:0:8:-1", "LC2:0:8:-1:phrase", "LC2:0:8:-1:phrase:2:extra", "LC2:0:8:-1:phrase:x", ""}) {
        metadata["nimenhao"] = invalid;
        offer("numenhao", "nimenhao");
        CHECK(value.candidates[1] == originals[1] && value.comments[1].empty());
    }
    resetScores(); originalMetadata.clear();
    offer("numenhao", variants);
    CHECK(value.candidates == std::vector<std::string>(originals.begin(), originals.begin() + 3));
    resetScores();
    // Weighted keyboard evidence and later, better explanations of the same word survive.
    // Costs sit at or below the full-pinyin 2.0 cap while keeping the same
    // score gap (-16 - 6*1.375 = -24.25 vs -14 - 6*1.875 = -25.25).
    metadata["nimenhao"] = "LC1:0:8:-16"; metadata["nimenha"] = "LC1:0:7:-14";
    offer("numenhao", "nimenha\t1.875\nnimenhao\t1.375");
    CHECK(engine.candidates(1, 3, 3) == std::vector<std::string>({"你们好", "纠错 · nimenhao", originals[3], "",
        "你们哈", "纠错 · nimenha"}));
    for (const auto& invalid : {"nan", "inf", "-1", "101", "1 trailing", "1\t2", ""}) {
        offer("numenhao", std::string("nimenha\t") + invalid + "\nnimenhao\t1.375");
        CHECK(engine.candidates(1, 3, 2) == std::vector<std::string>({"你们好", "纠错 · nimenhao", originals[3], ""}));
    }
    resetScores(); decoded["nimenba"] = "你们好"; metadata["nimenba"] = "LC1:0:7:0";
    offer("numenhao", variants);
    CHECK(value.comments[1] == "纠错 · nimenba");
    value = engine.action(1, value.revision, 11, 1, "");
    CHECK(selectedInput == "nimenba");
    decoded["nimenba"] = "你们吧";

    // double_pinyin_shoudao is supported by Kotlin PinyinCorrection and must also
    // be accepted by the native correction gate.
    resetScores();
    currentSchema = "double_pinyin_shoudao";
    originalMetadata.assign(7, "LC1:0:8:-12");
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == "你们好" && value.comments[0] == "纠错 · nimenhao");
    currentSchema = "lince";

    // Full pinyin skips variants above editCost 2.0 before probing; the exact
    // boundary 2.0 is still probed.
    resetScores();
    offer("numenhao", "nimenhao\t2.001");
    CHECK(inputs[static_cast<RimeSessionId>(6 + f.created)] == "numenhao"); // set_input never saw the variant
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(engine.candidates(1, 0, 64).size() == originals.size() * 2);
    resetScores();
    offer("numenhao", "nimenhao\t2");
    CHECK(inputs[static_cast<RimeSessionId>(6 + f.created)] == "nimenhao");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(engine.candidates(1, 2, 1) == std::vector<std::string>({"你们好", "纠错 · nimenhao"}));

    // Double-pinyin single-key deletion (3.0) and insertion (3.5) stay above the
    // full-pinyin 2.0 cap and must still be probed for every double-pinyin schema.
    for (const auto* schema : {"double_pinyin", "double_pinyin_flypy", "double_pinyin_shoudao"}) {
        currentSchema = schema;
        for (const auto* cost : {"3.0", "3.5"}) {
            resetScores();
            offer("numenhao", std::string("nimenhao\t") + cost);
            CHECK(value.candidates[0] == originals[0] && value.candidates[1] == originals[1]);
            CHECK(engine.candidates(1, 3, 1) == std::vector<std::string>({"你们好", "纠错 · nimenhao"}));
            CHECK(engine.correctionDiagnostics().variantsTried == 1);
        }
    }
    currentSchema = "lince";

    // The 24ms variant-probing budget must not be exhausted by the original probe.
    resetScores();
    originalMetadata.assign(7, "LC1:0:8:-12");
    slowOriginalProbe = true;
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == "你们好" && value.comments[0] == "纠错 · nimenhao");
    resetScores();
    // Incomplete raw spelling can be corrected, but failed real recomposition restores it.
    originalMetadata.assign(7, "LC1:0:1:-1");
    offer("wijinyianqulebeijinf", "wojintianqulebeijing\t1");
    CHECK(value.candidates[0] == "我今天去了北京");
    rejectSelection = true;
    value = engine.action(1, value.revision, 1, 0, "");
    CHECK(inputs[7] == "wijinyianqulebeijinf");
    rejectSelection = false;
    resetScores(); offer("numenhao", variants);
    value = engine.action(1, value.revision, 20, 0, "");
    CHECK(value.candidates[1] == originals[1]);
    const int created = f.created;
    confirmedPrefix = true;
    value = engine.action(1, value.revision, 19, 0, "nimenhao");
    CHECK(f.created == created && value.candidates[1] == originals[1]);
    confirmedPrefix = false; middleCaret = true;
    value = engine.action(1, value.revision, 19, 0, "nimenhao");
    CHECK(f.created == created && value.candidates[1] == originals[1]);
    middleCaret = false; options[7]["private_mode"] = true;
    value = engine.action(1, value.revision, 19, 0, "nimenhao");
    CHECK(f.created == created && value.candidates[1] == originals[1]);

    // K=2 variant probing: each probe reads the top two native candidates. A
    // slot-1 complete Chinese word pays the fixed rank-2 penalty and stays
    // behind original[0] even when slot 0 is a prefix, non-Chinese echo, or
    // invalid metadata.
    options[7]["private_mode"] = false;
    resetScores();
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 4) == std::vector<std::string>({originals[0], "", originals[1], "",
        "你们好", "纠错 · nimenhao", originals[2], ""}));
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(engine.correctionDiagnostics().secondaryHits == 1);
    CHECK(!engine.correctionDiagnostics().budgetExhausted);
    resetScores();
    multiMenus["nimenhao"] = {{"abc", "LC1:0:8:-2"}, {"你们好", "LC1:0:8:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 4) == std::vector<std::string>({originals[0], "", originals[1], "",
        "你们好", "纠错 · nimenhao", originals[2], ""}));
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    resetScores();
    multiMenus["nimenhao"] = {{"坏词", "LC1:0:9:-2"}, {"你们好", "LC1:0:8:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 4) == std::vector<std::string>({originals[0], "", originals[1], "",
        "你们好", "纠错 · nimenhao", originals[2], ""}));
    resetScores();
    // Only the first two native candidates are read; a third slot is never probed.
    multiMenus["nimenhao"] = {{"前缀甲", "LC1:0:7:-2"}, {"前缀乙", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == originals[0] && value.candidates[1] == originals[1]);
    CHECK(engine.correctionDiagnostics().secondaryHits == 0);
    CHECK(engine.candidates(1, 0, 64).size() == originals.size() * 2);
    resetScores();
    // Duplicate text in slot 1 is read too. Its penalized score (-10) beats slot
    // 0's -11 and replaces it; the correction still lands before original[2].
    multiMenus["nimenhao"] = {{"你们好", "LC1:0:8:-5"}, {"你们好", "LC1:0:8:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates == std::vector<std::string>({originals[0], originals[1], "你们好"}));
    CHECK(value.comments[2] == "纠错 · nimenhao");
    CHECK(engine.correctionDiagnostics().secondaryHits == 1);

    // Replay verifies the real session's probed candidate and commit preview
    // before selecting the correction.
    resetScores();
    multiMenus["nimenhao"] = {{"你们好", "LC1:0:8:-2"}, {"前缀词", "LC1:0:7:-2"}};
    realMenus["nimenhao"] = multiMenus["nimenhao"];
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[1] == "你们好");
    selectedInput.clear();
    f.selectedGlobal = -1;
    value = engine.action(1, value.revision, 11, 1, "");
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 0);
    CHECK(inputs[7] == "nimenhao");

    // Replay must not select a wrong item when the real session holds neither
    // probed slot of the correction.
    resetScores();
    multiMenus["nimenhao"] = {{"你们好", "LC1:0:8:-2"}, {"前缀词", "LC1:0:7:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[1] == "你们好");
    realMenus["nimenhao"] = {{"别的词", ""}, {"另一个", ""}};
    selectedInput.clear();
    f.selectedGlobal = -1;
    value = engine.action(1, value.revision, 11, 1, "");
    CHECK(selectedInput.empty() && f.selectedGlobal == static_cast<size_t>(-1));
    CHECK(inputs[7] == "numenhao");

    // A slot-0 replay also requires the commit preview to agree.
    resetScores();
    offer("numenhao", "nimenhao\t1");
    realMenus["nimenhao"] = {{"你们好", ""}};
    previewOverrides["nimenhao"] = "别的词";
    selectedInput.clear();
    f.selectedGlobal = -1;
    value = engine.action(1, value.revision, 11, 1, "");
    CHECK(selectedInput.empty() && f.selectedGlobal == static_cast<size_t>(-1));
    CHECK(inputs[7] == "numenhao");

    // Rank-2 pays the fixed 2.0 penalty before competition. With original[0] at
    // -11 and original[1] at -13 (flip margin 3), a weight of -3 scores -9 as a
    // primary and -11 as a rank-2; only the primary clears original[1].
    resetScores();
    originalMetadata[0] = "LC1:0:8:-11";
    originalMetadata[1] = "LC1:0:8:-13";
    multiMenus["nimenhao"] = {{"你们好", "LC1:0:8:-3"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 4) == std::vector<std::string>({originals[0], "", "你们好",
        "纠错 · nimenhao", originals[1], "", originals[2], ""}));
    resetScores();
    originalMetadata[0] = "LC1:0:8:-11";
    originalMetadata[1] = "LC1:0:8:-13";
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-3"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 4) == std::vector<std::string>({originals[0], "", originals[1], "",
        "你们好", "纠错 · nimenhao", originals[2], ""}));

    // A rank-2 candidate can outscore original[0] by a wide margin but still
    // never occupies the top menu slot or displaces original[0].
    resetScores();
    originalMetadata.assign(7, "LC1:0:8:-50");
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:0"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == originals[0] && value.comments[0].empty());
    CHECK(value.preview == originals[0]);
    CHECK(engine.candidates(1, 0, 2) == std::vector<std::string>({originals[0], "", "你们好", "纠错 · nimenhao"}));

    // Rank-2 text identical to original[0] is skipped outright, even with a
    // higher weight and a low original weight (no same-text promotion).
    resetScores();
    originals[0] = "你们好";
    originalMetadata.assign(7, "LC1:0:8:-50");
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:0"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == originals[0] && value.comments[0].empty());
    CHECK(engine.candidates(1, 0, 64).size() == originals.size() * 2);

    // Same-spelling ordering keeps the primary ahead of rank-2 even when the
    // rank-2 raw weight would otherwise give a higher penalized score.
    resetScores();
    originalMetadata[0] = "LC1:0:8:-11";
    originalMetadata[1] = "LC1:0:8:-50";
    multiMenus["nimenhao"] = {{"你们好", "LC1:0:8:-10"}, {"你们吗", "LC1:0:8:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 4) == std::vector<std::string>({originals[0], "", "你们好",
        "纠错 · nimenhao", originals[1], "", "你们吗", "纠错 · nimenhao"}));
    CHECK(engine.correctionDiagnostics().secondaryHits == 1);

    // Cross-spelling dedupe keeps the higher score and prefers a primary on an
    // exact tie; the surviving primary may lead the menu while rank-2 may not.
    for (const char* order : {"nimenhao\t1\nnimehhao\t1", "nimehhao\t1\nnimenhao\t1"}) {
        resetScores();
        originalMetadata.assign(7, "LC1:0:8:-100");
        multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
        multiMenus["nimehhao"] = {{"你们好", "LC1:0:8:-4"}};
        offer("numenhao", order);
        CHECK(engine.candidates(1, 0, 1) == std::vector<std::string>({"你们好", "纠错 · nimehhao"}));
    }

    // Replay scans the K=2 window: a rank-2 target at real menu index 1 is
    // accepted when it lies inside the live menu's candidate count.
    resetScores();
    originalMetadata.assign(7, "LC1:0:8:-50");
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
    realMenus["nimenhao"] = {{"其它词", ""}, {"你们好", ""}};
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(1, 0, 2) == std::vector<std::string>({originals[0], "", "你们好", "纠错 · nimenhao"}));
    selectedInput.clear();
    f.selectedGlobal = 999;
    value = engine.action(1, value.revision, 11, 1, "");
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 1);
    CHECK(inputs[7] == "nimenhao");

    // A rank-2 target matched in the scan window is selected even when the live
    // context reports a shorter current-page candidate count; select_candidate
    // resolves the global index across pages. A rejected selection still restores.
    resetScores();
    originalMetadata.assign(7, "LC1:0:8:-50");
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
    realMenus["nimenhao"] = {{"其它词", ""}, {"你们好", ""}};
    offer("numenhao", "nimenhao\t1");
    selectedInput.clear();
    f.selectedGlobal = 999;
    shortRealMenu = true;
    value = engine.action(1, value.revision, 11, 1, "");
    shortRealMenu = false;
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 1);
    CHECK(inputs[7] == "nimenhao");

    // Failure in api_->select_candidate restores the original input and selects nothing.
    resetScores();
    originalMetadata.assign(7, "LC1:0:8:-50");
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
    realMenus["nimenhao"] = {{"其它词", ""}, {"你们好", ""}};
    offer("numenhao", "nimenhao\t1");
    selectedInput.clear();
    f.selectedGlobal = 999;
    rejectSelection = true;
    value = engine.action(1, value.revision, 11, 1, "");
    rejectSelection = false;
    CHECK(inputs[7] == "numenhao" && EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    CHECK(f.selectedGlobal == 1);

    // A missing rank-2 target restores the original input and selects nothing.
    resetScores();
    originalMetadata.assign(7, "LC1:0:8:-50");
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
    realMenus["nimenhao"] = {{"其它词", ""}, {"别的词", ""}};
    offer("numenhao", "nimenhao\t1");
    selectedInput.clear();
    f.selectedGlobal = 999;
    value = engine.action(1, value.revision, 11, 1, "");
    CHECK(selectedInput.empty() && f.selectedGlobal == 999);
    CHECK(inputs[7] == "numenhao");

    // A broken whole-composition replay restores the original input safely.
    resetScores();
    originalMetadata.assign(7, "LC1:0:8:-50");
    multiMenus["nimenhao"] = {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}};
    realMenus["nimenhao"] = {{"其它词", ""}, {"你们好", ""}};
    offer("numenhao", "nimenhao\t1");
    selectedInput.clear();
    f.selectedGlobal = 999;
    confirmedPrefix = true;
    value = engine.action(1, value.revision, 11, 1, "");
    confirmedPrefix = false;
    CHECK(selectedInput.empty() && f.selectedGlobal == 999);
    CHECK(inputs[7] == "numenhao");

    // A successful build records the K=2 scan width; clearCorrection resets it to 1.
    resetScores();
    multiMenus["nimenhao"] = {{"你们好", "LC1:0:8:-2"}};
    offer("numenhao", "nimenhao\t1");
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 2);
    value = engine.action(1, value.revision, 20, 0, "");
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    value = engine.action(1, value.revision, 19, 0, "");
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    engine.stop();
}
struct ScoredFakeCandidate {
    std::string spelling, text;
    double total = 0.0, dictionary = 0.0, grammar = 0.0, spellingCost = 0.0;
    uint32_t flags = 0;
};
std::vector<ScoredFakeCandidate> scoredFakeCandidates;
uint32_t scoredFakeGrammarActive = 0, scoredFakeExpansions = 0, scoredFakeBudgetExhausted = 0;

struct ScoredFakeBindingState {
    uint32_t abi = LINCE_SCORED_DECODE_ABI_VERSION;
    bool omitAbi = false, omitQuery = false, omitFree = false;
    int resolverCalls = 0, abiCalls = 0, queryCalls = 0, freeCalls = 0;
    int32_t returnStatus = LINCE_SCORED_STATUS_OK;
    bool throwQuery = false, returnMismatch = false;
    uintptr_t lastSession = 0;
    uint32_t lastFlags = 0, lastRawLen = 0, lastKeyCount = 0, lastKeyCandidateCount = 0;
    uint32_t lastMaxSpellings = 0, lastMaxSentences = 0, lastBeamWidth = 0, lastBudgetMs = 0;
    std::string lastRaw;
    std::vector<uint32_t> lastKeyOffsets;
    std::vector<uint8_t> lastKeyChars;
    std::vector<double> lastKeyCosts;
    std::vector<uint32_t> lastKeyFlags;
    double lastEditCosts[5] = {};
    void reset() {
        abi = LINCE_SCORED_DECODE_ABI_VERSION;
        omitAbi = omitQuery = omitFree = false;
        resolverCalls = abiCalls = queryCalls = freeCalls = 0;
        returnStatus = LINCE_SCORED_STATUS_OK;
        throwQuery = returnMismatch = false;
        clearCapture();
    }
    void clearCapture() {
        lastSession = 0;
        lastFlags = lastRawLen = lastKeyCount = lastKeyCandidateCount = 0;
        lastMaxSpellings = lastMaxSentences = lastBeamWidth = lastBudgetMs = 0;
        lastRaw.clear();
        lastKeyOffsets.clear();
        lastKeyChars.clear();
        lastKeyCosts.clear();
        lastKeyFlags.clear();
        for (double& value : lastEditCosts) value = 0.0;
    }
};
ScoredFakeBindingState scoredFakeA, scoredFakeB;

void scoredFakeFillResult(const lince_scored_query_v1* query, lince_scored_result_v1* result) {
    *result = LINCE_SCORED_RESULT_V1_INIT;
    result->grammar_active = scoredFakeGrammarActive;
    result->budget_exhausted = scoredFakeBudgetExhausted;
    result->expansions = scoredFakeExpansions;
    result->elapsed_us = 42;
    result->candidate_stride = sizeof(lince_scored_candidate_v1);
    std::string blob;
    std::vector<lince_scored_candidate_v1> items;
    for (const auto& candidate : scoredFakeCandidates) {
        lince_scored_candidate_v1 item{};
        item.spelling_off = static_cast<uint32_t>(blob.size());
        item.spelling_len = static_cast<uint32_t>(candidate.spelling.size());
        blob += candidate.spelling;
        item.text_off = static_cast<uint32_t>(blob.size());
        item.text_len = static_cast<uint32_t>(candidate.text.size());
        blob += candidate.text;
        item.covered_len = query->raw_len;
        item.flags = candidate.flags;
        item.total_weight = candidate.total;
        item.dictionary_weight = candidate.dictionary;
        item.grammar_weight = candidate.grammar;
        item.spelling_cost = candidate.spellingCost;
        items.push_back(item);
    }
    if (!items.empty()) {
        auto* copy = static_cast<lince_scored_candidate_v1*>(
            std::malloc(sizeof(lince_scored_candidate_v1) * items.size()));
        if (!copy) throw std::bad_alloc();
        std::memcpy(copy, items.data(), sizeof(lince_scored_candidate_v1) * items.size());
        result->candidates = copy;
        result->candidate_count = static_cast<uint32_t>(items.size());
    }
    if (!blob.empty()) {
        auto* copy = static_cast<char*>(std::malloc(blob.size()));
        if (!copy) throw std::bad_alloc();
        std::memcpy(copy, blob.data(), blob.size());
        result->strings = copy;
        result->strings_bytes = static_cast<uint32_t>(blob.size());
    }
}

int32_t scoredFakeQueryImpl(ScoredFakeBindingState& state, const lince_scored_query_v1* query,
                            lince_scored_result_v1* result) {
    ++state.queryCalls;
    state.clearCapture();
    if (query) {
        state.lastSession = query->session;
        state.lastFlags = query->flags;
        state.lastRawLen = query->raw_len;
        state.lastKeyCount = query->key_count;
        state.lastKeyCandidateCount = query->key_candidate_count;
        state.lastMaxSpellings = query->max_spellings;
        state.lastMaxSentences = query->max_sentences;
        state.lastBeamWidth = query->beam_width;
        state.lastBudgetMs = query->budget_ms;
        state.lastEditCosts[0] = query->edit_cost_duplicate;
        state.lastEditCosts[1] = query->edit_cost_deletion;
        state.lastEditCosts[2] = query->edit_cost_insertion;
        state.lastEditCosts[3] = query->edit_cost_nearby_deletion;
        state.lastEditCosts[4] = query->edit_cost_transposition;
        if (query->raw && query->raw_len <= LINCE_SCORED_MAX_RAW_LEN)
            state.lastRaw.assign(query->raw, query->raw_len);
        if (query->key_offsets && query->key_count <= LINCE_SCORED_MAX_KEYS)
            state.lastKeyOffsets.assign(query->key_offsets, query->key_offsets + query->key_count + 1);
        if (query->key_chars && query->key_candidate_count <= LINCE_SCORED_MAX_KEY_CANDIDATES)
            state.lastKeyChars.assign(query->key_chars, query->key_chars + query->key_candidate_count);
        if (query->key_costs && query->key_candidate_count <= LINCE_SCORED_MAX_KEY_CANDIDATES)
            state.lastKeyCosts.assign(query->key_costs, query->key_costs + query->key_candidate_count);
        if (query->key_flags && query->key_candidate_count <= LINCE_SCORED_MAX_KEY_CANDIDATES)
            state.lastKeyFlags.assign(query->key_flags, query->key_flags + query->key_candidate_count);
    }
    if (state.throwQuery) throw std::runtime_error("fake scored query failure");
    if (!query || !result) return LINCE_SCORED_STATUS_INVALID_ARGUMENT;
    scoredFakeFillResult(query, result);
    result->status = state.returnStatus;
    return state.returnMismatch ? LINCE_SCORED_STATUS_OK : state.returnStatus;
}

void scoredFakeFreeImpl(ScoredFakeBindingState& state, lince_scored_result_v1* result) {
    ++state.freeCalls;
    if (!result) return;
    std::free(const_cast<char*>(result->strings));
    std::free(const_cast<lince_scored_candidate_v1*>(result->candidates));
    result->strings = nullptr;
    result->candidates = nullptr;
    result->strings_bytes = 0;
    result->candidate_count = 0;
}

uint32_t scoredFakeAbiImpl(ScoredFakeBindingState& state) {
    ++state.abiCalls;
    return state.abi;
}

uint32_t scoredFakeAbiA() { return scoredFakeAbiImpl(scoredFakeA); }
uint32_t scoredFakeAbiB() { return scoredFakeAbiImpl(scoredFakeB); }
int32_t scoredFakeQueryA(const lince_scored_query_v1* query, lince_scored_result_v1* result) {
    return scoredFakeQueryImpl(scoredFakeA, query, result);
}
int32_t scoredFakeQueryB(const lince_scored_query_v1* query, lince_scored_result_v1* result) {
    return scoredFakeQueryImpl(scoredFakeB, query, result);
}
void scoredFakeFreeA(lince_scored_result_v1* result) { scoredFakeFreeImpl(scoredFakeA, result); }
void scoredFakeFreeB(lince_scored_result_v1* result) { scoredFakeFreeImpl(scoredFakeB, result); }

ScoredDecodeApi scoredFakeResolveImpl(ScoredFakeBindingState& state, bool primary) {
    ++state.resolverCalls;
    ScoredDecodeApi api{};
    if (!state.omitAbi) api.abi_version = primary ? &scoredFakeAbiA : &scoredFakeAbiB;
    if (!state.omitQuery) api.query = primary ? &scoredFakeQueryA : &scoredFakeQueryB;
    if (!state.omitFree) api.free_result = primary ? &scoredFakeFreeA : &scoredFakeFreeB;
    return api;
}
ScoredDecodeApi scoredFakeResolveA() { return scoredFakeResolveImpl(scoredFakeA, true); }
ScoredDecodeApi scoredFakeResolveB() { return scoredFakeResolveImpl(scoredFakeB, false); }

uint64_t scoredLmFixtureChecksum(const std::vector<uint8_t>& data) {
    uint64_t value = 1469598103934665603ull;
    for (const uint8_t byte : data) { value ^= byte; value *= 1099511628211ull; }
    return value;
}

// Deterministic zero-weight RLU1 fixture: every head logit equals the per-token bias,
// so scores are exactly -n*log(5483) when the bias map is empty. Only test code builds it.
std::vector<uint8_t> scoredLmFixtureBlob(const std::vector<uint32_t>& codepoints,
                                         const std::map<uint32_t, float>& headBias) {
    constexpr uint32_t hidden = 256, layers = 3, vocab = 5483, input = 768;
    std::vector<uint8_t> payload;
    const auto appendZeros = [&](size_t count) { payload.resize(payload.size() + count); };
    const auto appendF32 = [&](float value) {
        const size_t offset = payload.size();
        payload.resize(offset + 4);
        std::memcpy(payload.data() + offset, &value, 4);
    };
    const auto appendI32 = [&](int32_t value) {
        const size_t offset = payload.size();
        payload.resize(offset + 4);
        std::memcpy(payload.data() + offset, &value, 4);
    };
    const auto appendU32 = [&](uint32_t value) {
        const size_t offset = payload.size();
        payload.resize(offset + 4);
        std::memcpy(payload.data() + offset, &value, 4);
    };
    appendZeros(static_cast<size_t>(vocab) * hidden);
    auto entries = codepoints;
    std::sort(entries.begin(), entries.end());
    entries.erase(std::unique(entries.begin(), entries.end()), entries.end());
    for (const uint32_t cp : entries) appendU32(cp);
    for (size_t i = 0; i < entries.size(); ++i) appendU32(static_cast<uint32_t>(3 + i));
    const auto appendWeight = [&](uint32_t outputs, bool head) {
        appendZeros(static_cast<size_t>(outputs) * hidden);
        for (uint32_t j = 0; j < outputs; ++j) appendF32(1.0f);
        for (uint32_t j = 0; j < outputs; ++j) {
            const auto found = head ? headBias.find(j) : headBias.end();
            appendF32(found == headBias.end() ? 0.0f : found->second);
        }
        for (uint32_t j = 0; j < outputs; ++j) appendI32(0);
    };
    appendWeight(input, false);
    for (uint32_t layer = 0; layer < layers; ++layer) {
        if (layer > 0) appendWeight(input, false);
        appendWeight(input, false);
    }
    appendWeight(vocab, true);

    std::vector<uint8_t> header(64, 0);
    const auto setU32 = [&](size_t offset, uint32_t value) {
        std::memcpy(header.data() + offset, &value, 4);
    };
    const auto setU64 = [&](size_t offset, uint64_t value) {
        std::memcpy(header.data() + offset, &value, 8);
    };
    std::memcpy(header.data(), "RLU1", 4);
    setU32(4, 1); setU32(8, hidden); setU32(12, layers); setU32(16, vocab);
    setU32(20, input); setU32(24, 129);
    setU32(28, static_cast<uint32_t>(entries.size()));
    setU64(40, header.size() + payload.size());
    setU64(48, scoredLmFixtureChecksum(payload));
    const float embScale = 1.0f;
    std::memcpy(header.data() + 56, &embScale, 4);
    std::vector<uint8_t> blob = header;
    blob.insert(blob.end(), payload.begin(), payload.end());
    return blob;
}

void testScoredLmContract() {
    TemporaryDirectory dir;
    const auto good = dir.path() / "u1-good.bin";
    const auto missing = dir.path() / "u1-missing.bin";
    const auto malformed = dir.path() / "u1-malformed.bin";
    const auto corrupt = dir.path() / "u1-corrupt.bin";
    const auto blob = scoredLmFixtureBlob({0x4F60, 0x4EEC, 0x597D}, {});
    {
        std::ofstream(good, std::ios::binary).write(
            reinterpret_cast<const char*>(blob.data()), static_cast<std::streamsize>(blob.size()));
        std::ofstream(malformed, std::ios::binary) << "RLU1";
        auto damaged = blob;
        damaged.back() ^= 0x5A;
        std::ofstream(corrupt, std::ios::binary).write(
            reinterpret_cast<const char*>(damaged.data()), static_cast<std::streamsize>(damaged.size()));
    }
    direct_rime::ScoredLm empty;
    std::vector<double> scores;
    CHECK(empty.scoreTexts({"你好"}, 20, scores) == direct_rime::ScoredLmScoreNotLoaded);
    empty.configure(false, "");
    CHECK(!empty.enabled() && !empty.loaded());
    CHECK(empty.stats().loadReason == direct_rime::ScoredLmLoadDisabled);
    empty.configure(true, missing.string());
    CHECK(!empty.loaded() && empty.stats().loadReason == direct_rime::ScoredLmLoadMissing);
    empty.configure(true, malformed.string());
    CHECK(!empty.loaded() && empty.stats().loadReason == direct_rime::ScoredLmLoadMalformed);
    empty.configure(true, corrupt.string());
    CHECK(!empty.loaded() && empty.stats().loadReason == direct_rime::ScoredLmLoadChecksum);
    empty.configure(true, good.string());
    CHECK(empty.loaded() && empty.stats().loadReason == direct_rime::ScoredLmLoadOk);
    CHECK(empty.stats().modelBytes == static_cast<int64_t>(blob.size()));
    CHECK(empty.scoreTexts({"你好"}, 20, scores) == direct_rime::ScoredLmScoreOk);
    CHECK(scores.size() == 1);
    const double expected = -2.0 * std::log(5483.0);
    CHECK(std::fabs(scores[0] - expected) < 1e-3);
    CHECK(empty.stats().lastTexts == 1 && empty.stats().lastNodes >= 3);
    CHECK(empty.scoreTexts({"你好"}, 0, scores) == direct_rime::ScoredLmScoreBudget);
    CHECK(empty.scoreTexts({std::string(1, static_cast<char>(0xFF))}, 20, scores) ==
          direct_rime::ScoredLmScoreInvalid);
    CHECK(empty.scoreTexts({}, 20, scores) == direct_rime::ScoredLmScoreOk && scores.empty());
    const auto statsArray = direct_rime::scoredLmStatsArray(empty.stats());
    CHECK(statsArray.size() == 16 && statsArray[1] == 1 && statsArray[3] ==
          static_cast<int64_t>(blob.size()));
    // Reloading the same path reuses the buffer; a different path reloads.
    empty.configure(true, good.string());
    CHECK(empty.stats().loadUs == 0 && empty.loaded());
    // U1 anchoring, Phrase preservation, edit term and range fallback.
    {
        std::vector<direct_rime::ScoredLmCandidate> candidates = {
            {.totalWeight = -2.0, .dictionaryWeight = -1.0, .grammarWeight = -1.0, .spellingCost = 0.0},
            {.totalWeight = -2.0, .dictionaryWeight = -1.0, .grammarWeight = -1.0, .spellingCost = 0.5},
            {.totalWeight = -1.5, .dictionaryWeight = -1.5, .grammarWeight = 0.0, .spellingCost = 0.0},
        };
        std::vector<double> scores = {0.0, 2.0, 100.0};
        std::vector<double> totals;
        CHECK(direct_rime::unifiedTotals(candidates, scores, totals));
        CHECK(totals.size() == 3);
        // Sentence grammar stays mean-preserving (-1 each); Phrase keeps dictionary exactly.
        CHECK(std::fabs(totals[0] - (-2.1)) < 1e-9);
        CHECK(std::fabs(totals[1] - (-2.15)) < 1e-9);
        CHECK(std::fabs(totals[2] - (-1.5)) < 1e-9);
        CHECK(totals[0] <= 0.0 && totals[1] <= 0.0 && totals[2] <= 0.0);
        // A Phrase candidate ignores its LM score; a Sentence score must be finite.
        scores[2] = std::numeric_limits<double>::quiet_NaN();
        CHECK(direct_rime::unifiedTotals(candidates, scores, totals));
        scores[2] = 0.0;
        scores[0] = std::numeric_limits<double>::quiet_NaN();
        CHECK(!direct_rime::unifiedTotals(candidates, scores, totals));
        scores[0] = 0.0;
        candidates[0].totalWeight = std::numeric_limits<double>::infinity();
        CHECK(!direct_rime::unifiedTotals(candidates, scores, totals));
        candidates[0].totalWeight = -2.0;
        // A positive total after anchoring uses the original total fallback, never crashes.
        candidates[0] = {.totalWeight = -0.001, .dictionaryWeight = -0.001,
                         .grammarWeight = -0.001, .spellingCost = 0.0};
        candidates[1] = {.totalWeight = -3.0, .dictionaryWeight = -1.0,
                         .grammarWeight = -2.0, .spellingCost = 0.0};
        scores = {-100.0, 100.0};
        candidates.pop_back();
        CHECK(direct_rime::unifiedTotals(candidates, scores, totals));
        CHECK(totals[0] <= 0.0 && totals[1] <= 0.0);
    }
}

void testScoredDecodeContract() {
    TemporaryDirectory dir;
    const auto shared = dir.path() / "shared";
    const auto user = dir.path() / "user";
    std::filesystem::create_directories(shared);
    std::filesystem::create_directories(user);
    static std::map<RimeSessionId, std::string> inputs;
    static std::map<RimeSessionId, std::map<std::string, bool>> options;
    static std::vector<std::string> originals, originalMetadata;
    static std::map<std::string, std::string> decoded;
    static std::map<std::string, std::vector<std::pair<std::string, std::string>>> multiMenus, realMenus;
    static std::string rootInput, currentSchema, selectedInput;
    static RimeSessionId liveSession = 0;
    static int menuPageSize = 3;
    static bool pageLimited = false, rejectSelection = false;
    static std::map<RimeSessionId, int> writeCounts;

    f = {};
    f.schema = "lince";
    f.schemas = {{"lince", "Lince"}};
    auto a = api();
    a.create_session = []() -> RimeSessionId {
        const RimeSessionId id = 6 + ++f.created;
        if (!liveSession) liveSession = id;
        return id;
    };
    a.select_schema = [](RimeSessionId id, const char*) -> Bool {
        if (liveSession && id == liveSession) ++writeCounts[id];
        return true;
    };
    a.get_current_schema = [](RimeSessionId, char* id, size_t size) -> Bool {
        std::strncpy(id, currentSchema.c_str(), size);
        id[size - 1] = '\0';
        return true;
    };
    a.set_option = [](RimeSessionId id, const char* key, Bool value) {
        options[id][key] = value;
        if (liveSession && id == liveSession) ++writeCounts[id];
    };
    a.get_option = [](RimeSessionId id, const char* key) -> Bool { return options[id][key]; };
    a.get_input = [](RimeSessionId id) -> const char* { return inputs[id].c_str(); };
    a.get_caret_pos = [](RimeSessionId id) -> size_t { return inputs[id].size(); };
    a.set_input = [](RimeSessionId id, const char* value) -> Bool {
        inputs[id] = value;
        if (liveSession && id == liveSession) ++writeCounts[id];
        return true;
    };
    a.clear_composition = [](RimeSessionId id) {
        inputs[id].clear();
        if (liveSession && id == liveSession) ++writeCounts[id];
    };
    a.get_context = [](RimeSessionId id, RimeContext* ctx) -> Bool {
        static RimeCandidate words[8];
        auto& input = inputs[id];
        const bool probe = options[id]["_lince_correction_probe"];
        const bool variantInput = input != rootInput;
        const auto& activeMenus = probe ? multiMenus : realMenus;
        const auto multi = variantInput ? activeMenus.find(input) : activeMenus.end();
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        const bool corrected = multi != activeMenus.end() || found != decoded.end();
        ctx->composition.preedit = input.data();
        ctx->composition.length = ctx->composition.sel_end = ctx->composition.cursor_pos =
            static_cast<int>(input.size());
        ctx->menu.page_size = menuPageSize;
        const int menuSize = multi != activeMenus.end() ? static_cast<int>(multi->second.size()) :
            found != decoded.end() ? 1 : std::min(3, static_cast<int>(originals.size()));
        ctx->menu.num_candidates = input.empty() ? 0 : menuSize;
        if (!probe && pageLimited && ctx->menu.num_candidates > menuPageSize)
            ctx->menu.num_candidates = menuPageSize;
        ctx->menu.is_last_page = corrected;
        for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i) {
            const char* word = multi != activeMenus.end() ? multi->second[i].first.c_str() :
                found != decoded.end() ? found->second.c_str() : originals[i].c_str();
            words[i] = {const_cast<char*>(word), nullptr, nullptr};
        }
        if (probe) {
            if (multi != activeMenus.end()) {
                for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i)
                    words[i].comment = const_cast<char*>(multi->second[i].second.c_str());
            } else if (found != decoded.end() && !variantInput) {
                for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i)
                    if (static_cast<size_t>(i) < originalMetadata.size())
                        words[i].comment = const_cast<char*>(originalMetadata[i].c_str());
            } else {
                for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i)
                    if (static_cast<size_t>(i) < originalMetadata.size())
                        words[i].comment = const_cast<char*>(originalMetadata[i].c_str());
            }
        }
        ctx->menu.candidates = words;
        ctx->commit_text_preview = ctx->menu.num_candidates ? words[0].text : nullptr;
        return true;
    };
    a.candidate_list_from_index = [](RimeSessionId id, RimeCandidateListIterator* it, int offset) -> Bool {
        it->ptr = reinterpret_cast<void*>(id);
        it->index = offset - 1;
        return true;
    };
    a.candidate_list_next = [](RimeCandidateListIterator* it) -> Bool {
        const auto id = reinterpret_cast<RimeSessionId>(it->ptr);
        const auto& input = inputs[id];
        const bool probe = options[id]["_lince_correction_probe"];
        const bool variantInput = input != rootInput;
        const auto& activeMenus = probe ? multiMenus : realMenus;
        const auto multi = variantInput ? activeMenus.find(input) : activeMenus.end();
        if (multi != activeMenus.end()) {
            if (++it->index >= static_cast<int>(multi->second.size())) return false;
            it->candidate = {const_cast<char*>(multi->second[it->index].first.c_str()),
                const_cast<char*>(multi->second[it->index].second.c_str()), nullptr};
            return true;
        }
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        if (found != decoded.end()) {
            if (++it->index >= 1) return false;
            it->candidate = {const_cast<char*>(found->second.c_str()), nullptr, nullptr};
            return true;
        }
        if (++it->index >= static_cast<int>(originals.size())) return false;
        it->candidate = {originals[it->index].data(), nullptr, nullptr};
        if (probe && static_cast<size_t>(it->index) < originalMetadata.size())
            it->candidate.comment = originalMetadata[it->index].data();
        return true;
    };
    a.select_candidate = [](RimeSessionId id, size_t index) -> Bool {
        selectedInput = inputs[id];
        f.selectedGlobal = index;
        if (liveSession && id == liveSession) ++writeCounts[id];
        return !rejectSelection;
    };

    scoredFakeA.reset();
    scoredFakeB.reset();
    Engine engine(&a, {}, &scoredFakeResolveA);
    engine.start(shared.string(), user.string());
    int64_t generation = 0;
    Snapshot value;
    auto freshFor = [&](Engine& target) -> Snapshot {
        liveSession = 0;
        inputs.clear();
        options.clear();
        writeCounts.clear();
        selectedInput.clear();
        f.selectedGlobal = 999;
        ++generation;
        return target.begin(generation, "editor-" + std::to_string(generation));
    };
    auto setDefaultCandidates = [&] {
        scoredFakeCandidates = {
            {"nimenhao", "你们好", -2, -2, 0, 1.0, 0},
            {"nimehhao", "你们号", -2, -2, 0, 1.0, 0},
            {"nimenha", "你们哈", -2, -2, 0, 1.0, 0},
            {"nimenma", "你们吗", -20, -20, 0, 1.0, 0},
            {"nimenba", "你们吧", -30, -30, 0, 1.0, 0},
        };
        scoredFakeGrammarActive = 0;
        scoredFakeExpansions = 7;
        scoredFakeBudgetExhausted = 0;
    };
    auto resetFixture = [&] {
        originals = {"原始首选", "原始次选", "原始三选", "原始四选", "原始五选", "原始六选", "原始七选"};
        originalMetadata.assign(7, "LC1:0:8:-50");
        decoded = {{"nimenhao", "你们好"}};
        multiMenus = {{"nimenhao", {{"前缀词", "LC1:0:7:-2"}, {"你们好", "LC1:0:8:-2"}}}};
        realMenus = {{"nimenhao", {{"其它词", ""}, {"别的词", ""}, {"另一个", ""}, {"你们好", ""}}}};
        rootInput = "numenhao";
        currentSchema = "lince";
        menuPageSize = 2;
        pageLimited = false;
        rejectSelection = false;
        setDefaultCandidates();
    };
    const std::string legacyPayload = "nimenhao\t1";
    auto makePayload = [&](const std::string& raw, const std::string& legacy, bool modelActive) {
        std::string result = "LSD1\nlegacy_bytes=" + std::to_string(legacy.size()) +
            "\nraw=" + raw + "\nparams=32,16,16,24," + std::string(modelActive ? "1" : "0") +
            ",1.0,1.5,1.75,1.25,1.25\nkeys=" + std::to_string(raw.size()) + "\n";
        for (size_t i = 0; i < raw.size(); ++i)
            result += "k=" + std::to_string(i) + ";" + raw[i] + ":0.0:1\n";
        result += legacy;
        return result;
    };
    const auto payload = makePayload("numenhao", legacyPayload, false);
    // Per-key key candidate cap is 8 (actual key + up to 7 substitutions).
    auto makeKeyPayload = [&](int perKey) {
        static const std::string extras = "bcdfgjk";
        std::string result = "LSD1\nlegacy_bytes=" + std::to_string(legacyPayload.size()) +
            "\nraw=numenhao\nparams=32,16,16,24,0,1.0,1.5,1.75,1.25,1.25\nkeys=8\n";
        for (size_t i = 0; i < 8; ++i) {
            result += "k=" + std::to_string(i) + ";" + "numenhao"[i] + ":0.0:1";
            for (int extra = 1; extra < perKey; ++extra)
                result += "," + std::string(1, extras[extra - 1]) + ":" +
                    std::to_string(extra) + ".0:2";
            result += "\n";
        }
        result += legacyPayload;
        return result;
    };
    const auto eightPerKey = parseScoredPayload(makeKeyPayload(8));
    CHECK(eightPerKey.valid && eightPerKey.keys.size() == 8);
    CHECK(std::all_of(eightPerKey.keys.begin(), eightPerKey.keys.end(),
        [](const auto& key) { return key.candidates.size() == 8; }));
    CHECK(!parseScoredPayload(makeKeyPayload(9)).valid);
    auto freshEditor = [&](Engine& target) {
        resetFixture();
        value = freshFor(target);
        CHECK(value.gate == Ready);
        inputs[liveSession] = rootInput;
        writeCounts.clear();
    };
    auto runScored = [&](Engine& target, const std::string& body) {
        writeCounts.clear();
        selectedInput.clear();
        f.selectedGlobal = 999;
        value = target.scoredCorrection(generation, value.revision, body);
        CHECK(value.gate == Ready);
    };
    auto assertLegacyFallback = [&](Engine& target, const std::vector<std::string>& baseline, int code) {
        const auto diag = target.correctionDiagnostics();
        CHECK(diag.scoredFallback == code);
        CHECK(target.candidates(generation, 0, 64) == baseline);
        CHECK(EngineCorrectionTestPeer::correctionScanLimit(target) == 2);
        CHECK(writeCounts[liveSession] == 0);
    };

    // Legacy action(19) must never touch the scored resolver or query symbols (flag-off contract).
    freshEditor(engine);
    const auto legacyBefore = engine.correctionDiagnostics();
    value = engine.action(generation, value.revision, 19, 0, legacyPayload);
    const auto legacyBaseline = engine.candidates(generation, 0, 64);
    CHECK(!legacyBaseline.empty());
    CHECK(engine.correctionDiagnostics().scoredFallback == 0);
    CHECK(engine.correctionDiagnostics().scoredStatus == -1 && engine.correctionDiagnostics().scoredQueried == 0);
    CHECK(legacyBefore.scoredStatus == -1);
    CHECK(scoredFakeA.resolverCalls == 0 && scoredFakeA.abiCalls == 0 &&
          scoredFakeA.queryCalls == 0 && scoredFakeA.freeCalls == 0);
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 2);

    // Valid scored result: diagnostics, K=32 scan, maxCorrections=3, cross-page selection.
    freshEditor(engine);
    scoredFakeA.abiCalls = scoredFakeA.resolverCalls = 0;
    // A settings capability read resolves only symbols/ABI, without a decode or session change.
    CHECK(engine.supportsScoredCorrection());
    CHECK(scoredFakeA.queryCalls == 0 && scoredFakeA.freeCalls == 0);
    CHECK(engine.supportsScoredCorrection());
    CHECK(scoredFakeA.resolverCalls == 1 && scoredFakeA.abiCalls == 1);
    setDefaultCandidates();
    runScored(engine, payload);
    auto diag = engine.correctionDiagnostics();
    CHECK(diag.scoredStatus == LINCE_SCORED_STATUS_OK && diag.scoredFallback == 0);
    CHECK(diag.scoredQueried == 1 && diag.scoredCandidates == 5 && diag.scoredAccepted == 5);
    CHECK(diag.scoredExpansions == 7 && diag.scoredGrammarActive == 0 && diag.scoredElapsedUs >= 0);
    CHECK(scoredFakeA.queryCalls == 1 && scoredFakeA.freeCalls == 1 && scoredFakeA.resolverCalls == 1 &&
          scoredFakeA.abiCalls == 1);
    CHECK(scoredFakeA.lastSession != 0 && scoredFakeA.lastSession != static_cast<uintptr_t>(liveSession));
    CHECK(options[scoredFakeA.lastSession]["private_mode"] == true);
    CHECK(options[scoredFakeA.lastSession]["_no_learning"] == true);
    CHECK(options[scoredFakeA.lastSession]["_lince_correction_probe"] == true);
    CHECK(scoredFakeA.lastRaw == "numenhao" && scoredFakeA.lastRawLen == 8);
    CHECK(scoredFakeA.lastFlags == 0 && scoredFakeA.lastKeyCount == 8 && scoredFakeA.lastKeyCandidateCount == 8);
    CHECK(scoredFakeA.lastMaxSpellings == 32 && scoredFakeA.lastMaxSentences == 16);
    CHECK(scoredFakeA.lastBeamWidth == 16 && scoredFakeA.lastBudgetMs == 24);
    CHECK(scoredFakeA.lastKeyOffsets.size() == 9 && scoredFakeA.lastKeyOffsets.back() == 8);
    CHECK(scoredFakeA.lastKeyChars.size() == 8 && scoredFakeA.lastKeyFlags.size() == 8 &&
          scoredFakeA.lastKeyCosts.size() == 8);
    for (size_t i = 0; i < 8; ++i) {
        CHECK(scoredFakeA.lastKeyChars[i] == static_cast<uint8_t>("numenhao"[i]));
        CHECK(scoredFakeA.lastKeyFlags[i] == LINCE_KEY_FLAG_ACTUAL && scoredFakeA.lastKeyCosts[i] == 0.0);
    }
    CHECK(scoredFakeA.lastEditCosts[0] == 1.0 && scoredFakeA.lastEditCosts[1] == 1.5 &&
          scoredFakeA.lastEditCosts[2] == 1.75 && scoredFakeA.lastEditCosts[3] == 1.25 &&
          scoredFakeA.lastEditCosts[4] == 1.25);
    CHECK(writeCounts[liveSession] == 0);
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 32);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 3);
    CHECK(EngineCorrectionTestPeer::correctionPositions(engine) == std::vector<int>({0, 2, 4}));
    CHECK(EngineCorrectionTestPeer::correctionInput(engine) == "numenhao");
    const auto scoredMenu = engine.candidates(generation, 0, 64);
    CHECK(scoredMenu.size() == 20);
    CHECK(scoredMenu[0] == "你们好" && scoredMenu[1] == "纠错 · nimenhao");
    CHECK(scoredMenu[4] == "你们号" && scoredMenu[5] == "纠错 · nimehhao");
    CHECK(scoredMenu[8] == "你们哈" && scoredMenu[9] == "纠错 · nimenha");
    pageLimited = true;
    menuPageSize = 2;
    writeCounts.clear();
    selectedInput.clear();
    f.selectedGlobal = 999;
    value = engine.action(generation, value.revision, 11, 0, "");
    CHECK(selectedInput == "nimenhao" && f.selectedGlobal == 3);
    CHECK(inputs[liveSession] == "nimenhao");
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 0);

    // Missing target across pages restores the original raw input and selects nothing.
    freshEditor(engine);
    realMenus["nimenhao"] = {{"其它词", ""}, {"别的词", ""}, {"另一个", ""}};
    pageLimited = true;
    menuPageSize = 2;
    runScored(engine, payload);
    selectedInput.clear();
    f.selectedGlobal = 999;
    value = engine.action(generation, value.revision, 11, 0, "");
    CHECK(selectedInput.empty() && f.selectedGlobal == 999);
    CHECK(inputs[liveSession] == "numenhao");
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    CHECK(scoredFakeA.queryCalls == 2 && scoredFakeA.freeCalls == 2);

    // Out-of-window target (index 39 beyond correctionScanLimit=32) restores safely.
    freshEditor(engine);
    realMenus["nimenhao"].clear();
    for (int i = 0; i < 39; ++i)
        realMenus["nimenhao"].push_back({"其它词" + std::to_string(i), ""});
    realMenus["nimenhao"].push_back({"你们好", ""});
    pageLimited = true;
    menuPageSize = 2;
    runScored(engine, payload);
    selectedInput.clear();
    f.selectedGlobal = 999;
    value = engine.action(generation, value.revision, 11, 0, "");
    CHECK(selectedInput.empty() && f.selectedGlobal == 999);
    CHECK(inputs[liveSession] == "numenhao");
    CHECK(scoredFakeA.queryCalls == 3 && scoredFakeA.freeCalls == 3);

    // select_candidate failure restores the original input; corrections are cleared.
    freshEditor(engine);
    pageLimited = true;
    menuPageSize = 2;
    runScored(engine, payload);
    selectedInput.clear();
    f.selectedGlobal = 999;
    rejectSelection = true;
    value = engine.action(generation, value.revision, 11, 0, "");
    rejectSelection = false;
    CHECK(inputs[liveSession] == "numenhao" && f.selectedGlobal == 3);
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);

    // Missing symbols (partial binding and empty resolver): cached Unavailable + legacy fallback.
    engine.stop();
    scoredFakeA.reset();
    scoredFakeA.omitFree = true;
    engine.start(shared.string(), user.string());
    freshEditor(engine);
    const auto resolverBefore = scoredFakeA.resolverCalls;
    runScored(engine, payload);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackMissingSymbol);
    CHECK(!engine.supportsScoredCorrection());
    CHECK(scoredFakeA.resolverCalls == resolverBefore + 1 && scoredFakeA.queryCalls == 0 &&
          scoredFakeA.freeCalls == 0);
    const auto cachedCalls = scoredFakeA.resolverCalls;
    freshEditor(engine);
    runScored(engine, payload);
    CHECK(scoredFakeA.resolverCalls == cachedCalls); // cached Unavailable until stop
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackMissingSymbol);
    engine.stop();
    scoredFakeA.reset();
    scoredFakeA.omitAbi = scoredFakeA.omitQuery = scoredFakeA.omitFree = true;
    engine.start(shared.string(), user.string());
    freshEditor(engine);
    runScored(engine, payload);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackMissingSymbol);
    CHECK(scoredFakeA.queryCalls == 0 && scoredFakeA.freeCalls == 0);

    // ABI version mismatch caches VersionMismatch and falls back without calling query.
    engine.stop();
    scoredFakeA.reset();
    scoredFakeA.abi = LINCE_SCORED_DECODE_ABI_VERSION + 1;
    engine.start(shared.string(), user.string());
    freshEditor(engine);
    runScored(engine, payload);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackAbiMismatch);
    CHECK(!engine.supportsScoredCorrection());
    CHECK(scoredFakeA.resolverCalls == 1 && scoredFakeA.abiCalls == 1);
    CHECK(scoredFakeA.queryCalls == 0 && scoredFakeA.freeCalls == 0);
    engine.stop();
    scoredFakeA.reset();
    engine.start(shared.string(), user.string());

    // Every non-OK status discards the whole result (including returned candidates) and frees it.
    const std::pair<int32_t, int> statusMatrix[] = {
        {LINCE_SCORED_STATUS_UNSUPPORTED, ScoredFallbackUnsupported},
        {LINCE_SCORED_STATUS_INVALID_ARGUMENT, ScoredFallbackInvalidArgument},
        {LINCE_SCORED_STATUS_PRIVACY_REQUIRED, ScoredFallbackPrivacy},
        {LINCE_SCORED_STATUS_BUDGET_EXHAUSTED, ScoredFallbackBudget},
        {LINCE_SCORED_STATUS_INTERNAL, ScoredFallbackInternal},
    };
    int totalQueries = scoredFakeA.queryCalls;
    int totalFrees = scoredFakeA.freeCalls;
    for (const auto& [status, fallback] : statusMatrix) {
        freshEditor(engine);
        scoredFakeCandidates = {{"nimenhao", "你们好", -2, -2, 0, 1.0, 0}};
        scoredFakeA.returnStatus = status;
        runScored(engine, payload);
        assertLegacyFallback(engine, legacyBaseline, fallback);
        CHECK(engine.correctionDiagnostics().scoredStatus == status);
        CHECK(scoredFakeA.queryCalls == ++totalQueries && scoredFakeA.freeCalls == ++totalFrees);
        scoredFakeA.returnStatus = LINCE_SCORED_STATUS_OK;
    }

    // Returned status diverging from result.status is an invalid result, not OK.
    freshEditor(engine);
    scoredFakeCandidates = {{"nimenhao", "你们好", -2, -2, 0, 1.0, 0}};
    scoredFakeA.returnStatus = LINCE_SCORED_STATUS_INTERNAL;
    scoredFakeA.returnMismatch = true;
    runScored(engine, payload);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackResultInvalid);
    CHECK(scoredFakeA.queryCalls == ++totalQueries && scoredFakeA.freeCalls == ++totalFrees);
    scoredFakeA.returnStatus = LINCE_SCORED_STATUS_OK;
    scoredFakeA.returnMismatch = false;

    // A throwing query is caught, freed once, and falls back atomically.
    freshEditor(engine);
    scoredFakeA.throwQuery = true;
    runScored(engine, payload);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackException);
    CHECK(scoredFakeA.queryCalls == ++totalQueries && scoredFakeA.freeCalls == ++totalFrees);
    scoredFakeA.throwQuery = false;

    // NaN/Inf/out-of-range weights reject the whole package.
    const auto runInvalid = [&](const ScoredFakeCandidate& candidate, int expected, uint32_t grammarActive = 0) {
        freshEditor(engine);
        scoredFakeCandidates = {candidate};
        scoredFakeGrammarActive = grammarActive;
        runScored(engine, payload);
        assertLegacyFallback(engine, legacyBaseline, expected);
        CHECK(scoredFakeA.queryCalls == ++totalQueries && scoredFakeA.freeCalls == ++totalFrees);
        scoredFakeGrammarActive = 0;
    };
    const double nan = std::numeric_limits<double>::quiet_NaN();
    const double inf = std::numeric_limits<double>::infinity();
    runInvalid({"nimenhao", "你们好", nan, -2, 0, 1.0, 0}, ScoredFallbackResultInvalid);
    runInvalid({"nimenhao", "你们好", inf, -2, 0, 1.0, 0}, ScoredFallbackResultInvalid);
    runInvalid({"nimenhao", "你们好", -2, inf, 0, 1.0, 0}, ScoredFallbackResultInvalid);
    runInvalid({"nimenhao", "你们好", 1.0, 0, 0, 1.0, 0}, ScoredFallbackResultInvalid);
    runInvalid({"nimenhao", "你们好", -10000.0, -10000.0, 0, 1.0, 0}, ScoredFallbackResultInvalid);
    runInvalid({"nimenhao", "你们好", -2, -2, -1, 1.0, 0}, ScoredFallbackResultInvalid);
    runInvalid({"nimenhao", "abc", -2, -2, 0, 1.0, 0}, ScoredFallbackResultInvalid);
    runInvalid({"nimenhao", "你们好", -3, -2, -1, 1.0, 0}, ScoredFallbackResultInvalid, 2);
    // grammar_active == 0 requires grammar_weight == 0.0 even when total equals dictionary.
    runInvalid({"nimenhao", "你们好", -2.0, -2.0, 0.5, 1.0, 0}, ScoredFallbackResultInvalid);
    // grammar_active must equal contextualModelActive(schema): inactive decoder claims grammar.
    runInvalid({"nimenhao", "你们好", -3, -2, -1, 1.0, 0}, ScoredFallbackGrammarMismatch, 1);

    // Successful empty result does not fall back to legacy and leaves no corrections.
    freshEditor(engine);
    scoredFakeCandidates.clear();
    runScored(engine, payload);
    CHECK(engine.correctionDiagnostics().scoredFallback == 0);
    CHECK(engine.correctionDiagnostics().scoredStatus == LINCE_SCORED_STATUS_OK);
    CHECK(engine.correctionDiagnostics().scoredCandidates == 0);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 0);
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    CHECK(scoredFakeA.queryCalls == ++totalQueries && scoredFakeA.freeCalls == ++totalFrees);

    // OK but every candidate loses the original-duplicate protection: empty result without fallback.
    freshEditor(engine);
    scoredFakeCandidates = {{"nimenhao", "原始首选", -5000, -5000, 0, 0.0, 0}};
    runScored(engine, payload);
    CHECK(engine.correctionDiagnostics().scoredFallback == 0);
    CHECK(engine.correctionDiagnostics().scoredAccepted == 0);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 0);
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    CHECK(scoredFakeA.queryCalls == ++totalQueries && scoredFakeA.freeCalls == ++totalFrees);

    // Malformed header with recoverable legacy tail falls back; missing tail clears.
    freshEditor(engine);
    std::string badParams = payload;
    badParams.replace(badParams.find("params=32,"), 10, "params=999");
    runScored(engine, badParams);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackPayloadInvalid);
    CHECK(scoredFakeA.queryCalls == totalQueries && scoredFakeA.freeCalls == totalFrees);
    freshEditor(engine);
    std::string badMagic = payload;
    badMagic.replace(0, 4, "LSD2");
    runScored(engine, badMagic);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackPayloadInvalid);
    CHECK(scoredFakeA.queryCalls == totalQueries && scoredFakeA.freeCalls == totalFrees);
    freshEditor(engine);
    scoredFakeCandidates = {};
    runScored(engine, "LSD1\nlegacy_bytes=0\nraw=NUMENHAO\n");
    CHECK(engine.correctionDiagnostics().scoredFallback == ScoredFallbackPayloadNoLegacy);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 0);
    CHECK(EngineCorrectionTestPeer::correctionScanLimit(engine) == 1);
    CHECK(scoredFakeA.queryCalls == totalQueries && scoredFakeA.freeCalls == totalFrees);

    // Native precondition failure (private_mode) and unsupported schema fall back without query.
    freshEditor(engine);
    options[liveSession]["private_mode"] = true;
    runScored(engine, payload);
    CHECK(engine.correctionDiagnostics().scoredFallback == ScoredFallbackPrecondition);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 0);
    CHECK(scoredFakeA.queryCalls == totalQueries && scoredFakeA.freeCalls == totalFrees);
    freshEditor(engine);
    currentSchema = "double_pinyin";
    runScored(engine, payload);
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackUnsupportedMode);
    CHECK(scoredFakeA.queryCalls == totalQueries && scoredFakeA.freeCalls == totalFrees);
    freshEditor(engine);
    runScored(engine, makePayload("nimenhao", legacyPayload, false)); // raw mismatch
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackPayloadInvalid);
    freshEditor(engine);
    runScored(engine, makePayload("numenhao", legacyPayload, true)); // model flag mismatch
    assertLegacyFallback(engine, legacyBaseline, ScoredFallbackPayloadInvalid);
    CHECK(scoredFakeA.queryCalls == totalQueries && scoredFakeA.freeCalls == totalFrees);

    // Binding cache survives repeated calls and is cleared by Engine::stop().
    engine.stop();
    scoredFakeA.reset();
    engine.start(shared.string(), user.string());
    freshEditor(engine);
    runScored(engine, payload);
    CHECK(scoredFakeA.resolverCalls == 1 && scoredFakeA.abiCalls == 1);
    CHECK(scoredFakeA.queryCalls == 1 && scoredFakeA.freeCalls == 1);
    freshEditor(engine);
    runScored(engine, payload);
    CHECK(scoredFakeA.resolverCalls == 1 && scoredFakeA.abiCalls == 1);
    CHECK(scoredFakeA.queryCalls == 2 && scoredFakeA.freeCalls == 2);
    engine.stop();
    engine.start(shared.string(), user.string());
    freshEditor(engine);
    runScored(engine, payload);
    CHECK(scoredFakeA.resolverCalls == 2 && scoredFakeA.abiCalls == 2);
    CHECK(scoredFakeA.queryCalls == 3 && scoredFakeA.freeCalls == 3);

    // A second binding (B) keeps query/free pairing per source; A counters stay untouched.
    engine.stop();
    scoredFakeB.reset();
    const int aResolver = scoredFakeA.resolverCalls;
    const int aQueries = scoredFakeA.queryCalls;
    const int aFrees = scoredFakeA.freeCalls;
    Engine engineB(&a, {}, &scoredFakeResolveB);
    engineB.start(shared.string(), user.string());
    freshEditor(engineB);
    runScored(engineB, payload);
    CHECK(scoredFakeB.resolverCalls == 1 && scoredFakeB.queryCalls == 1 && scoredFakeB.freeCalls == 1);
    CHECK(scoredFakeA.resolverCalls == aResolver && scoredFakeA.queryCalls == aQueries &&
          scoredFakeA.freeCalls == aFrees);
    CHECK(EngineCorrectionTestPeer::correctionCount(engineB) == 3);
    engineB.stop();

    // Contextual model active: payload flag matches native detection; grammar_active mismatches fallback.
    const auto userGram = dir.path() / "user" / "qwen-zh-hans.gram";
    std::ofstream(userGram) << "gram";
    f.contextualSuggestionsPresent = true;
    f.contextualSuggestions = true;
    f.grammarLanguage = "qwen-zh-hans";
    scoredFakeA.reset();
    engine.start(shared.string(), user.string());
    freshEditor(engine);
    scoredFakeCandidates = {
        {"nimenhao", "你们好", -3, -2, -1, 1.0, 0},
        {"nimehhao", "你们号", -3, -2, -1, 1.0, 0},
        {"nimenha", "你们哈", -3, -2, -1, 1.0, 0},
    };
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    CHECK(scoredFakeA.lastFlags == LINCE_SCORED_QUERY_MODEL_ACTIVE);
    diag = engine.correctionDiagnostics();
    CHECK(diag.scoredFallback == 0 && diag.scoredGrammarActive == 1);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 3);
    CHECK(EngineCorrectionTestPeer::correctionPositions(engine) == std::vector<int>({0, 2, 4}));
    CHECK(scoredFakeA.queryCalls == 1 && scoredFakeA.freeCalls == 1);
    // A positive grammar collocation sum is valid while total/dictionary stay <= 0.
    freshEditor(engine);
    scoredFakeCandidates = {{"nimenhao", "你们好", -9.8352, -10.0, 0.1648, 1.0, 0}};
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    diag = engine.correctionDiagnostics();
    CHECK(diag.scoredFallback == 0 && diag.scoredAccepted == 1);
    CHECK(scoredFakeA.queryCalls == 2 && scoredFakeA.freeCalls == 2);
    // Active legacy baseline for the matching fallback comparison.
    freshEditor(engine);
    value = engine.action(generation, value.revision, 19, 0, legacyPayload);
    const auto activeLegacyBaseline = engine.candidates(generation, 0, 64);
    freshEditor(engine);
    scoredFakeCandidates = {{"nimenhao", "你们好", -3, -2, -1, 1.0, 0}};
    scoredFakeGrammarActive = 0; // wrong for active model
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    assertLegacyFallback(engine, activeLegacyBaseline, ScoredFallbackGrammarMismatch);
    CHECK(scoredFakeA.queryCalls == 3 && scoredFakeA.freeCalls == 3);
    // Grammar above +100 and positive total weights still reject the whole package.
    freshEditor(engine);
    scoredFakeCandidates = {{"nimenhao", "你们好", -99.999, -200.0, 100.001, 1.0, 0}};
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    assertLegacyFallback(engine, activeLegacyBaseline, ScoredFallbackResultInvalid);
    CHECK(scoredFakeA.queryCalls == 4 && scoredFakeA.freeCalls == 4);
    freshEditor(engine);
    scoredFakeCandidates = {{"nimenhao", "你们好", 1.0, -2.0, 3.0, 1.0, 0}};
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    assertLegacyFallback(engine, activeLegacyBaseline, ScoredFallbackResultInvalid);
    CHECK(scoredFakeA.queryCalls == 5 && scoredFakeA.freeCalls == 5);

    // U1 local reranker: missing model keeps the legacy path; a loaded synthetic model
    // enables include_raw, while Phrase candidates stay on dictionary and stats stay numeric.
    const auto lmPath = dir.path() / "u1-synthetic.bin";
    {
        const auto blob = scoredLmFixtureBlob({0x4F60, 0x4EEC, 0x597D}, {});
        std::ofstream(lmPath, std::ios::binary).write(
            reinterpret_cast<const char*>(blob.data()), static_cast<std::streamsize>(blob.size()));
    }
    auto lmStats = engine.configureScoredLm(false, "");
    CHECK(lmStats[0] == 0 && lmStats[1] == 0 && lmStats[2] == direct_rime::ScoredLmLoadDisabled);
    lmStats = engine.configureScoredLm(true, (dir.path() / "u1-absent.bin").string());
    CHECK(lmStats[0] == 1 && lmStats[1] == 0 && lmStats[2] == direct_rime::ScoredLmLoadMissing);
    lmStats = engine.configureScoredLm(true, lmPath.string());
    CHECK(lmStats[1] == 1 && lmStats[2] == direct_rime::ScoredLmLoadOk && lmStats[3] > 0);
    // Raw-spelling candidate is skipped by the legacy path but admitted by U1 include_raw.
    freshEditor(engine);
    scoredFakeCandidates = {{"numenhao", "你们好", -2, -2, 0, 0, 0}};
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    lmStats = engine.scoredLmStats();
    CHECK(engine.correctionDiagnostics().scoredFallback == 0);
    CHECK(engine.correctionDiagnostics().scoredAccepted == 1);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) >= 1);
    CHECK(lmStats[7] >= 1 && lmStats[8] >= 1 && lmStats[13] >= 0);
    // Disabling the model restores the legacy skip; the same raw candidate is not admitted.
    engine.configureScoredLm(false, "");
    freshEditor(engine);
    scoredFakeCandidates = {{"numenhao", "你们好", -2, -2, 0, 0, 0}};
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    CHECK(engine.correctionDiagnostics().scoredFallback == 0);
    CHECK(engine.correctionDiagnostics().scoredAccepted == 0);
    CHECK(EngineCorrectionTestPeer::correctionCount(engine) == 0);
    // A secondary candidate may never take original position 0 even when its total would win.
    engine.configureScoredLm(true, lmPath.string());
    freshEditor(engine);
    scoredFakeCandidates = {{"numenhao", "原始首选", -2, -2, 0, 0, LINCE_SCORED_CAND_SECONDARY}};
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    CHECK(engine.correctionDiagnostics().scoredFallback == 0);
    CHECK(engine.correctionDiagnostics().scoredAccepted == 0);
    // A missing blob after enabling falls back without attempting inference.
    engine.configureScoredLm(true, (dir.path() / "u1-gone.bin").string());
    const auto queriesBefore = engine.scoredLmStats()[7];
    freshEditor(engine);
    scoredFakeCandidates = {{"numenhao", "你们好", -2, -2, 0, 0, 0}};
    scoredFakeGrammarActive = 1;
    runScored(engine, makePayload("numenhao", legacyPayload, true));
    CHECK(engine.correctionDiagnostics().scoredFallback == 0);
    CHECK(engine.correctionDiagnostics().scoredAccepted == 0);
    CHECK(engine.scoredLmStats()[7] == queriesBefore);
    engine.stop();
}
void testContextualModelDetection() {
    TemporaryDirectory dir;
    const auto shared = dir.path() / "shared";
    const auto user = dir.path() / "user";
    std::filesystem::create_directories(shared);
    std::filesystem::create_directories(user);
    const auto userGram = user / "qwen-zh-hans.gram";
    const auto sharedGram = shared / "qwen-zh-hans.gram";
    const auto writeGram = [](const std::filesystem::path& path) {
        std::ofstream(path) << "gram";
    };
    const auto removeGram = [](const std::filesystem::path& path) {
        std::error_code ignored;
        std::filesystem::remove(path, ignored);
    };
    f = {};
    auto a = api();
    Engine engine(&a);
    engine.start(shared.string(), user.string());
    writeGram(userGram);
    // Missing option, explicitly disabled, missing language, traversal, missing file.
    f.grammarLanguage = "qwen-zh-hans";
    CHECK(!engine.contextualModelActive("missing_option"));
    f.contextualSuggestionsPresent = true; f.contextualSuggestions = false;
    CHECK(!engine.contextualModelActive("disabled"));
    f.contextualSuggestions = true; f.grammarLanguage.clear();
    CHECK(!engine.contextualModelActive("missing_language"));
    f.grammarLanguage = "../evil";
    writeGram(shared / "evil.gram");
    CHECK(!engine.contextualModelActive("traversal"));
    removeGram(shared / "evil.gram");
    f.grammarLanguage = "qwen-zh-hans";
    removeGram(userGram);
    CHECK(!engine.contextualModelActive("missing_gram"));
    // A regular file in either user or shared satisfies the model requirement.
    writeGram(sharedGram);
    CHECK(engine.contextualModelActive("shared_gram"));
    writeGram(userGram);
    CHECK(engine.contextualModelActive("user_gram"));
    // Missing optional config_get_bool or schema_open fails closed.
    a.config_get_bool = nullptr;
    CHECK(!engine.contextualModelActive("missing_get_bool"));
    a = api();
    f.schemaOpenFails = true;
    CHECK(!engine.contextualModelActive("schema_open_fails"));
    f.schemaOpenFails = false;
    // Deployment clears the cached decision, both off -> on and on -> off.
    removeGram(userGram); removeGram(sharedGram);
    CHECK(engine.deploy());
    CHECK(!engine.contextualModelActive("lince"));
    writeGram(userGram);
    CHECK(engine.deploy());
    CHECK(engine.contextualModelActive("lince"));
    removeGram(userGram);
    CHECK(engine.deploy());
    CHECK(!engine.contextualModelActive("lince"));
    writeGram(userGram);
    CHECK(engine.deploy());
    CHECK(engine.contextualModelActive("lince"));
    engine.stop();
    CHECK(!engine.contextualModelActive("after_stop"));
}
void testContextualModelCorrectionPolicy() {
    TemporaryDirectory dir;
    const auto sharedDir = dir.path() / "shared";
    const auto userDir = dir.path() / "user";
    std::filesystem::create_directories(sharedDir);
    std::filesystem::create_directories(userDir);
    static std::map<RimeSessionId, std::string> inputs;
    static std::map<RimeSessionId, std::map<std::string, bool>> options;
    static std::vector<std::string> originals{"李敖", "离奥", "李傲"};
    static std::map<std::string, std::string> decoded{{"nimenhao", "你们好"}, {"liao", "离我"}};
    static std::map<std::string, std::string> metadata;
    static std::vector<std::string> originalMetadata;
    static std::string currentSchema, rootInput;
    static RimeSessionId liveSession = 0, lastCreated = 0;
    inputs.clear(); options.clear(); metadata.clear(); originalMetadata.clear();
    currentSchema = "lince"; rootInput.clear(); liveSession = lastCreated = 0;
    f = {}; f.schema = "lince"; f.schemas = {{"lince", "Lince"}};
    auto a = api();
    a.create_session = []() -> RimeSessionId { return lastCreated = 6 + ++f.created; };
    a.select_schema = [](RimeSessionId, const char*) -> Bool { return true; };
    a.get_current_schema = [](RimeSessionId, char* id, size_t size) -> Bool {
        std::strncpy(id, currentSchema.c_str(), size); id[size - 1] = '\0'; return true;
    };
    a.set_option = [](RimeSessionId id, const char* key, Bool value) { options[id][key] = value; };
    a.get_option = [](RimeSessionId id, const char* key) -> Bool { return options[id][key]; };
    a.get_input = [](RimeSessionId id) -> const char* { return inputs[id].c_str(); };
    a.get_caret_pos = [](RimeSessionId id) -> size_t { return inputs[id].size(); };
    a.set_input = [](RimeSessionId id, const char* value) -> Bool { inputs[id] = value; return true; };
    a.clear_composition = [](RimeSessionId id) { inputs[id].clear(); };
    a.get_context = [](RimeSessionId id, RimeContext* ctx) -> Bool {
        static RimeCandidate words[8];
        auto& input = inputs[id];
        const bool probe = id != liveSession;
        const bool variantInput = input != rootInput;
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        ctx->composition.preedit = input.data();
        ctx->composition.length = ctx->composition.sel_end = ctx->composition.cursor_pos = static_cast<int>(input.size());
        ctx->menu.page_size = 3;
        const int menuSize = found != decoded.end() ? 1 : std::min(3, static_cast<int>(originals.size()));
        ctx->menu.num_candidates = input.empty() ? 0 : menuSize;
        ctx->menu.is_last_page = found != decoded.end();
        for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i) {
            const char* word = found != decoded.end() ? found->second.c_str() : originals[i].c_str();
            words[i] = {const_cast<char*>(word), nullptr, nullptr};
        }
        if (probe) {
            if (found != decoded.end() && metadata.count(input)) {
                words[0].comment = const_cast<char*>(metadata[input].c_str());
            } else if (!variantInput) {
                for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i)
                    if (static_cast<size_t>(i) < originalMetadata.size())
                        words[i].comment = const_cast<char*>(originalMetadata[i].c_str());
            }
        }
        ctx->menu.candidates = words;
        ctx->commit_text_preview = ctx->menu.num_candidates ? words[0].text : nullptr;
        return true;
    };
    a.candidate_list_from_index = [](RimeSessionId id, RimeCandidateListIterator* it, int offset) -> Bool {
        it->ptr = reinterpret_cast<void*>(id); it->index = offset - 1; return true;
    };
    a.candidate_list_next = [](RimeCandidateListIterator* it) -> Bool {
        const auto id = reinterpret_cast<RimeSessionId>(it->ptr);
        const auto& input = inputs[id];
        const bool probe = id != liveSession;
        const bool variantInput = input != rootInput;
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        if (found != decoded.end()) {
            if (++it->index >= 1) return false;
            const char* comment = probe && metadata.count(input) ? metadata[input].c_str() : nullptr;
            it->candidate = {const_cast<char*>(found->second.c_str()), const_cast<char*>(comment), nullptr};
            return true;
        }
        if (++it->index >= static_cast<int>(originals.size())) return false;
        it->candidate = {originals[it->index].data(), nullptr, nullptr};
        if (probe && !variantInput && static_cast<size_t>(it->index) < originalMetadata.size())
            it->candidate.comment = originalMetadata[it->index].data();
        return true;
    };
    Engine engine(&a);
    engine.start(sharedDir.string(), userDir.string());
    int64_t generation = 1;
    auto value = engine.begin(generation, "editor");
    liveSession = lastCreated;
    auto offer = [&](const std::string& raw, const std::string& variants) {
        rootInput = raw;
        inputs[liveSession] = raw;
        value = engine.action(generation, value.revision, 19, 0, variants);
        CHECK(value.gate == Ready);
    };

    // Model-off: weight -13, cost 1 => score -19. Base kw=6/margin=3 keeps the
    // -20 original first; the correction remains available after the originals.
    originalMetadata.assign(3, "LC1:0:8:-20");
    metadata["nimenhao"] = "LC1:0:8:-13";
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == originals[0] && value.comments[0].empty());
    CHECK(engine.candidates(generation, 0, 64).size() == 8);
    CHECK(engine.candidates(generation, 3, 1) == std::vector<std::string>({"你们好", "纠错 · nimenhao"}));
    // Base margin=3 at zero edit cost: -17.5 does not displace -20.
    metadata["nimenhao"] = "LC1:0:8:-17.5";
    offer("numenhao", "nimenhao\t0");
    CHECK(value.candidates[0] == originals[0] && value.comments[0].empty());
    // Model-off has no drop window: a far-below correction is still kept.
    metadata["nimenhao"] = "LC1:0:8:-33";
    offer("numenhao", "nimenhao\t1");
    CHECK(engine.candidates(generation, 0, 64).size() == 8);
    CHECK(engine.candidates(generation, 3, 1) == std::vector<std::string>({"你们好", "纠错 · nimenhao"}));

    // Enable the real contextual model and redeploy: the cache must refresh.
    f.contextualSuggestionsPresent = true; f.contextualSuggestions = true;
    f.grammarLanguage = "qwen-zh-hans";
    std::ofstream(userDir / "qwen-zh-hans.gram") << "gram";
    CHECK(engine.deploy());
    ++generation;
    value = engine.begin(generation, "editor");
    liveSession = lastCreated;
    CHECK(engine.contextualModelActive("lince"));
    // Model-on cB: weight -13, cost 1 => -17.5 > -20 + 2 => flips top1.
    originalMetadata.assign(3, "LC1:0:8:-20");
    metadata["nimenhao"] = "LC1:0:8:-13";
    offer("numenhao", "nimenhao\t1");
    CHECK(value.candidates[0] == "你们好" && value.comments[0] == "纠错 · nimenhao");
    // Model-on margin=2 at zero edit cost: -17.5 > -18 flips whereas model-off kept it.
    metadata["nimenhao"] = "LC1:0:8:-17.5";
    offer("numenhao", "nimenhao\t0");
    CHECK(value.candidates[0] == "你们好" && value.comments[0] == "纠错 · nimenhao");
    // Model-on drop window: score exactly top - 6 (-26) survives, below it is pruned.
    metadata["nimenhao"] = "LC1:0:8:-17";
    offer("numenhao", "nimenhao\t2");
    CHECK(engine.candidates(generation, 0, 64).size() == 8);
    metadata["nimenhao"] = "LC1:0:8:-17.001";
    offer("numenhao", "nimenhao\t2");
    CHECK(engine.candidates(generation, 0, 64).size() == 6);

    // Full-pinyin apostrophe top-1 protection with the model active.
    originals = {"李敖", "离奥", "李傲"};
    originalMetadata.assign(3, "LC1:0:5:-20");
    metadata.clear(); metadata["liao"] = "LC1:0:4:-13";
    offer("li'ao", "liao\t1");
    CHECK(value.candidates[0] == originals[0] && value.comments[0].empty());
    CHECK(engine.candidates(generation, 1, 1) == std::vector<std::string>({"离我", "纠错 · liao"}));
    // A same-text original at slot 0 is not promoted into correctionPromoted_ either.
    originals[0] = "离我";
    offer("li'ao", "liao\t1");
    CHECK(value.candidates[0] == "离我" && value.comments[0].empty());
    CHECK(engine.candidates(generation, 1, 1) == std::vector<std::string>({"离我", "纠错 · liao"}));
    // double_pinyin* keeps normal top-1 competition; the apostrophe guard is lince-only.
    originals = {"李敖", "离奥", "李傲"};
    currentSchema = "double_pinyin";
    offer("li'ao", "liao\t1");
    CHECK(value.candidates[0] == "离我" && value.comments[0] == "纠错 · liao");
    engine.stop();
}
void testRelaxUnsegmentableProbeContract() {
    TemporaryDirectory dir;
    const auto sharedDir = dir.path() / "shared";
    const auto userDir = dir.path() / "user";
    std::filesystem::create_directories(sharedDir);
    std::filesystem::create_directories(userDir);
    static std::map<RimeSessionId, std::string> inputs;
    static std::map<RimeSessionId, std::map<std::string, bool>> options;
    static std::vector<std::string> originals;
    static std::map<std::string, std::string> decoded;
    static std::map<std::string, std::string> metadata;
    static std::vector<std::string> originalMetadata;
    static std::string currentSchema, rootInput;
    static RimeSessionId liveSession = 0, lastCreated = 0;
    inputs.clear(); options.clear(); metadata.clear(); originalMetadata.clear();
    currentSchema = "lince"; rootInput.clear(); liveSession = lastCreated = 0;
    const std::string raw8 = "abcdefgh";
    const std::string raw7 = "abcdefg";
    const std::string raw8Apostrophe = "abcd'efg";
    const std::string variant8 = "abcdefgi";
    const std::string variant8b = "abcdefgj";
    const std::string variant7 = "abcdefh";
    const std::string variant7NoApostrophe = "abcdefg";
    decoded = {{variant8, "短词结果"}, {variant8b, "短词备选"}, {variant7, "短词结果"},
        {variant7NoApostrophe, "撇号结果"}};
    f = {}; f.schema = "lince"; f.schemas = {{"lince", "Lince"}};
    f.contextualSuggestionsPresent = true; f.contextualSuggestions = false;
    f.grammarLanguage = "qwen-zh-hans";
    auto a = api();
    a.create_session = []() -> RimeSessionId { return lastCreated = 6 + ++f.created; };
    a.select_schema = [](RimeSessionId, const char*) -> Bool { return true; };
    a.get_current_schema = [](RimeSessionId, char* id, size_t size) -> Bool {
        std::strncpy(id, currentSchema.c_str(), size); id[size - 1] = '\0'; return true;
    };
    a.set_option = [](RimeSessionId id, const char* key, Bool value) { options[id][key] = value; };
    a.get_option = [](RimeSessionId id, const char* key) -> Bool { return options[id][key]; };
    a.get_input = [](RimeSessionId id) -> const char* { return inputs[id].c_str(); };
    a.get_caret_pos = [](RimeSessionId id) -> size_t { return inputs[id].size(); };
    a.set_input = [](RimeSessionId id, const char* value) -> Bool { inputs[id] = value; return true; };
    a.clear_composition = [](RimeSessionId id) { inputs[id].clear(); };
    a.get_context = [](RimeSessionId id, RimeContext* ctx) -> Bool {
        static RimeCandidate words[8];
        auto& input = inputs[id];
        const bool probe = id != liveSession;
        const bool variantInput = input != rootInput;
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        ctx->composition.preedit = input.data();
        ctx->composition.length = ctx->composition.sel_end = ctx->composition.cursor_pos = static_cast<int>(input.size());
        ctx->menu.page_size = 3;
        const int menuSize = found != decoded.end() ? 1 : std::min(3, static_cast<int>(originals.size()));
        ctx->menu.num_candidates = input.empty() ? 0 : menuSize;
        ctx->menu.is_last_page = found != decoded.end();
        for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i) {
            const char* word = found != decoded.end() ? found->second.c_str() : originals[i].c_str();
            words[i] = {const_cast<char*>(word), nullptr, nullptr};
        }
        if (probe) {
            if (found != decoded.end() && metadata.count(input)) {
                words[0].comment = const_cast<char*>(metadata[input].c_str());
            } else if (!variantInput) {
                for (int i = 0; i < ctx->menu.num_candidates && i < 8; ++i)
                    if (static_cast<size_t>(i) < originalMetadata.size())
                        words[i].comment = const_cast<char*>(originalMetadata[i].c_str());
            }
        }
        ctx->menu.candidates = words;
        ctx->commit_text_preview = ctx->menu.num_candidates ? words[0].text : nullptr;
        return true;
    };
    a.candidate_list_from_index = [](RimeSessionId id, RimeCandidateListIterator* it, int offset) -> Bool {
        it->ptr = reinterpret_cast<void*>(id); it->index = offset - 1; return true;
    };
    a.candidate_list_next = [](RimeCandidateListIterator* it) -> Bool {
        const auto id = reinterpret_cast<RimeSessionId>(it->ptr);
        const auto& input = inputs[id];
        const bool probe = id != liveSession;
        const bool variantInput = input != rootInput;
        const auto found = variantInput ? decoded.find(input) : decoded.end();
        if (found != decoded.end()) {
            if (++it->index >= 1) return false;
            const char* comment = probe && metadata.count(input) ? metadata[input].c_str() : nullptr;
            it->candidate = {const_cast<char*>(found->second.c_str()), const_cast<char*>(comment), nullptr};
            return true;
        }
        if (++it->index >= static_cast<int>(originals.size())) return false;
        it->candidate = {originals[it->index].data(), nullptr, nullptr};
        if (probe && !variantInput && static_cast<size_t>(it->index) < originalMetadata.size())
            it->candidate.comment = originalMetadata[it->index].data();
        return true;
    };
    Engine engine(&a);
    engine.start(sharedDir.string(), userDir.string());
    int64_t generation = 1;
    auto value = engine.begin(generation, "editor");
    liveSession = lastCreated;
    auto setModel = [&](bool on) {
        f.contextualSuggestions = on;
        std::error_code ec;
        const auto gram = userDir / "qwen-zh-hans.gram";
        if (on) std::ofstream(gram) << "gram";
        else std::filesystem::remove(gram, ec);
        CHECK(engine.deploy());
        ++generation;
        value = engine.begin(generation, "editor");
        liveSession = lastCreated;
        CHECK(engine.contextualModelActive(currentSchema) == on);
    };
    auto prepare = [&](size_t rawLength, const std::string& topWeight) {
        originals = {"长原首选", "长原次选", "长原三选"};
        originalMetadata.assign(3, "LC1:0:" + std::to_string(rawLength) + ":" + topWeight);
        metadata.clear();
    };
    auto offer = [&](const std::string& raw, const std::string& variants) {
        rootInput = raw;
        inputs[liveSession] = raw;
        value = engine.action(generation, value.revision, 19, 0, variants);
        CHECK(value.gate == Ready);
    };
    auto hasCorrection = [&](const std::string& variant) {
        const auto all = engine.candidates(generation, 0, 64);
        return std::find(all.begin(), all.end(), "纠错 · " + variant) != all.end();
    };

    // a) Without the header, model-on full-pinyin keeps the 2.0 cap at length 8.
    setModel(true);
    prepare(8, "-30"); metadata[variant8] = "LC1:0:8:0";
    offer(raw8, variant8 + "\t2.001");
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(!hasCorrection(variant8));

    // b) Exact first-line header with model-on and length 8 probes up to 4.5,
    // without counting the header as a tried variant.
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t4.0");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant8));
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t4.5");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant8));
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t4.501");
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(!hasCorrection(variant8));

    // c) Length 7 is one below the boundary and keeps the 2.0 cap.
    prepare(7, "-30"); metadata[variant7] = "LC1:0:7:0";
    offer(raw7, "#relax-unsegmentable\n" + variant7 + "\t2.001");
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(!hasCorrection(variant7));
    offer(raw7, "#relax-unsegmentable\n" + variant7 + "\t2.0");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant7));

    // d) Model-off ignores the header and keeps the 2.0 cap.
    setModel(false);
    prepare(8, "-30"); metadata[variant8] = "LC1:0:8:0";
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t2.001");
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(!hasCorrection(variant8));
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t2.0");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant8));

    // e) A header on line 2 or with trailing space never activates the protocol.
    setModel(true);
    prepare(8, "-30");
    metadata[variant8] = "LC1:0:8:0"; metadata[variant8b] = "LC1:0:8:0";
    offer(raw8, variant8 + "\t2.0\n#relax-unsegmentable\n" + variant8b + "\t4.0");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant8));
    CHECK(!hasCorrection(variant8b));
    offer(raw8, "#relax-unsegmentable \n" + variant8b + "\t4.0");
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(!hasCorrection(variant8b));

    // f) double_pinyin keeps probing 3.0/3.5 with the header present.
    currentSchema = "double_pinyin";
    prepare(8, "-30"); metadata[variant8] = "LC1:0:8:0";
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t3.0");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant8));
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t3.5");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant8));
    currentSchema = "lince";

    // g) Relaxed probing still honors apostrophe top protection and the 6.0 drop window.
    prepare(8, "-30"); metadata[variant7NoApostrophe] = "LC1:0:7:-1";
    offer(raw8Apostrophe, "#relax-unsegmentable\n" + variant7NoApostrophe + "\t0");
    CHECK(value.candidates[0] == originals[0] && value.comments[0].empty());
    CHECK(hasCorrection(variant7NoApostrophe));
    prepare(8, "-12"); metadata[variant8] = "LC1:0:8:0";
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t4.0");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(hasCorrection(variant8));
    offer(raw8, "#relax-unsegmentable\n" + variant8 + "\t4.5");
    CHECK(engine.correctionDiagnostics().variantsTried == 1);
    CHECK(!hasCorrection(variant8));

    // h) A header-only payload is a no-op with zero tried variants and no correction.
    prepare(8, "-30");
    offer(raw8, "#relax-unsegmentable");
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(engine.candidates(generation, 0, 64).size() == originals.size() * 2);
    offer(raw8, "#relax-unsegmentable\n");
    CHECK(engine.correctionDiagnostics().variantsTried == 0);
    CHECK(engine.candidates(generation, 0, 64).size() == originals.size() * 2);
    engine.stop();
}
void testOptionalInputStatistics() {
    f = {}; auto a = api();
    // The operation consumes its input. Statistics must describe the state BEFORE it.
    a.process_key = [](RimeSessionId, int, int mask) -> Bool {
        ++f.keys; f.mask = mask; f.rawInput.clear(); return false;
    };
    a.select_candidate_on_current_page = [](RimeSessionId, size_t index) -> Bool {
        f.selected = static_cast<int>(index); f.rawInput.clear(); f.commit = "你"; return true;
    };
    a.select_candidate = [](RimeSessionId, size_t index) -> Bool {
        f.selectedGlobal = index; f.rawInput.clear(); f.commit = "好"; return true;
    };
    a.get_caret_pos = [](RimeSessionId) -> size_t { throw std::runtime_error("statistics must not read the caret"); };
    Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor");
    f.rawInput = "ni";
    value = engine.key(1, 'n', 0, false);
    CHECK(value.inputStatistics == -1 && f.rawReads == 0);
    value = engine.action(1, value.revision, 13, 0, "");
    CHECK(value.inputStatistics == -1 && f.rawReads == 0);

    f.rawInput = "汉é🙂"; // 4 UTF-16 code units, not 3 code points or 9 UTF-8 bytes.
    value = engine.key(1, 'x', 0, false, true);
    CHECK(value.inputStatistics == 8 && value.commit.empty() && f.rawReads == 1 && f.rawInput.empty());
    f.rawInput = "/abc"; f.commit = "命令结果";
    value = engine.key(1, 'x', 0, true, true);
    CHECK(value.inputStatistics == 9 && value.commit == "命令结果" && f.rawReads == 2);
    CHECK((f.mask & (1 << 30)) != 0 && f.freedCommit == 1);
    value = engine.key(1, 'x', 0, true);
    CHECK(value.inputStatistics == -1 && value.commit.empty() && f.rawReads == 2 && f.freedCommit == 1);

    f.rawInput = "pin";
    value = engine.action(1, value.revision, 1, 0, "", true);
    CHECK(value.inputStatistics == 6 && value.commit == "你" && f.selected == 0 && f.rawReads == 3);
    f.rawInput = "hao";
    value = engine.action(1, value.revision, 11, 2, "", true);
    CHECK(value.inputStatistics == 6 && value.commit == "好" && f.selectedGlobal == 2 && f.rawReads == 4);
    const auto reads = f.rawReads;
    CHECK(engine.action(1, value.revision - 1, 1, 0, "", true).inputStatistics == -1);
    CHECK(engine.key(0, 'x', 0, false, true).inputStatistics == -1);
    f.maintenance = true; CHECK(engine.key(1, 'x', 0, false, true).inputStatistics == -1); f.maintenance = false;
    CHECK(f.rawReads == reads);
    a.get_input = nullptr;
    CHECK(engine.key(1, 'x', 0, false, true).inputStatistics == -1 && f.rawReads == reads);
    a.get_input = [](RimeSessionId) -> const char* { throw std::runtime_error("optional observation failed"); };
    const auto keys = f.keys;
    CHECK(engine.key(1, 'x', 0, false, true).inputStatistics == -1 && f.keys == keys + 1);
    a.get_input = [](RimeSessionId) -> const char* { ++f.rawReads; return nullptr; };
    CHECK(engine.key(1, 'x', 0, false, true).inputStatistics == 0 && f.rawReads == reads + 1);
    engine.begin(2, "private-editor", true);
    CHECK(engine.key(2, 'x', 0, false, true).inputStatistics == -1 && f.rawReads == reads + 1);
    engine.stop();
}

void testInputStatisticsUnicodeAndPresentationReuse() {
    f = {}; auto a = api();
    a.process_key = [](RimeSessionId, int, int) -> Bool { ++f.keys; return false; };
    Engine engine(&a); engine.start("shared", "user");
    auto previous = engine.begin(1, "editor");
    const std::vector<std::pair<std::string, int64_t>> cases = {
        {"", 0}, {"n", 2}, {"/你好", 7}, {"汉é🙂", 8},
        {"\x80", 2}, {"/\xf0\x9f", 2}, {"\xc0\xaf", 2}, {"\xed\xa0\x80", 2}, {"\xf4\x8f\xbf\xbf", 4}
    };
    for (const auto& [text, expected] : cases) {
        f.rawInput = text;
        const auto current = engine.key(1, 'x', 0, true, true);
        CHECK(current.inputStatistics == expected && current.commit.empty());
        CHECK(current.canReusePresentation(previous));
        CHECK(current.revision > previous.revision);
        previous = current;
    }
    CHECK(f.rawReads == static_cast<int>(cases.size()));
    const auto disabled = engine.key(1, 'x', 0, true);
    CHECK(disabled.inputStatistics == -1 && disabled.canReusePresentation(previous));
    CHECK(f.rawReads == static_cast<int>(cases.size()));
    engine.stop();
}

void testSyncCompletion() {
    f = {}; auto a = api();
    a.sync_user_data = []() -> Bool {
        ++f.syncCalls;
        if (f.userDbHeld) return false; // Destroying a session does not run Lua GC.
        if (f.syncThrows) throw std::runtime_error("injected sync failure");
        f.syncPending = f.syncLaunch;
        return f.syncLaunch;
    };
    a.join_maintenance_thread = [] {
        if (!f.syncPending) return;
        std::thread worker([] {
            for (const auto& message : f.syncMessages)
                f.callback(f.context, 0, "deploy", message.c_str());
        });
        worker.join();
        f.syncPending = false;
    };
    Engine engine(&a); engine.start("shared", "user"); engine.begin(1, "editor");
    f.userDbHeld = true;
    CHECK(engine.sync());
    CHECK(f.setups == 1 && f.initialized == 2 && f.finalized == 1);
    CHECK(engine.key(1, 'n', 0, false).gate == NoSession && f.keys == 0);
    CHECK(engine.begin(2, "editor").gate == Ready && f.created == 2);
    f.syncMessages = {"start", "failure"};
    CHECK(!engine.sync()); CHECK(engine.begin(3, "editor").gate == DeployFailed);
    f.syncMessages = {"start", "success"};
    CHECK(engine.sync()); CHECK(engine.begin(4, "editor").gate == Ready);
    f.syncMessages = {"start", "failure", "success"};
    CHECK(!engine.sync()); CHECK(engine.begin(5, "editor").gate == DeployFailed);
    f.syncMessages = {"start"}; CHECK(!engine.sync());
    f.syncMessages = {"start", "success", "start"}; CHECK(!engine.sync());
    f.syncLaunch = false;
    f.callback(f.context, 0, "deploy", "success"); // An old completion is not this attempt's result.
    CHECK(!engine.sync());
    f.syncLaunch = true; f.syncThrows = true;
    bool threw = false;
    try { engine.sync(); } catch (const std::runtime_error&) { threw = true; }
    CHECK(threw);
    f.syncThrows = false; f.syncMessages = {"start", "success"};
    CHECK(engine.sync()); CHECK(engine.begin(6, "editor").gate == Ready);
    f.failStartup = true;
    const int callsBeforeFailedStartup = f.syncCalls;
    CHECK(!engine.sync() && f.syncCalls == callsBeforeFailedStartup);
    CHECK(engine.begin(7, "editor").gate == DeployFailed);
    f.failStartup = false;
    CHECK(engine.sync()); CHECK(engine.begin(8, "editor").gate == Ready);
    const int calls = f.syncCalls;
    f.maintenance = true; CHECK(!engine.sync() && f.syncCalls == calls); f.maintenance = false;
    engine.stop(); CHECK(!engine.sync() && f.syncCalls == calls);
}
RimeLeversApi userDictApi{};
RimeModule userDictModule{};
void testUserDictionaryRestore() {
    f = {}; auto a = api();
    RIME_STRUCT_INIT(RimeLeversApi, userDictApi);
    userDictModule.get_api = [] { return reinterpret_cast<RimeCustomApi*>(&userDictApi); };
    a.find_module = [](const char* name) -> RimeModule* {
        return std::strcmp(name, "levers") == 0 ? &userDictModule : nullptr;
    };
    // Only restore is provided: unrelated schema selection APIs must not be required.
    userDictApi.restore_user_dict = [](const char* path) -> Bool {
        CHECK(!f.userDbHeld && f.destroyed == f.created);
        CHECK(std::string(path) == "snapshot.userdb.txt");
        return true;
    };
    Engine engine(&a); engine.start("shared", "user"); engine.begin(1, "editor");
    f.userDbHeld = true;
    CHECK(engine.restoreUserDictionary("snapshot.userdb.txt"));
    CHECK(f.setups == 1 && f.initialized == 2 && f.finalized == 1);
    CHECK(engine.key(1, 'n', 0, false).gate == NoSession && f.keys == 0);
    CHECK(engine.begin(2, "editor").gate == Ready);
    userDictApi.restore_user_dict = [](const char*) -> Bool { return false; };
    CHECK(!engine.restoreUserDictionary("bad.userdb.txt"));
    CHECK(engine.begin(3, "editor").gate == Ready);
    userDictApi.restore_user_dict = [](const char*) -> Bool { throw std::runtime_error("restore failure"); };
    bool threw = false;
    try { engine.restoreUserDictionary("snapshot.userdb.txt"); } catch (const std::runtime_error&) { threw = true; }
    CHECK(threw && engine.begin(4, "editor").gate == Ready);
    userDictApi.data_size = offsetof(RimeLeversApi, restore_user_dict) - sizeof(userDictApi.data_size);
    const int finalized = f.finalized;
    threw = false;
    try { engine.restoreUserDictionary("snapshot.userdb.txt"); } catch (const std::runtime_error&) { threw = true; }
    CHECK(threw && f.finalized == finalized); // A shorter external API is rejected before stopping.
    f.maintenance = true; CHECK(!engine.restoreUserDictionary("snapshot.userdb.txt")); f.maintenance = false;
    engine.stop(); CHECK(!engine.restoreUserDictionary("snapshot.userdb.txt"));
}
void testSyncDirectoryIsReadFromRime() {
    f = {};
    f.syncDirectory = "/storage/emulated/0/rime/external-sync";
    auto a = api();
    a.sync_user_data = []() -> Bool {
        ++f.syncCalls;
        if (f.callback) f.callback(f.context, 0, "deploy", "success");
        return true;
    };
    Engine engine(&a);
    engine.start("shared", "/storage/emulated/0/rime/profile");
    CHECK(engine.syncDir() == f.syncDirectory);
    CHECK(engine.sync());
    CHECK(f.syncCalls == 1);
    CHECK(engine.syncDir() == f.syncDirectory);
    engine.stop();
}
void testPresentationReuse() {
    Snapshot old;
    old.generation = 7; old.revision = 9; old.optionsRevision = 2; old.gate = Ready;
    old.commit = "previous commit"; old.preedit = "ni"; old.schema = "test"; old.schemaName = "Test";
    old.preview = "你"; old.candidates = {"你"}; old.comments = {""}; old.labels = {"1 "}; old.tabs = {"ni"};
    Snapshot current = old; current.commit.clear(); current.handled = false; ++current.revision;
    CHECK(current.canReusePresentation(old) && current.canCachePresentation());
    auto reject = [&](Snapshot changed) { CHECK(!changed.canReusePresentation(old)); };
    auto changed = current; changed.handled = true; reject(changed);
    changed = current; changed.commit = "new commit"; reject(changed);
    changed = current; ++changed.generation; reject(changed);
    changed = current; ++changed.optionsRevision; reject(changed);
    changed = current; changed.gate = Stale; reject(changed);
    changed = current; changed.ascii = true; reject(changed);
    changed = current; ++changed.page; reject(changed);
    changed = current; changed.lastPage = !changed.lastPage; reject(changed);
    changed = current; ++changed.cursor; reject(changed);
    changed = current; ++changed.highlighted; reject(changed);
    changed = current; changed.preedit += "x"; reject(changed);
    changed = current; changed.schema += "x"; reject(changed);
    changed = current; changed.schemaName += "x"; reject(changed);
    changed = current; changed.preview += "x"; reject(changed);
    changed = current; changed.candidates[0] += "x"; reject(changed);
    changed = current; changed.comments[0] += "x"; reject(changed);
    changed = current; changed.labels[0] += "x"; reject(changed);
    changed = current; changed.tabs[0] += "x"; reject(changed);
    Snapshot large; large.gate = Ready; large.preedit.assign(64 * 1024, 'x');
    CHECK(large.canCachePresentation());
    large.preedit.push_back('x'); CHECK(!large.canCachePresentation());
    large.preedit.clear(); large.commit.assign(64 * 1024 + 1, 'x'); CHECK(!large.canCachePresentation());
    large.commit.clear(); large.candidates.resize(1025); CHECK(!large.canCachePresentation());
    current.gate = NoSession; CHECK(!current.canCachePresentation());
}
void testUnicode() {
    std::u16string decoded;
    CHECK(utf16("你😀", decoded) && decoded.size() == 3);
    CHECK(!utf16("\xc0\xaf", decoded)); CHECK(!utf16("\xed\xa0\x80", decoded));
    CHECK(!utf16("\xf4\x90\x80\x80", decoded)); CHECK(!utf16("\xe4\xbd", decoded));
}
void testOptionInvalidation() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto initial = engine.begin(1, "editor");
    CHECK(engine.key(1, 'n', 0, false).optionsRevision == initial.optionsRevision);
    f.callback(f.context, 7, "option", "ascii_mode");
    auto changed = engine.key(1, 'i', 0, false);
    CHECK(changed.optionsRevision > initial.optionsRevision);
    f.callback(f.context, 7, "schema", "second");
    CHECK(engine.key(1, 'i', 0, false).optionsRevision > changed.optionsRevision);
    CHECK(engine.begin(2, "second").optionsRevision > changed.optionsRevision);
    engine.stop();
}
void testStatusCache() {
    {
        f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
        auto initial = engine.begin(1, "editor");
        CHECK(initial.schema == "test" && initial.schemaName == "Test" && !initial.ascii);
        CHECK(f.statusReads == 1 && f.freedStatus == 1);
        CHECK(initial.hostContextAllowed && f.hostPermissionReads == 2);
        f.tabSpan = 4;
        auto dynamic = engine.key(1, 'n', 0, false);
        CHECK(dynamic.revision > initial.revision && dynamic.preedit == "ni" && dynamic.tabs[0] == "ni");
        CHECK(f.statusReads == 1); // Dynamic context/tabs never come from the status cache.
        CHECK(f.hostPermissionReads == 2); // Stable options reuse the native privacy decision.

        f.schema = "second"; f.schemaName = "Second"; f.ascii = true;
        f.callback(f.context, 7, "schema", "second");
        auto changed = engine.key(1, 'i', 0, false);
        CHECK(changed.schema == "second" && changed.schemaName == "Second" && changed.ascii);
        CHECK(f.statusReads == 2);
        CHECK(f.hostPermissionReads == 4);

        f.contextNotifications = 1;
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 3);
        f.tabsNotifications = 1;
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 4);

        f.callback(f.context, 7, "option", "late_once");
        f.statusNotifications = 1;
        f.commit = "once";
        auto retried = engine.key(1, 'x', 0, false);
        CHECK(f.statusReads == 6 && retried.commit == "once" && f.freedCommit == 1);
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 6); // Stable reread was cached.

        f.callback(f.context, 7, "option", "continuous");
        f.statusNotifications = 2;
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 8); // At most one reread.
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 9); // Unstable result was not cached.

        f.callback(f.context, 7, "option", "failure");
        f.statusFailures = 1;
        auto failed = engine.key(1, 'x', 0, false);
        CHECK(f.statusReads == 10 && failed.schema.empty() && failed.schemaName.empty() && !failed.ascii &&
              !failed.hostContextAllowed);
        auto recovered = engine.key(1, 'x', 0, false);
        CHECK(f.statusReads == 11 && recovered.schema == "second" && recovered.schemaName == "Second" &&
              recovered.ascii && recovered.hostContextAllowed);
        CHECK(f.freedStatus == f.statusReads - 1);
        engine.stop();
    }
    {
        f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
        engine.begin(1, "editor"); CHECK(f.statusReads == 1 && f.created == 1);
        engine.key(0, 'x', 0, false); // A stale request cannot evict the current editor's status.
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 1);
        f.maintenance = true;
        CHECK(engine.key(1, 'x', 0, false).gate == Maintenance);
        f.maintenance = false;
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 2);
        engine.begin(2, "editor"); CHECK(f.statusReads == 3 && f.created == 1); // Same native session, new generation.
        engine.end(2);
        engine.begin(3, "editor"); CHECK(f.statusReads == 4);
        CHECK(engine.deploy());
        engine.begin(4, "editor"); CHECK(f.statusReads == 5);
        engine.stop(); engine.stop();
        engine.start("shared", "user");
        engine.begin(5, "editor"); CHECK(f.statusReads == 6);
        engine.stop();
    }
    {
        f = {}; f.schema.assign(32 * 1024, 's'); f.schemaName.assign(32 * 1024, 'n');
        auto a = api(); Engine engine(&a); engine.start("shared", "user");
        auto exact = engine.begin(1, "editor");
        CHECK(exact.schema.size() == 32 * 1024 && exact.schemaName.size() == 32 * 1024);
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 1); // Exact budget is cacheable.
        f.schemaName.push_back('x'); f.callback(f.context, 7, "option", "oversize");
        auto large = engine.key(1, 'x', 0, false);
        CHECK(large.schemaName.size() == 32 * 1024 + 1 && f.statusReads == 2);
        engine.key(1, 'x', 0, false); CHECK(f.statusReads == 3); // Full fields returned, never cached.
        engine.stop();
    }
}
void testCandidateIteratorFailureDoesNotReclosePartialApiState() {
    // The pinned API frees the previous text/comment before copying the next
    // candidate. An exception from next() does not guarantee end() is safe.
    for (const int offset : {0, 1}) {
        f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
        engine.begin(1, "editor");
        a.candidate_list_next = [](RimeCandidateListIterator* iter) -> Bool {
            if (++iter->index > 0) throw std::bad_alloc();
            iter->candidate.text = const_cast<char*>("first");
            iter->candidate.comment = const_cast<char*>("");
            return true;
        };
        bool failed = false;
        try { engine.candidates(1, offset, 2); }
        catch (const std::bad_alloc&) { failed = true; }
        CHECK(failed);
        CHECK(f.freedIterator == 0);
        engine.stop();
    }
}
void testFrontendWritesOnlySaveableOptions() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor.one");
    // A switch listed in switcher/save_options is written where librime restores it.
    value = engine.action(1, value.revision, 8, 1, "s2t");
    CHECK(f.savedOptions.size() == 1 && f.savedOptions["var/option/s2t"] && f.userConfigWrites == 1);
    value = engine.action(1, value.revision, 8, 0, "s2t");
    CHECK(f.savedOptions.size() == 1 && !f.savedOptions["var/option/s2t"] && f.userConfigWrites == 2);
    // Everything else stays a session-local option.
    value = engine.action(1, value.revision, 8, 1, "tone_hint");
    CHECK(f.savedOptions.size() == 1 && f.userConfigWrites == 2);
    value = engine.action(1, value.revision, 18, 1, "");
    CHECK(f.savedOptions.size() == 1 && f.userConfigWrites == 2);
    // A deployment can change the list; the next toggle reads it again.
    f.saveOptions = {"tone_hint"}; engine.deploy(); value = engine.begin(2, "editor.two");
    value = engine.action(2, value.revision, 8, 1, "tone_hint");
    CHECK(f.savedOptions.size() == 2 && f.savedOptions["var/option/tone_hint"]);
    value = engine.action(2, value.revision, 8, 1, "s2t");
    CHECK(!f.savedOptions["var/option/s2t"] && f.userConfigWrites == 3);
    engine.stop();
}
void testAsciiToggleSharesSavedOptionRule() {
    f = {}; f.saveOptions = {"ascii_mode"};
    auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor.one");
    value = engine.action(1, value.revision, 6, 0, "");
    CHECK(value.ascii && f.savedOptions.size() == 1);
    CHECK(f.savedOptions["var/option/ascii_mode"] && f.userConfigWrites == 1);
    // A stale menu request must neither toggle the current session nor save a preference.
    CHECK(engine.action(1, value.revision - 1, 6, 0, "").gate == Stale);
    CHECK(f.ascii && f.userConfigWrites == 1);
    value = engine.action(1, value.revision, 6, 0, "");
    CHECK(!value.ascii && !f.savedOptions["var/option/ascii_mode"] && f.userConfigWrites == 2);
    // Both frontend entry points write the same preference, in both directions.
    value = engine.action(1, value.revision, 8, 1, "ascii_mode");
    CHECK(value.ascii && f.savedOptions["var/option/ascii_mode"] && f.userConfigWrites == 3);
    value = engine.action(1, value.revision, 6, 0, "");
    CHECK(!value.ascii && !f.savedOptions["var/option/ascii_mode"] && f.userConfigWrites == 4);
    // Removing the option from the deployed list makes future toggles session-local.
    f.saveOptions.clear(); engine.deploy(); value = engine.begin(2, "editor.two");
    value = engine.action(2, value.revision, 6, 0, "");
    CHECK(value.ascii && !f.savedOptions["var/option/ascii_mode"] && f.userConfigWrites == 4);
    engine.stop();
}
void testInitialOptionsPreserveSavedChoices() {
    const TemporaryDirectory temporary;
    const auto user = temporary.path() / "user";
    std::filesystem::create_directories(user);
    f = {}; f.saveOptions = {"prediction", "emoji", "ascii_mode"};
    f.initialOptions = {{"prediction", true}, {"emoji", true}, {"not_saved", true}};
    auto a = api(); Engine engine(&a);
    engine.start("shared", user.string());
    CHECK(f.savedOptions.size() == 2 && f.savedOptions["var/option/prediction"] &&
          f.savedOptions["var/option/emoji"] && f.userConfigWrites == 2);
    CHECK(std::filesystem::is_regular_file(user / "user.yaml"));
    auto state = engine.begin(1, "editor.one");
    state = engine.action(1, state.revision, 8, 0, "prediction");
    state = engine.action(1, state.revision, 8, 0, "emoji");
    engine.stop();
    const auto writes = f.userConfigWrites;
    engine.start("shared", user.string());
    CHECK(!f.savedOptions["var/option/prediction"] && !f.savedOptions["var/option/emoji"]);
    CHECK(f.userConfigWrites == writes); // Explicit false survives restart and redeployment.
    CHECK(engine.deploy());
    CHECK(f.userConfigWrites == writes && !f.savedOptions["var/option/prediction"]);
    engine.stop();
    f = {}; f.initialOptions = {{"not_saved", true}};
    engine.start("shared", user.string());
    CHECK(f.userConfigOpens == 0 && f.userConfigWrites == 0); // No opt-in: external schemas unchanged.
    engine.stop();
}
std::string readTextFile(const std::filesystem::path& path) {
    std::ifstream input(path, std::ios::binary);
    std::ostringstream output;
    output << input.rdbuf();
    return output.str();
}
void testSavedOptionsFlushUserYamlAtomically() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto shared = temporary.path() / "shared", user = temporary.path() / "user";
    fs::create_directories(shared); fs::create_directories(user);
    f = {}; f.saveOptions = {"ascii_mode"};
    f.userConfigRoot = fakeConfigNode(FakeConfigNode::Type::Map);
    auto var = fakeConfigNode(FakeConfigNode::Type::Map);
    var->map["previously_selected_schema"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "direct_smoke");
    auto access = fakeConfigNode(FakeConfigNode::Type::Map);
    access->map["direct_smoke"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "123");
    var->map["schema_access_time"] = access;
    f.userConfigRoot->map["var"] = var;
    f.userConfigRoot->map["custom"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "value with spaces");
    f.userConfigRoot->map["null_lower"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "null");
    f.userConfigRoot->map["null_title"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "Null");
    f.userConfigRoot->map["null_upper"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "NULL");
    f.userConfigRoot->map["null_tilde"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "~");
    auto labels = fakeConfigNode(FakeConfigNode::Type::List);
    labels->list.push_back(fakeConfigNode(FakeConfigNode::Type::Scalar, "first"));
    labels->list.push_back(fakeConfigNode(FakeConfigNode::Type::Scalar, "two words"));
    f.userConfigRoot->map["labels"] = labels;
    auto a = api(); Engine engine(&a); engine.start(shared.string(), user.string());
    auto value = engine.begin(1, "editor.one");
    value = engine.action(1, value.revision, 8, 1, "ascii_mode");
    const auto target = user / "user.yaml";
    const auto first = readTextFile(target);
    CHECK(first.find("ascii_mode: true\n") != std::string::npos);
    CHECK(first.find("previously_selected_schema: direct_smoke\n") != std::string::npos);
    CHECK(first.find("schema_access_time:\n") != std::string::npos);
    CHECK(first.find("custom: \"value with spaces\"\n") != std::string::npos);
    CHECK(first.find("null_lower: \"null\"\n") != std::string::npos);
    CHECK(first.find("null_title: \"Null\"\n") != std::string::npos);
    CHECK(first.find("null_upper: \"NULL\"\n") != std::string::npos);
    CHECK(first.find("null_tilde: \"~\"\n") != std::string::npos);
    CHECK(first.find("labels:\n  - first\n  - \"two words\"\n") != std::string::npos);
    value = engine.action(1, value.revision, 8, 0, "ascii_mode");
    const auto second = readTextFile(target);
    CHECK(second.find("ascii_mode: false\n") != std::string::npos);
    CHECK(second.find("ascii_mode: true\n") == std::string::npos);
    CHECK(second.find("previously_selected_schema: direct_smoke\n") != std::string::npos);
    CHECK(!fs::exists(user / "user.yaml.direct-rime.tmp"));
    engine.stop();
}
void testSavedOptionsFlushFailsClosedForUnaddressableKeys() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto shared = temporary.path() / "shared", user = temporary.path() / "user";
    fs::create_directories(shared); fs::create_directories(user);
    f = {}; f.saveOptions = {"ascii_mode"};
    f.userConfigRoot = fakeConfigNode(FakeConfigNode::Type::Map);
    f.userConfigRoot->map["bad/key"] = fakeConfigNode(FakeConfigNode::Type::Scalar, "must not be dropped");
    auto a = api(); Engine engine(&a); engine.start(shared.string(), user.string());
    auto value = engine.begin(1, "editor.one");
    engine.action(1, value.revision, 8, 1, "ascii_mode");
    CHECK(f.savedOptions["var/option/ascii_mode"]);
    CHECK(!fs::exists(user / "user.yaml"));
    CHECK(!fs::exists(user / "user.yaml.direct-rime.tmp"));
    engine.stop();
}
void testSavedOptionsFlushRetriesAfterWriteFailure() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto shared = temporary.path() / "shared", user = temporary.path() / "user";
    fs::create_directories(shared);
    // Keep the user path as a plain file first: opening user.yaml.direct-rime.tmp then fails,
    // without preventing the fake in-memory user config write itself.
    { std::ofstream blocker(user, std::ios::binary); blocker << "not a directory\n"; }
    f = {}; f.saveOptions = {"ascii_mode"};
    auto a = api(); Engine engine(&a); engine.start(shared.string(), user.string());
    auto value = engine.begin(1, "editor.one");
    value = engine.action(1, value.revision, 8, 1, "ascii_mode");
    CHECK(f.savedOptions["var/option/ascii_mode"]);
    const auto target = user / "user.yaml";
    CHECK(!fs::exists(target));
    // Rebinding must not re-prime the persisted-state cache from dirty memory or drop
    // the failed write. After the filesystem recovers, the next bind retries it.
    engine.begin(2, "editor.one");
    CHECK(!fs::exists(target));
    fs::remove(user);
    fs::create_directories(user);
    engine.begin(3, "editor.one");
    CHECK(fs::exists(target));
    CHECK(readTextFile(target).find("ascii_mode: true\n") != std::string::npos);
    engine.stop();
}

void testDirtyPrimeStillFlushesPendingSaveOption() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto shared = temporary.path() / "shared", user = temporary.path() / "user";
    fs::create_directories(shared); fs::create_directories(user);
    f = {}; f.saveOptions = {"ascii_mode"};
    // The first begin cannot establish a baseline. A Switcher write then dirties memory
    // before the retry can prime it; that write must still be treated as unpersisted.
    f.userConfigOpenFailures = 1;
    auto a = api(); Engine engine(&a); engine.start(shared.string(), user.string());
    engine.begin(1, "editor.one");
    const auto target = user / "user.yaml";
    CHECK(!fs::exists(target));
    f.internalSaveOptionOnNextKey = true;
    engine.key(1, 'n', 0, false);
    CHECK(fs::exists(target));
    CHECK(readTextFile(target).find("ascii_mode: true\n") != std::string::npos);
    engine.stop();
}

void testDirtyPrimeFlushFailureKeepsBaselineUnknown() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto shared = temporary.path() / "shared", user = temporary.path() / "user";
    fs::create_directories(shared); fs::create_directories(user);
    f = {}; f.saveOptions = {"ascii_mode"};
    // The initial prime fails, then the first post-prime flush also fails. Because the
    // recovered baseline was read from already-dirty memory, the failure must turn it back
    // into "unknown" instead of treating that dirty value as persisted.
    f.userConfigOpenFailures = 1;
    auto a = api(); Engine engine(&a); engine.start(shared.string(), user.string());
    engine.begin(1, "editor.one");
    const auto target = user / "user.yaml";
    fs::create_directory(target);
    f.internalSaveOptionOnNextKey = true;
    engine.key(1, 'n', 0, false);
    CHECK(fs::is_directory(target));
    fs::remove(target);
    // The requeued notification alone is enough: the next key boundary must retry even
    // though this key does not perform another user-config write.
    engine.key(1, 'i', 0, false);
    CHECK(fs::exists(target));
    CHECK(readTextFile(target).find("ascii_mode: true\n") != std::string::npos);
    engine.stop();
}

void testInternalSwitcherSaveOptionFlushesUserYaml() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto shared = temporary.path() / "shared", user = temporary.path() / "user";
    fs::create_directories(shared); fs::create_directories(user);
    f = {}; f.saveOptions = {"ascii_mode"};
    auto a = api(); Engine engine(&a); engine.start(shared.string(), user.string());
    auto value = engine.begin(1, "editor.one");
    const auto target = user / "user.yaml";
    CHECK(!fs::exists(target));
    // Schema resets, inline ASCII and key bindings mutate context options without user-config writes.
    f.runtimeOptionOnNextKey = true;
    value = engine.key(1, 'n', 0, false);
    CHECK(f.ascii && !fs::exists(target));
    // Switcher writes the same option after its notification but before process_key returns.
    f.ascii = false; f.internalSaveOptionOnNextKey = true;
    value = engine.key(1, 'n', 0, false);
    CHECK(f.ascii && fs::exists(target));
    CHECK(readTextFile(target).find("ascii_mode: true\n") != std::string::npos);
    f.internalSaveOptionOnNextKey = true;
    value = engine.key(1, 'n', 0, false);
    CHECK(!f.ascii);
    CHECK(readTextFile(target).find("ascii_mode: false\n") != std::string::npos);
    engine.stop();
}
void testSettingsSessionPreservesEditorGenerationAndRejectsActiveEditors() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto settings = engine.beginSettings();
    CHECK(settings.gate == Ready && settings.generation == 0);
    engine.endSettings();
    CHECK(f.created == 1 && f.destroyed == 1);
    settings = engine.beginSettings();
    CHECK(settings.gate == Ready && settings.generation == 0);
    engine.endSettings();
    auto editor = engine.begin(1, "terminal");
    CHECK(editor.gate == Ready && f.clientApp == "terminal");
    editor = engine.key(1, 'n', 0, false);
    const auto created = f.created, destroyed = f.destroyed;
    CHECK(engine.beginSettings().gate == NoSession);
    engine.endSettings();
    CHECK(f.created == created && f.destroyed == destroyed);
    CHECK(engine.key(1, 'i', 0, false).gate == Ready);
    engine.end(1);
    CHECK(engine.beginSettings().gate == Ready);
    engine.endSettings();
    CHECK(engine.begin(2, "terminal").gate == Ready);
    engine.stop();
}
void testSessionReuseAndEditorIsolation() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    CHECK(engine.begin(1, "editor.one").gate == Ready && !f.noLearning);
    auto typed = engine.key(1, 'n', 0, false);
    CHECK(!typed.preedit.empty() && !typed.tabs.empty());
    // A new field in the same app reuses only the native session, never old input.
    f.commit = "must not cross editors";
    auto rebound = engine.begin(2, "editor.one");
    CHECK(f.created == 1 && f.destroyed == 0 && !f.noLearning && f.clientApp == "editor.one");
    CHECK(rebound.preedit.empty() && rebound.candidates.empty() && rebound.tabs.empty() && rebound.commit.empty());
    CHECK(f.freedCommit == 1 && f.clearedTabs == 1);
    CHECK(engine.key(1, 'i', 0, false).gate == Stale && f.keys == 1);
    CHECK(engine.action(1, typed.revision, 1, 0, "").gate == Stale && f.selected == -1);
    // Ending a field is idempotent and gates both key-down and key-up.
    engine.key(2, 'n', 0, false); f.commit = "unclaimed";
    CHECK(engine.end(2).gate == NoSession && f.noLearning && f.freedCommit == 2);
    const int clears = f.cleared;
    engine.end(2); CHECK(f.cleared == clears && f.destroyed == 0);
    CHECK(engine.key(2, 'i', 0, false).gate == NoSession && f.keys == 2);
    CHECK(engine.key(2, 'i', 0, true).gate == NoSession && f.keys == 2);
    CHECK(engine.begin(2, "editor.one").gate == Stale);
    // Returning from a non-editor restores the next field's learning policy.
    CHECK(engine.begin(3, "editor.one", false).gate == Ready && !f.noLearning);
    engine.end(2); CHECK(engine.key(3, 'n', 0, false).gate == Ready);
    CHECK(engine.sessionStats() == std::vector<int64_t>({1, 2, 1}));
    // Sensitive boundaries reconstruct Lua components as well as native input.
    CHECK(engine.begin(4, "editor.one", true).gate == Ready && f.noLearning && f.privateMode && f.created == 2);
    CHECK(engine.begin(5, "editor.one", false).gate == Ready && !f.noLearning && !f.privateMode && f.created == 3);
    // Cross-app and anonymous callers get a fresh native session.
    CHECK(engine.begin(6, "editor.two").gate == Ready && f.created == 4 && f.destroyed == 3);
    CHECK(engine.begin(7, "").gate == Ready && f.created == 5);
    CHECK(engine.begin(8, "").gate == Ready && f.created == 6);
    // An expired native session is recreated; deployment/stop cannot retain it.
    f.exists = false; engine.begin(9, "editor.two"); f.exists = true;
    CHECK(engine.begin(10, "editor.two").gate == Ready);
    CHECK(engine.deploy()); CHECK(engine.begin(11, "editor.two").gate == Ready && f.created == 8);
    engine.stop(); engine.start("shared", "user");
    CHECK(engine.begin(12, "editor.two").gate == Ready && f.created == 9);
    engine.stop();
}
void testCrossApplicationSessionReuse() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto initial = engine.begin(1, "editor.one", false, true);
    CHECK(initial.gate == Ready && f.created == 1);
    initial = engine.action(1, initial.revision, 6, 0, "");
    CHECK(initial.ascii);
    engine.key(1, 'n', 0, false);
    f.commit = "must not cross editors";
    // Opted-in ordinary editors share configuration state, never unfinished input.
    auto rebound = engine.begin(2, "editor.two", false, true);
    CHECK(f.created == 1 && f.destroyed == 0 && f.clientApp == "editor.two");
    CHECK(rebound.ascii && rebound.preedit.empty() && rebound.candidates.empty() &&
          rebound.tabs.empty() && rebound.commit.empty());
    CHECK(f.freedCommit == 1 && f.clearedTabs == 1);
    CHECK(engine.sessionStats() == std::vector<int64_t>({1, 1, 0}));
    // Single-session mode is intentionally not keyed by the editor package identity.
    CHECK(engine.begin(3, "", false, true).gate == Ready && f.created == 1 && f.clientApp.empty());
    // A dead native handle is still recreated rather than trusted.
    f.exists = false;
    // The fake has one global exists bit, so the replacement created in this call still
    // looks dead until the next begin; the counters are what prove the old handle was dropped.
    engine.begin(4, "editor.three", false, true);
    CHECK(f.created == 2 && f.destroyed == 1);
    f.exists = true;
    CHECK(engine.begin(5, "editor.three", false, true).gate == Ready && f.created == 2);
    // Sensitive boundaries reconstruct the native runtime in both directions.
    CHECK(engine.begin(6, "editor.one", true, true).gate == Ready && f.created == 3 && f.noLearning);
    CHECK(engine.begin(7, "editor.two", false, true).gate == Ready && f.created == 4 && !f.noLearning);
    engine.stop();
}
void testStartInChineseResetsRestoredAscii() {
    f = {}; f.saveOptions = {"ascii_mode"};
    auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor.one");
    CHECK(!value.ascii);
    value = engine.action(1, value.revision, 8, 1, "ascii_mode");
    CHECK(value.ascii && f.savedOptions["var/option/ascii_mode"]);
    // Without the preference a fresh session keeps Rime's restored ascii option.
    value = engine.begin(2, "editor.two");
    CHECK(value.ascii);
    // Opt-in start-in-Chinese clears both a reused session and a restored option.
    value = engine.begin(3, "editor.two", false, true, true);
    CHECK(!value.ascii && !f.savedOptions["var/option/ascii_mode"]);
    CHECK(f.created == 2 && f.destroyed == 1);
    value = engine.action(3, value.revision, 6, 0, "");
    CHECK(value.ascii);
    value = engine.begin(4, "editor.three", false, false, true);
    CHECK(!value.ascii && !f.savedOptions["var/option/ascii_mode"]);
    CHECK(f.userConfigWrites == 4);
    // A sensitive session resets only its runtime state and never writes user.yaml.
    value = engine.action(4, value.revision, 6, 0, "");
    CHECK(value.ascii && f.savedOptions["var/option/ascii_mode"]);
    CHECK(f.userConfigWrites == 5);
    value = engine.begin(5, "password", true, false, true);
    CHECK(!value.ascii && f.savedOptions["var/option/ascii_mode"] && f.userConfigWrites == 5);
    engine.stop();
}
void testSchemaPrivacySurvivesOrdinaryEditors() {
    f = {}; f.schemaPrivateByDefault = true; f.saveOptions = {"private_mode"};
    auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "ordinary", false, true);
    CHECK(value.gate == Ready && f.privateMode && !value.hostContextAllowed);
    engine.end(1);
    value = engine.begin(2, "ordinary", false, true);
    CHECK(f.created == 1 && f.privateMode && f.userConfigWrites == 0);
    value = engine.action(2, value.revision, 8, 0, "private_mode");
    CHECK(!f.privateMode && value.hostContextAllowed && f.savedOptions.count("var/option/private_mode") == 1);
    CHECK(!f.savedOptions.at("var/option/private_mode") && f.userConfigWrites == 1);
    CHECK(value.hostContextPolicyRevision > 0);
    const auto publicRevision = value.hostContextPolicyRevision;
    value = engine.action(2, value.revision, 8, 1, "private_mode");
    CHECK(f.privateMode && !value.hostContextAllowed && value.hostContextPolicyRevision > publicRevision);
    value = engine.action(2, value.revision, 8, 0, "private_mode");
    CHECK(!f.privateMode && value.hostContextAllowed);
    f.schemaPrivateByDefault = false;
    value = engine.begin(3, "password", true);
    CHECK(f.privateMode && !value.hostContextAllowed);
    engine.begin(4, "ordinary", false);
    CHECK(!f.privateMode);
    engine.stop();
}
void testLearningPolicyChangesReplaceNativeSession() {
    f = {}; auto a = api(); Engine engine(&a); engine.start("shared", "user");
    auto value = engine.begin(1, "editor.one", false, true);
    CHECK(value.gate == Ready && f.created == 1 && value.hostContextAllowed);
    // Mask changes keep the editor generation, but replace native history and plugin state.
    value = engine.action(1, value.revision, 18, 1, "");
    CHECK(value.gate == Ready && f.noLearning && f.privateMode && !value.hostContextAllowed && f.created == 2 && f.destroyed == 1);
    value = engine.action(1, value.revision, 8, 0, "private_mode");
    CHECK(f.privateMode); // A schema menu cannot override the editor's privacy policy.
    a.select_schema = [](RimeSessionId, const char*) -> Bool { f.privateMode = f.noLearning = false; return true; };
    value = engine.action(1, value.revision, 3, 0, "another-schema");
    CHECK(f.noLearning && f.privateMode);
    value = engine.key(1, 'x', 0, false);
    CHECK(!value.preedit.empty());
    value = engine.action(1, value.revision, 18, 0, "");
    CHECK(value.gate == Ready && !f.noLearning && !f.privateMode && value.hostContextAllowed && value.preedit.empty());
    CHECK(f.created == 3 && f.destroyed == 2 && f.clientApp == "editor.one");
    // The replacement can be reused as an ordinary runtime, including across applications.
    CHECK(engine.begin(2, "editor.one", false, true).gate == Ready);
    CHECK(f.created == 3 && f.destroyed == 2);
    CHECK(engine.begin(3, "editor.two", false, true).gate == Ready);
    CHECK(f.created == 3 && f.destroyed == 2);
    CHECK(engine.sessionStats() == std::vector<int64_t>({3, 2, 0}));
    engine.stop();
}
void testGeneratedConfigInvalidation() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto root = temporary.path();
    const fs::path user = root / "user", shared = root / "shared", build = user / "build";
    fs::create_directories(build); fs::create_directories(shared);
    auto write = [](const fs::path& path) { std::ofstream(path) << "keep data"; };
    write(shared / "default.yaml"); write(build / "default.yaml");
    write(user / "test.schema.yaml"); write(build / "test.schema.yaml");
    write(build / "compiled-only.schema.yaml"); write(build / "test.table.bin");
    write(user / "user.yaml"); fs::create_directory(user / "test.userdb"); write(user / "test.userdb/CURRENT");
    write(root / "target.yaml"); write(shared / "linked.yaml");
    fs::create_symlink(root / "target.yaml", build / "linked.yaml");
    f = {}; auto a = api(); Engine engine(&a); engine.start(shared.string(), user.string());
    CHECK(fs::exists(build / "default.yaml")); // Ordinary startup keeps warm caches.
    CHECK(engine.deploy());
    CHECK(!fs::exists(build / "default.yaml") && !fs::exists(build / "test.schema.yaml"));
    CHECK(!fs::exists(build / "linked.yaml") && fs::exists(root / "target.yaml"));
    CHECK(fs::exists(build / "compiled-only.schema.yaml") && fs::exists(build / "test.table.bin"));
    CHECK(fs::exists(user / "user.yaml") && fs::exists(user / "test.userdb/CURRENT"));
    engine.stop(); CHECK(engine.deploy()); engine.stop();
}
void testUsableDeploymentWarning() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto root = temporary.path();
    const fs::path user = root / "user", shared = root / "shared", build = user / "build";
    fs::create_directories(shared); fs::create_directories(build);
    // Compiled-only output survives the forced-check invalidation because no source
    // file shadows it; it stands in for the workspace a partial deployment produced.
    // Both the workspace manifest and the active schema's compiled YAML must exist.
    std::ofstream(build / "default.yaml") << "keep data";
    std::ofstream(build / "test.schema.yaml") << "keep data";
    std::ofstream(build / "test.table.bin") << "keep data";
    std::ofstream(build / "test.prism.bin") << "keep data";
    f = {}; auto a = api(); Engine engine(&a);
    f.failDeploy = true;
    engine.start(shared.string(), user.string(), "development", true);
    CHECK(engine.deploymentDegraded());
    CHECK(engine.begin(1, "editor").gate == Ready);
    // A forced deployment of the same usable workspace is accepted as degraded.
    CHECK(engine.deploy());
    CHECK(engine.deploymentDegraded());
    engine.stop();
    // Without a produced workspace a failed task still fails closed.
    f = {}; auto b = api(); Engine rejected(&b); f.failDeploy = true;
    bool rejectedStart = false;
    try { rejected.start(shared.string(), (root / "empty").string(), "development", true); }
    catch (const std::runtime_error& error) {
        rejectedStart = std::strcmp(error.what(), "部署失败，请检查方案文件后重新部署") == 0;
    }
    CHECK(rejectedStart);
    // The workspace manifest alone does not prove the active schema compiled.
    f = {}; auto c = api(); Engine partial(&c); f.failDeploy = true;
    const fs::path partialUser = root / "partial", partialBuild = partialUser / "build";
    fs::create_directories(partialBuild);
    std::ofstream(partialBuild / "default.yaml") << "keep data";
    bool partialRejected = false;
    try { partial.start(shared.string(), partialUser.string(), "development", true); }
    catch (const std::runtime_error& error) {
        partialRejected = std::strcmp(error.what(), "部署失败，请检查方案文件后重新部署") == 0;
    }
    CHECK(partialRejected);
    // A compiled schema YAML is written before dictionary units finish; the main table is
    // what the first keystroke needs, so its absence still fails closed.
    f = {}; auto d = api(); Engine noTable(&d); f.failDeploy = true;
    const fs::path noTableUser = root / "no-table", noTableBuild = noTableUser / "build";
    fs::create_directories(noTableBuild);
    std::ofstream(noTableBuild / "default.yaml") << "keep data";
    std::ofstream(noTableBuild / "test.schema.yaml") << "keep data";
    bool noTableRejected = false;
    try { noTable.start(shared.string(), noTableUser.string(), "development", true); }
    catch (const std::runtime_error& error) {
        noTableRejected = std::strcmp(error.what(), "部署失败，请检查方案文件后重新部署") == 0;
    }
    CHECK(noTableRejected);
    // The table is written before the prism. A partial dictionary unit leaves a table behind,
    // but Dictionary::Load needs the prism as well, so that case still fails closed.
    f = {}; auto e = api(); Engine noPrism(&e); f.failDeploy = true;
    const fs::path noPrismUser = root / "no-prism", noPrismBuild = noPrismUser / "build";
    fs::create_directories(noPrismBuild);
    std::ofstream(noPrismBuild / "default.yaml") << "keep data";
    std::ofstream(noPrismBuild / "test.schema.yaml") << "keep data";
    std::ofstream(noPrismBuild / "test.table.bin") << "keep data";
    bool noPrismRejected = false;
    try { noPrism.start(shared.string(), noPrismUser.string(), "development", true); }
    catch (const std::runtime_error& error) {
        noPrismRejected = std::strcmp(error.what(), "部署失败，请检查方案文件后重新部署") == 0;
    }
    CHECK(noPrismRejected);
    // EVO resolves the dictionary prism through translator/prisms: input_types and
    // input_types/reset pick the option whose name is the prism resource.
    f = {}; auto g = api(); Engine typed(&g); f.failDeploy = true;
    f.prismsRefSet = true; f.prismsRef = "input_types";
    f.inputTypesPresent = true; f.inputOptions = {{"zrm", "zrm"}};
    f.enabledPresent = true; f.enabledTypes = {"zrm"};
    f.resetPresent = true; f.resetType = "zrm";
    const fs::path typedUser = root / "typed", typedBuild = typedUser / "build";
    fs::create_directories(typedBuild);
    std::ofstream(typedBuild / "default.yaml") << "keep data";
    std::ofstream(typedBuild / "test.schema.yaml") << "keep data";
    std::ofstream(typedBuild / "test.table.bin") << "keep data";
    std::ofstream(typedBuild / "test.zrm.prism.bin") << "keep data";
    typed.start(shared.string(), typedUser.string(), "development", true);
    CHECK(typed.deploymentDegraded() && typed.begin(1, "editor").gate == Ready);
    typed.stop();
    // InitialOption falls back to the first enabled option when reset is absent.
    f = {}; auto enabled = api(); Engine enabledEngine(&enabled); f.failDeploy = true;
    f.prismsRefSet = true; f.prismsRef = "input_types";
    f.inputTypesPresent = true; f.inputOptions = {{"zrm", "zrm"}};
    f.enabledPresent = true; f.enabledTypes = {"zrm"};
    const fs::path enabledUser = root / "enabled", enabledBuild = enabledUser / "build";
    fs::create_directories(enabledBuild);
    std::ofstream(enabledBuild / "default.yaml") << "keep data";
    std::ofstream(enabledBuild / "test.schema.yaml") << "keep data";
    std::ofstream(enabledBuild / "test.table.bin") << "keep data";
    std::ofstream(enabledBuild / "test.zrm.prism.bin") << "keep data";
    enabledEngine.start(shared.string(), enabledUser.string(), "development", true);
    CHECK(enabledEngine.deploymentDegraded() && enabledEngine.begin(1, "editor").gate == Ready);
    enabledEngine.stop();
    // The previously selected schema decides, not merely the first list entry.
    f = {}; auto h = api(); Engine selected(&h); f.failDeploy = true; f.schemas = {{"first", "First"}, {"second", "Second"}};
    const fs::path selectedUser = root / "selected", selectedBuild = selectedUser / "build";
    fs::create_directories(selectedBuild);
    std::ofstream(selectedBuild / "default.yaml") << "keep data";
    std::ofstream(selectedBuild / "second.schema.yaml") << "keep data";
    std::ofstream(selectedBuild / "test.table.bin") << "keep data";
    std::ofstream(selectedBuild / "test.prism.bin") << "keep data";
    std::ofstream(selectedUser / "user.yaml") << "var:\n  previously_selected_schema: 'second' # restored schema\n";
    f.preferredSchema = "second"; // Decoded by librime, not by the frontend.
    selected.start(shared.string(), selectedUser.string(), "development", true);
    CHECK(selected.deploymentDegraded() && selected.begin(1, "editor").gate == Ready);
    selected.stop();
}
void testEvoPrismResolution() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto root = temporary.path(), shared = root / "shared";
    fs::create_directories(shared);
    auto workspace = [&](const char* name, const std::vector<std::string>& extra) {
        const auto user = root / name, build = user / "build";
        fs::create_directories(build);
        std::ofstream(build / "default.yaml") << "keep data";
        std::ofstream(build / "test.schema.yaml") << "keep data";
        std::ofstream(build / "test.table.bin") << "keep data";
        for (const auto& file : extra) std::ofstream(build / file) << "keep data";
        return user;
    };
    auto accepted = [&](const fs::path& user) {
        f.failDeploy = true;
        auto a = api(); Engine engine(&a);
        engine.start(shared.string(), user.string(), "development", true);
        const bool ok = engine.deploymentDegraded() && engine.begin(1, "editor").gate == Ready;
        engine.stop();
        return ok;
    };
    auto rejected = [&](const fs::path& user) {
        f.failDeploy = true;
        auto a = api(); Engine engine(&a);
        try { engine.start(shared.string(), user.string(), "development", true); }
        catch (const std::runtime_error& error) {
            return std::strcmp(error.what(), "部署失败，请检查方案文件后重新部署") == 0;
        }
        return false;
    };
    // An explicit translator/prism names the resource, so a stale default prism is not enough.
    f = {}; f.prismSet = true; f.prismName = "named";
    CHECK(accepted(workspace("named-prism", {"named.prism.bin"})));
    f = {}; f.prismSet = true; f.prismName = "named";
    CHECK(rejected(workspace("named-prism-stale-default", {"test.prism.bin"})));
    // An option name alias overrides the option id when a prisms list is used.
    f = {}; f.prismsListSet = true; f.prismsList = {{"named", "zrm"}};
    CHECK(accepted(workspace("prisms-list", {"named.prism.bin"})));
    // input_types contributes the primary selection only through translator/prisms: input_types.
    f = {}; f.prismsRefSet = true; f.prismsRef = "input_types";
    f.inputTypesPresent = true; f.inputOptions = {{"zrm", "zrm_prism"}};
    f.enabledPresent = true; f.enabledTypes = {"zrm"}; f.resetPresent = true; f.resetType = "zrm";
    CHECK(accepted(workspace("input-types-alias", {"zrm_prism.prism.bin"})));
    // Without an explicit prism the dictionary name and the algebra map's first key are used.
    f = {}; f.algebraKeys = {"zrm"};
    CHECK(accepted(workspace("algebra-default", {"test.zrm.prism.bin"})));
    // prism and prisms are mutually exclusive in the compiled schema.
    f = {}; f.prismSet = true; f.prismName = "named"; f.prismsRefSet = true; f.prismsRef = "input_types";
    f.inputTypesPresent = true; f.inputOptions = {{"zrm", "zrm"}};
    CHECK(rejected(workspace("prism-conflict", {"named.prism.bin", "zrm.prism.bin"})));
    // reset must name an enabled option.
    f = {}; f.prismsRefSet = true; f.prismsRef = "input_types";
    f.inputTypesPresent = true; f.inputOptions = {{"zrm", "zrm"}, {"flypy", "flypy"}};
    f.enabledPresent = true; f.enabledTypes = {"zrm"}; f.resetPresent = true; f.resetType = "flypy";
    CHECK(rejected(workspace("bad-reset", {"zrm.prism.bin", "flypy.prism.bin"})));
}
void testInputTypeSelection() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto root = temporary.path(), shared = root / "shared", user = root / "user";
    const auto build = user / "build", sharedBuild = shared / "build";
    fs::create_directories(build); fs::create_directories(sharedBuild);
    std::ofstream(build / "default.yaml") << "deployed";
    std::ofstream(build / "test.schema.yaml") << "deployed";
    std::ofstream(build / "other.schema.yaml") << "deployed";
    std::ofstream(build / "test.a.prism.bin") << "deployed";
    f = {}; auto a = api();
    a.get_staging_dir_s = [](char* value, size_t size) {
        std::snprintf(value, size, "%s", f.stagingDirectory.c_str());
    };
    a.get_prebuilt_data_dir_s = [](char* value, size_t size) {
        std::snprintf(value, size, "%s", f.prebuiltDirectory.c_str());
    };
    a.select_schema = [](RimeSessionId, const char*) -> Bool { return true; };
    a.get_current_schema = [](RimeSessionId, char* id, size_t size) -> Bool {
        std::snprintf(id, size, "%s", f.schema.c_str()); return true;
    };
    a.select_schema = [](RimeSessionId, const char* schema) -> Bool {
        f.schema = schema; f.inputTypeValues.clear(); f.inputTypeValues[f.resetType] = true;
        return true;
    };
    f.inputTypesPresent = true; f.inputOptions = {{"a", "a"}, {"b", "b"}, {"c", "c"}};
    f.enabledPresent = true; f.enabledTypes = {"a", "b"}; f.resetPresent = true; f.resetType = "a";
    f.prismsRefSet = true; f.prismsRef = "input_types";
    f.schemas = {{"test", "Test"}, {"other", "Other"}};
    f.algebraKeys = {"a", "b"};
    Engine engine(&a); engine.start(shared.string(), user.string());
    CHECK(engine.inputTypeState("test", true).empty()); // No deployed main dictionary table.
    std::ofstream(build / "test.table.bin");
    CHECK(engine.inputTypeState("test", true).empty()); // Empty table is not deployed.
    std::ofstream(build / "test.table.bin") << "deployed";
    CHECK(engine.inputTypeState("test", true) == std::vector<std::string>({"a", "a"}));
    CHECK(!engine.selectInputType("test", "b", true) && f.created == 0); // Missing prism, no editor synthesized.
    std::ofstream(build / "test.b.prism.bin");
    CHECK(engine.inputTypeState("test", true) == std::vector<std::string>({"a", "a"}));
    CHECK(!engine.selectInputType("test", "b", true)); // Empty prism also cannot be selected.
    fs::remove(build / "test.b.prism.bin"); fs::create_directory(build / "test.b.prism.bin");
    CHECK(!engine.selectInputType("test", "b", true)); // A directory is not a compiled prism.
    fs::remove(build / "test.b.prism.bin");
    std::ofstream(sharedBuild / "test.b.prism.bin") << "deployed";
    CHECK(engine.inputTypeState("test", true) == std::vector<std::string>({"a", "a", "b"}));
    std::ofstream(build / "test.b.prism.bin");
    CHECK(!engine.selectInputType("test", "b", true)); // Unusable staging copy shadows prebuilt.
    fs::remove(build / "test.b.prism.bin");
    CHECK(engine.inputTypeState("../test", true).empty());
    f.dictionary = "../test";
    CHECK(engine.inputTypeState("test", true).empty());
    f.dictionary = "test"; f.inputOptions[1].second = "../b";
    CHECK(!engine.selectInputType("test", "b", true)); // Unsafe prism aliases never reach the filesystem.
    f.inputOptions[1].second = "b"; f.inputOptions.push_back({"../bad", "b"});
    f.enabledTypes.push_back("../bad");
    CHECK(!engine.selectInputType("test", "../bad", true));
    f.enabledTypes.pop_back(); f.inputOptions.pop_back();
    f.stagingDirectory = (root / "actual-staging").string();
    f.prebuiltDirectory = (root / "actual-prebuilt").string();
    fs::create_directory(f.stagingDirectory); fs::create_directory(f.prebuiltDirectory);
    std::ofstream(fs::path(f.stagingDirectory) / "test.a.prism.bin") << "deployed";
    std::ofstream(fs::path(f.prebuiltDirectory) / "test.table.bin") << "deployed";
    CHECK(!engine.selectInputType("test", "b", true)); // API directories override default user/shared paths.
    std::ofstream(fs::path(f.prebuiltDirectory) / "test.b.prism.bin") << "deployed";
    CHECK(engine.inputTypeState("test", true) == std::vector<std::string>({"a", "a", "b"}));
    f.stagingDirectory.clear(); f.prebuiltDirectory.clear();
    CHECK(engine.inputTypeState("test", false).empty()); // Generic flags cannot grant EVO capability.
    f.prismsRef = "other";
    CHECK(engine.inputTypeState("test", true).empty()); // A declaration without the prism consumer is inert.
    f.prismsRef = "input_types";
    CHECK(engine.inputTypeState("test", true) == std::vector<std::string>({"a", "a", "b"}));
    CHECK(!engine.selectInputType("missing", "b", true));
    CHECK(!engine.selectInputType("test", "c", true)); // Catalogued but not compiled/enabled.
    CHECK(!engine.selectInputType("test", "b", false));
    CHECK(engine.selectInputType("test", "b", true) && f.created == 0); // No synthetic editor session.
    auto current = engine.begin(1, "editor.one");
    CHECK(current.gate == Ready && f.inputTypeValues["b"] && !f.inputTypeValues["a"]);
    f.preedit = "unfinished"; f.commit = "must not cross editors";
    CHECK(engine.selectInputType("test", "a", true, 1));
    CHECK(f.preedit == "unfinished" && f.commit == "must not cross editors"); // No refresh/commit replay.
    current = engine.begin(2, "editor.two");
    CHECK(current.preedit.empty() && current.commit.empty() && current.candidates.empty() && f.freedCommit == 1);
    CHECK(f.inputTypeValues["a"] && !f.inputTypeValues["b"]);
    CHECK(!engine.selectInputType("test", "b", true, 1)); // Old editor ticket.
    f.genericInputOptions = true;
    CHECK(!engine.selectInputType("test", "b", true, 2)); // true/true is not an actual exclusive switch.
    CHECK(f.inputTypeValues["a"] && !f.inputTypeValues["b"]);
    fs::remove(build / "test.a.prism.bin");
    CHECK(!engine.selectInputType("test", "b", true, 2)); // Still verify the old option hidden by a missing prism.
    CHECK(f.inputTypeValues["a"] && !f.inputTypeValues["b"]);
    std::ofstream(build / "test.a.prism.bin") << "deployed";
    f.genericInputOptions = false; f.throwInputSelection = true;
    bool threw = false;
    try { engine.selectInputType("test", "b", true, 2); } catch (const std::runtime_error&) { threw = true; }
    CHECK(threw && f.inputTypeValues["a"] && !f.inputTypeValues["b"]);
    CHECK(engine.selectInputType("other", "b", true, 2) && f.inputTypeValues["a"]);
    current = engine.action(2, current.revision, 3, 0, "other");
    CHECK(f.schema == "other" && f.inputTypeValues["b"] && !f.inputTypeValues["a"]);
    f.enabledTypes = {"a"};
    current = engine.begin(3, "editor.three");
    CHECK(f.inputTypeValues["a"] && !f.inputTypeValues["b"]); // Updated compiled choices evict preference.
    f.enabledTypes = {"a", "b"}; engine.begin(4, "editor.four");
    CHECK(f.inputTypeValues["a"] && !f.inputTypeValues["b"]);
    CHECK(engine.selectInputType("other", "b", true, 4));
    CHECK(engine.deploy());
    engine.begin(5, "editor.five");
    CHECK(f.inputTypeValues["a"] && !f.inputTypeValues["b"]); // Redeploy never carries stale live choices.
    f.maintenance = true;
    CHECK(engine.inputTypeState("other", true).empty() && !engine.selectInputType("other", "b", true));
    f.maintenance = false;
    engine.stop(); engine.start(shared.string(), user.string()); engine.begin(6, "editor.six");
    CHECK(f.inputTypeValues["a"] && !f.inputTypeValues["b"]); // Kotlin restores reset after startup.
    engine.stop();
}
void testCurrentSchemaPreference() {
    namespace fs = std::filesystem;
    const TemporaryDirectory temporary;
    const auto root = temporary.path();
    const fs::path user = root / "user";
    fs::create_directories(user);
    f = {}; f.schemas = {{"first", "First"}, {"second", "Second"}};
    auto a = api(); Engine engine(&a); engine.start("shared", user.string());
    CHECK(engine.currentSchema() == "first");
    // The fake exposes librime's decoded scalar. The file deliberately includes syntax
    // and a wrong-scope decoy that the old frontend line parser interpreted differently.
    for (const auto* yaml : {"var:\n  previously_selected_schema: second\n",
                             "var:\n  previously_selected_schema: 'second'\n",
                             "var:\n  previously_selected_schema: second # comment\n",
                             "other:\n  previously_selected_schema: first\nvar:\n  previously_selected_schema: \"second\"\n"}) {
        std::ofstream(user / "user.yaml") << yaml;
        f.preferredSchema = "second";
        const auto reads = f.schemaPreferenceReads;
        CHECK(engine.currentSchema() == "second" && f.schemaPreferenceReads == reads + 1);
    }
    // A non-var key must not be read as the preference.
    std::ofstream(user / "user.yaml") << "other:\n  previously_selected_schema: second\n";
    f.preferredSchema.clear(); CHECK(engine.currentSchema() == "first");
    // Fixed ordering makes librime ignore the stored preference for a new session.
    f.preferredSchema = "second"; f.fixSchemaListOrder = true;
    const auto reads = f.schemaPreferenceReads;
    CHECK(engine.currentSchema() == "first" && f.schemaPreferenceReads == reads);
    f.fixSchemaListOrder = false;
    f.preferredSchema = "third"; CHECK(engine.currentSchema() == "first");
    const auto complete = a;
    a.user_config_open = nullptr; CHECK(engine.currentSchema() == "first");
    a = complete; a.config_get_string = nullptr; CHECK(engine.currentSchema() == "first");
    a = complete; a.config_close = nullptr; CHECK(engine.currentSchema() == "first");
    a = complete;
    a.user_config_open = [](const char*, RimeConfig*) -> Bool { return false; };
    CHECK(engine.currentSchema() == "first");
    a = complete;
    engine.stop();
}
}
void testStrokeContract();
int main(int argc, char** argv) {
    try {
        if (argc == 2 && std::strcmp(argv[1], "--stroke") == 0) {
            testStrokeContract();
            std::cout << "stroke filter contract: passed (10 groups)\n";
            return 0;
        }
        if (argc == 2 && std::strcmp(argv[1], "--statistics") == 0) {
            testOptionalInputStatistics(); testInputStatisticsUnicodeAndPresentationReuse();
            testReadOnlyRefresh(); testPresentationReuse(); testUnicode();
            std::cout << "input statistics contract: passed (5 groups)\n";
            return 0;
        }
        if (argc != 1) { std::cerr << "usage: engine-test [--statistics|--stroke]\n"; return 2; }
        testPredictionLearningOwnerContract();
        testSchemaPrivacySurvivesOrdinaryEditors(); testStartInChineseResetsRestoredAscii();
        testInitialOptionsPreserveSavedChoices();
        testSettingsSessionPreservesEditorGenerationAndRejectsActiveEditors();
        testRawInputRespectsPrivacyBoundary(); testCandidateUsageObservation(); testCorrectionCoverageRules(); testCorrectionCoverageAudit(); testCorrectionMenu();
        testScoredDecodeContract();
        testScoredLmContract();
        testContextualModelDetection(); testContextualModelCorrectionPolicy();
        testRelaxUnsegmentableProbeContract();
        testStrokeContract();
        testInputContract(); testUvvStatisticsIsReadOnly(); testEngineLogLevel(); testMaintenanceAndAbi(); testFrontendExtensions(); testCandidateSequenceKeys(); testCandidateSequence(); testCandidateDeleteKeys(); testReadOnlyRefresh(); testOptionalInputStatistics(); testInputStatisticsUnicodeAndPresentationReuse(); testSyncCompletion(); testUserDictionaryRestore(); testSyncDirectoryIsReadFromRime(); testPresentationReuse(); testUnicode(); testOptionInvalidation(); testStatusCache(); testCandidateIteratorFailureDoesNotReclosePartialApiState(); testFrontendWritesOnlySaveableOptions(); testAsciiToggleSharesSavedOptionRule(); testSavedOptionsFlushUserYamlAtomically(); testSavedOptionsFlushFailsClosedForUnaddressableKeys(); testSavedOptionsFlushRetriesAfterWriteFailure(); testDirtyPrimeStillFlushesPendingSaveOption(); testDirtyPrimeFlushFailureKeepsBaselineUnknown(); testInternalSwitcherSaveOptionFlushesUserYaml(); testSessionReuseAndEditorIsolation(); testCrossApplicationSessionReuse(); testLearningPolicyChangesReplaceNativeSession(); testGeneratedConfigInvalidation(); testUsableDeploymentWarning(); testEvoPrismResolution(); testInputTypeSelection(); testCurrentSchemaPreference(); std::cout << "engine contract: passed\n";
    }
    catch (const std::exception& e) { std::cerr << e.what() << '\n'; return 1; }
}
