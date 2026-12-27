// SPDX-License-Identifier: LGPL-2.1-or-later
// Host-only replay of the production Engine correction competition.
//
// stdin blocks:
//   <raw spelling>
//   <variant spelling>\t<edit cost>
//   ...
//   END
//
// stdout starts with optional MODEL_MAP lines and the mandatory
// "PROTOCOL\tengine-replay-v2" marker. Every arbitrary UTF-8 text field is
// hex-encoded so candidate text/comments cannot break the line/tab framing.
// Every RAW block records the original
// menu, the competed menu, candidateUsage for index 0, candidateUsageEnter and
// per-candidate usage observations. Only disposable prepare_profile.py
// directories carrying .correction-eval-profile.json are accepted.
#include "engine.h"
#include <rime_api.h>
#include <dlfcn.h>
#include <chrono>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

using namespace direct_rime;

static RimeApi* realApi;
static const char* kModules[]{"default", "lua", "octagram", nullptr};

static std::string hex(const std::string& value) {
    static constexpr char digits[] = "0123456789abcdef";
    std::string result;
    result.reserve(value.size() * 2);
    for (const unsigned char byte : value) {
        result.push_back(digits[byte >> 4]);
        result.push_back(digits[byte & 0x0f]);
    }
    return result;
}

static void setupWithModules(RimeTraits* traits) {
    traits->modules = kModules;
    realApi->setup(traits);
}

int main(int argc, char** argv) {
    if (argc != 4) {
        std::cerr << "usage: engine_replay <shared> <user> <plugin-dir>\n";
        return 2;
    }
    auto marker = std::filesystem::path(argv[2]) / ".correction-eval-profile.json";
    std::ifstream markerFile(marker);
    if (!markerFile) {
        std::cerr << "refusing a profile without .correction-eval-profile.json\n";
        return 2;
    }
    std::string identity((std::istreambuf_iterator<char>(markerFile)), std::istreambuf_iterator<char>());
    if (identity.find("lince-correction-eval-disposable") == std::string::npos) {
        std::cerr << "refusing a profile not created by prepare_profile.py\n";
        return 2;
    }
    for (auto name : {"lua", "octagram"}) {
        auto path = std::string(argv[3]) + "/librime-" + name + ".so";
        if (!dlopen(path.c_str(), RTLD_NOW | RTLD_GLOBAL)) {
            std::cerr << dlerror() << '\n';
            return 2;
        }
    }
    realApi = rime_get_api();
    RimeApi api{};
    std::memcpy(&api, realApi, realApi->data_size + sizeof(realApi->data_size));
    api.setup = setupWithModules;
    Engine engine(&api);
    engine.start(argv[1], argv[2], "host-replay", false, 2);
    // The model is mapped lazily when the first session/action runs, not by
    // engine.start(). Emit MODEL_MAP/PROTOCOL after the first session so the
    // process map reflects the model actually used by the replay.
    bool headerPrinted = false;
    auto printHeader = [&]() {
        if (headerPrinted) return;
        headerPrinted = true;
        std::ifstream maps("/proc/self/maps");
        std::string line;
        bool reported = false;
        while (std::getline(maps, line)) {
            if (line.find(".gram") != std::string::npos) {
                std::cout << "MODEL_MAP\tloaded\n";
                reported = true;
                break;
            }
        }
        if (!reported) std::cout << "MODEL_MAP\t(none)\n";
        std::cout << "PROTOCOL\tengine-replay-v2\n";
    };
    int64_t generation = 0;
    std::string raw;
    while (std::getline(std::cin, raw)) {
        if (raw.empty()) continue;
        std::string line;
        std::vector<std::pair<std::string, std::string>> variants;
        while (std::getline(std::cin, line) && line != "END") {
            auto tab = line.find('\t');
            if (tab == std::string::npos) variants.emplace_back(line, "0");
            else variants.emplace_back(line.substr(0, tab), line.substr(tab + 1));
        }
        ++generation;
        Snapshot s = engine.begin(generation, "editor");
        if (s.gate != Ready) {
            printHeader();
            std::cout << "ERR\tbegin\t" << static_cast<int>(s.gate) << '\n';
            continue;
        }
        for (unsigned char c : raw) {
            s = engine.key(generation, c, 0, false);
            s = engine.key(generation, c, 0, true);
        }
        auto original = engine.candidates(generation, 0, 32);
        std::string value;
        for (auto& item : variants) {
            value += item.first;
            value += '\t';
            value += item.second;
            value += '\n';
        }
        if (!value.empty()) value.pop_back();
        auto started = std::chrono::steady_clock::now();
        s = engine.action(generation, s.revision, 19, 0, value);
        double actionMs = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - started).count();
        auto menu = engine.candidates(generation, 0, 64);
        auto observed = engine.candidateUsage(generation, s.revision, 0, false);
        auto observedEnter = engine.candidateUsageEnter(generation, s.revision, 0);
        std::ostringstream out;
        out << "RAW\t" << hex(raw) << '\t' << actionMs << '\n';
        out << "STATE\t" << static_cast<int>(s.gate) << '\t' << s.revision << '\t'
            << s.page << '\t' << s.candidates.size() << '\n';
        for (size_t i = 0; i + 1 < original.size(); i += 2)
            out << "ORIG\t" << hex(original[i]) << '\t' << hex(original[i + 1]) << '\n';
        for (size_t i = 0; i + 1 < menu.size(); i += 2)
            out << "MENU\t" << hex(menu[i]) << '\t' << hex(menu[i + 1]) << '\n';
        out << "USAGE0";
        for (auto& item : observed) out << '\t' << hex(item);
        out << "\nENTERUSE";
        for (auto& item : observedEnter) out << '\t' << hex(item);
        out << '\n';
        const int usageLimit = std::min(static_cast<int>(menu.size() / 2), 64);
        for (int gi = 0; gi < usageLimit; ++gi) {
            auto usage = engine.candidateUsage(generation, s.revision, gi, false);
            out << "USAGE\t" << gi;
            for (auto& item : usage) out << '\t' << hex(item);
            out << '\n';
        }
        out << "END\n";
        printHeader();
        std::cout << out.str();
        engine.action(generation, s.revision, 20, 0, "");
        engine.end(generation);
    }
    printHeader();
    engine.stop();
    return 0;
}
