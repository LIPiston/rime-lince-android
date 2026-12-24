// 2026-12-19 LIPiston, GPL-3.0-only.
// Uses the unmodified BSD-3-Clause official librime-predict PredictDb implementation.
// Text input has already been validated by prediction.py. Do not load arbitrary DBs.
#include <cmath>
#include <iostream>
#include <rime_api.h>
#include <rime/dict/reverse_lookup_dictionary.h>
#include "predict_db.h"

int main(int argc, char** argv) {
  if (argc == 2 && std::string(argv[1]) == "version") {
    std::cout << rime_get_api()->get_version() << '\n';
    return 0;
  }
  if (argc != 3) return 2;
  const std::string command = argv[1];
  if (command == "index-build" || command == "index-verify") {
    // Existence + explicitly reviewed suffix eligibility, never a dictionary copy.
    rime::ReverseEntryList entries;
    std::vector<std::pair<std::string, std::string>> expected;
    std::string context, flag;
    while (std::cin >> context >> flag) {
      if (flag != "e" && flag != "s") return 2;
      expected.emplace_back(context, flag);
      entries.entries.push_back({entries.text.size(), static_cast<uint32_t>(context.size()),
                                 flag == "e" ? 0 : 1, 1.0});
      entries.text += context;
    }
    if (expected.empty()) return 2;
    rime::ReverseDb index(rime::path{argv[2]});
    if (command == "index-build")
      return index.Build(nullptr, {"e", "s"}, entries, {}, 0) && index.Save() ? 0 : 1;
    if (!index.Load()) return 1;
    for (const auto& [text, value] : expected) {
      std::string result;
      if (!index.Lookup(text, &result) || result != value) return 1;
    }
    std::string absent;
    return index.Lookup("__lince_absent__", &absent) ? 1 : 0;
  }
  rime::predict::RawData data;
  std::string key, word;
  double weight;
  while (std::cin >> key >> word >> weight) data[key].push_back({word, weight});
  if (data.empty()) return 2;
  rime::PredictDb db(rime::path{argv[2]});
  if (std::string(argv[1]) == "build") return db.Build(data) && db.Save() ? 0 : 1;
  if (std::string(argv[1]) != "verify" || !db.Load()) return 1;
  for (const auto& [context, expected] : data) {
    auto found = db.Lookup(context);
    if (!found || found->size != expected.size()) return 1;
    size_t i = 0;
    for (const auto* entry = found->begin(); entry != found->end(); ++entry, ++i) {
      if (db.GetEntryText(*entry) != expected[i].text ||
          entry->weight != static_cast<float>(expected[i].weight)) return 1;
      std::cout << context << '\t' << db.GetEntryText(*entry) << '\n';
    }
  }
  if (db.Lookup("__lince_absent__")) return 1;
}
