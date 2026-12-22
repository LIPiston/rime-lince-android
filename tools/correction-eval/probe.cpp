/* SPDX-License-Identifier: LGPL-2.1-or-later */
// Host-only measurement of a disposable profile. Never attach to a user's Rime.
#include <rime_api.h>
#include <chrono>
#include <dlfcn.h>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>

int main(int argc, char** argv) {
    if (argc != 4) {
        std::cerr << "usage: probe <shared-dir> <disposable-user-dir> <plugin-dir>\n";
        return 2;
    }
    const auto marker = std::filesystem::path(argv[2]) / ".correction-eval-profile.json";
    std::ifstream markerFile(marker);
    const std::string identity((std::istreambuf_iterator<char>(markerFile)), std::istreambuf_iterator<char>());
    if (identity.find("lince-correction-eval-disposable") == std::string::npos) {
        std::cerr << "refusing a profile not created by prepare_profile.py\n";
        return 2;
    }
    for (auto name : {"lua", "octagram"}) {
        const auto path = std::string(argv[3]) + "/librime-" + name + ".so";
        if (!dlopen(path.c_str(), RTLD_NOW | RTLD_GLOBAL)) {
            std::cerr << dlerror() << '\n';
            return 2;
        }
    }
    const auto api = rime_get_api();
    RimeTraits traits{};
    RIME_STRUCT_INIT(RimeTraits, traits);
    const char* modules[]{"default", "lua", "octagram", nullptr};
    traits.shared_data_dir = argv[1];
    traits.user_data_dir = argv[2];
    traits.app_name = "rime.correction-study";
    traits.modules = modules;
    traits.log_dir = argv[2];
    traits.min_log_level = 2;
    api->setup(&traits);
    api->initialize(&traits);
    api->start_maintenance(false);
    api->join_maintenance_thread();
    const auto session = api->create_session();
    if (!session || !api->select_schema(session, "lince")) {
        std::cerr << "cannot select lince\n";
        api->finalize();
        return 1;
    }
    api->set_option(session, "ascii_mode", false);
    api->set_option(session, "emoji", false);
    api->set_option(session, "traditionalization", false);
    api->set_option(session, "prediction", false);
    api->set_option(session, "private_mode", true);
    api->set_option(session, "_no_learning", true);
    api->set_option(session, "_lince_correction_probe", true);
    std::string input;
    bool recordedModel = false;
    while (std::getline(std::cin, input)) {
        int limit = 32;
        // Round two bounds candidate work per query (originals still use 32).
        const auto tab = input.find('\t');
        if (tab != std::string::npos) {
            const auto count = input.substr(0, tab);
            if (count != "4" && count != "32") return 2;
            limit = std::stoi(count);
            input.erase(0, tab + 1);
        }
        const auto start = std::chrono::steady_clock::now();
        api->clear_composition(session);
        if (!api->set_input(session, input.c_str())) {
            std::cerr << "set_input failed\n";
            api->destroy_session(session);
            api->finalize();
            return 1;
        }
        RimeContext ctx{};
        RIME_STRUCT_INIT(RimeContext, ctx);
        if (!api->get_context(session, &ctx)) {
            std::cerr << "get_context failed\n";
            api->destroy_session(session);
            api->finalize();
            return 1;
        }
        const auto& c = ctx.composition;
        const bool whole = ctx.menu.num_candidates > 0 && c.sel_start == 0 &&
            c.sel_end == c.length && c.cursor_pos == c.length && c.length > 0 &&
            ctx.commit_text_preview && ctx.menu.candidates[0].text &&
            std::string(ctx.commit_text_preview) == ctx.menu.candidates[0].text;
        const auto elapsed = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - start).count();
        std::cout << "RAW\t" << input << '\t' << whole << '\t' << elapsed << '\n';
        api->free_context(&ctx);
        RimeCandidateListIterator it{};
        if (api->candidate_list_begin(session, &it)) {
            int count = 0;
            while (count++ < limit && api->candidate_list_next(&it)) {
                const auto candidateMs = std::chrono::duration<double, std::milli>(
                    std::chrono::steady_clock::now() - start).count();
                std::cout << "CAND\t" << (it.candidate.text ? it.candidate.text : "")
                    << '\t' << (it.candidate.comment ? it.candidate.comment : "")
                    << '\t' << candidateMs << '\n';
            }
            api->candidate_list_end(&it);
        }
        if (!recordedModel) {
            // Linux host evidence: a config flag alone does not prove model use.
            std::ifstream maps("/proc/self/maps");
            std::string line;
            while (std::getline(maps, line)) {
                if (line.find(".gram") != std::string::npos) std::cerr << "MODEL_MAP\t" << line << '\n';
            }
            recordedModel = true;
        }
        std::cout << "END\n";
    }
    api->destroy_session(session);
    api->finalize();
}
