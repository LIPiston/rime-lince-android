// 2026-12-19 LIPiston, GPL-3.0-only. Isolated real Rime C API driver.
#include <rime_api.h>
#include <dlfcn.h>
#include <iostream>
#include <sstream>
#include <string>
#include <chrono>

static std::string quote(const char* value) {
  std::string result = "\"";
  for (unsigned char c : std::string(value ? value : "")) {
    if (c == '"' || c == '\\') result += '\\';
    if (c < 32) {
      const char* hex = "0123456789abcdef";
      result += "\\u00";
      result += hex[c >> 4]; result += hex[c & 15];
    } else result += c;
  }
  return result + '"';
}

int main(int argc, char** argv) {
  if (argc != 5) return 2; // shared user lua-plugin predictor-plugin-or-none
  for (int i = 3; i < argc; ++i) {
    if (std::string(argv[i]) == "none") continue;
    if (!dlopen(argv[i], RTLD_NOW | RTLD_GLOBAL)) {
      std::cerr << dlerror() << '\n'; return 2;
    }
  }
  auto api = rime_get_api();
  const char* base_modules[] = {"default", "lua", nullptr};
  const char* predict_modules[] = {"default", "lua", "predict", nullptr};
  RIME_STRUCT(RimeTraits, traits);
  traits.shared_data_dir = argv[1]; traits.user_data_dir = argv[2];
  traits.app_name = "rime.lince_prediction_test";
  traits.modules = std::string(argv[4]) == "none" ? base_modules : predict_modules;
  traits.log_dir = argv[2]; traits.min_log_level = 0;
  api->setup(&traits); api->initialize(&traits);
  if (!api->find_module("lua") || (std::string(argv[4]) != "none" && !api->find_module("predict"))) return 3;
  if (api->start_maintenance(True)) api->join_maintenance_thread();
  auto session = api->create_session();
  std::string line;
  while (std::getline(std::cin, line)) {
    bool ok = true;
    auto started = std::chrono::steady_clock::now();
    auto pos = line.find(':');
    std::string op = line.substr(0, pos), value = line.substr(pos + 1);
    if (op == "schema") ok = api->select_schema(session, value.c_str());
    else if (op == "keys") ok = api->simulate_key_sequence(session, value.c_str());
    else if (op == "key") {
      std::istringstream values(value); int code = 0, mask = 0; values >> code >> mask;
      ok = api->process_key(session, code, mask);
    } else if (op == "select") ok = api->select_candidate(session, std::stoul(value));
    else if (op == "option") {
      auto split = value.find(':');
      api->set_option(session, value.substr(0, split).c_str(), value.substr(split + 1) == "1");
    } else if (op == "clear") api->clear_composition(session);
    else if (op == "property") {
      auto split = value.find(':');
      api->set_property(session, value.substr(0, split).c_str(), value.substr(split + 1).c_str());
    }
    else if (op != "state") return 2;
    auto micros = std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - started).count();
    std::cout << "{\"elapsed_us\":" << micros << ",\"ok\":" << (ok ? "true" : "false");
    RIME_STRUCT(RimeCommit, commit);
    if (api->get_commit(session, &commit)) {
      std::cout << ",\"commit\":" << quote(commit.text); api->free_commit(&commit);
    } else std::cout << ",\"commit\":\"\"";
    RIME_STRUCT(RimeContext, context);
    std::cout << ",\"candidates\":[";
    if (api->get_context(session, &context)) {
      for (int i = 0; i < context.menu.num_candidates; ++i) {
        if (i) std::cout << ',';
        std::cout << quote(context.menu.candidates[i].text);
      }
      std::cout << "],\"preedit\":" << quote(context.composition.preedit);
      std::cout << ",\"comments\":[";
      for (int i = 0; i < context.menu.num_candidates; ++i) {
        if (i) std::cout << ',';
        std::cout << quote(context.menu.candidates[i].comment);
      }
      std::cout << ']';
      api->free_context(&context);
    } else std::cout << "],\"preedit\":\"\"";
    for (const char* name : {"lince_prediction_source", "lince_prediction_query", "lince_prediction_event"}) {
      char buffer[2048] = {};
      api->get_property(session, name, buffer, sizeof buffer);
      std::cout << ',' << quote(name) << ':' << quote(buffer);
    }
    std::cout << "}" << std::endl;
  }
  api->destroy_session(session); api->finalize();
}
