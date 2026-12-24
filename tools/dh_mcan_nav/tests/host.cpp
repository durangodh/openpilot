// stdin: "u <ms> <source> <item> <json>" or "f <ms>" (one 10 ms step) -> stdout: frames of each step
#include <cstdio>
#include <iostream>
#include <sstream>
#include "../nav_hud.h"
int main() {
  navhud::NavData nav;
  navhud::McanHud hud;
  std::string line;
  uint32_t frame = 0;
  std::vector<navhud::Frame> out;
  while (std::getline(std::cin, line)) {
    std::istringstream s(line);
    char c;
    uint32_t ms;
    s >> c >> ms;
    if (c == 'u') {
      int src;
      std::string name, json;
      s >> src >> name;
      std::getline(s, json);
      JsonDocument d;
      if (deserializeJson(d, json)) return 2;
      nav.update((navhud::Source)src, name.c_str(), d.as<JsonVariantConst>(), ms);
    } else {
      out.clear();
      hud.update(frame++, nav, ms, out);
      for (auto &f : out) {
        printf("%x:", f.id);
        for (int i = 0; i < f.len; i++) printf("%02x", f.d[i]);
        printf(" ");
      }
      puts("");
    }
  }
}
