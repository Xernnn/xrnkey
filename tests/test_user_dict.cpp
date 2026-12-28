// The user's own words (xk-dict add) next to the built-in dictionary.
#include <catch2/catch_test_macros.hpp>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <string>
#include <vector>
#include "xrnkey.h"

namespace {

std::vector<std::string> complete(XKDict* d, const char* prefix, int max = 20) {
    std::vector<char*> raw(max, nullptr);
    int n = xk_dict_complete(d, prefix, raw.data(), max);
    std::vector<std::string> out;
    for (int i = 0; i < n; ++i) { out.emplace_back(raw[i]); std::free(raw[i]); }
    return out;
}

bool has(const std::vector<std::string>& v, const std::string& w) {
    for (const auto& x : v) if (x == w) return true;
    return false;
}

std::string writeUserFile(const std::string& body) {
    std::string path = std::string(XRNKEY_TEST_TMP) + "/user-dict-test.txt";
    std::ofstream(path) << body;
    return path;
}

std::string writeDict(const std::string& bytes) {
    std::string path = std::string(XRNKEY_TEST_TMP) + "/damaged-test.dict";
    std::ofstream(path, std::ios::binary) << bytes;
    return path;
}

std::string ints(const std::vector<int32_t>& v) {
    return {reinterpret_cast<const char*>(v.data()), v.size() * sizeof(int32_t)};
}

}  // namespace

TEST_CASE("user words complete and look up alongside the dictionary", "[userdict]") {
    XKDict* d = xk_dict_load(XRNKEY_TEST_DICT);
    REQUIRE(d != nullptr);
    REQUIRE(xk_dict_lookup(d, "xrnzzword") == 0);

    xk_dict_reload_user(d, writeUserFile("# comment\nxrnzzword\t9000\nxrnzzother\t10\n").c_str());
    CHECK(xk_dict_lookup(d, "xrnzzword") == 9000);
    auto c = complete(d, "xrnzz");
    CHECK(has(c, "xrnzzword"));
    CHECK(has(c, "xrnzzother"));
    CHECK(c.front() == "xrnzzword");  // higher frequency first

    // Reloading replaces the old list (xk-dict remove takes effect).
    xk_dict_reload_user(d, writeUserFile("xrnzzother\t10\n").c_str());
    CHECK(xk_dict_lookup(d, "xrnzzword") == 0);
    xk_dict_free(d);
}

TEST_CASE("bad lines in the user file are skipped, not fatal", "[userdict]") {
    XKDict* d = xk_dict_load(XRNKEY_TEST_DICT);
    REQUIRE(d != nullptr);
    xk_dict_reload_user(d, writeUserFile(
        "xrnzzgood\t50\r\nnotab\n\t7\nxrnzzbad\tabc\nxrnzzhuge\t99999999999999\nxrnzzneg\t-3\n").c_str());
    CHECK(xk_dict_lookup(d, "xrnzzgood") == 50);  // CRLF line still read
    CHECK(xk_dict_lookup(d, "xrnzzbad") == 0);
    CHECK(xk_dict_lookup(d, "xrnzzhuge") == 0);
    CHECK(xk_dict_lookup(d, "xrnzzneg") == 0);
    xk_dict_reload_user(d, "/nonexistent/xrnkey/user-dict.txt");  // missing file: no words, no crash
    CHECK(xk_dict_lookup(d, "xrnzzgood") == 0);
    xk_dict_free(d);
}

TEST_CASE("a dictionary cut short, or no dictionary, isn't opened", "[userdict]") {
    // The node count at the start says how much is read after it. Past the end of the file that is
    // a bus error, which takes Fcitx5, and the keyboard with it, down.
    std::string whole;
    {
        std::ifstream f(XRNKEY_TEST_DICT, std::ios::binary);
        whole.assign(std::istreambuf_iterator<char>(f), {});
    }
    REQUIRE(whole.size() > 8192);
    for (size_t size : {size_t{0}, size_t{1}, size_t{4}, size_t{4096}, whole.size() / 2, whole.size() - 4}) {
        INFO("the first " << size << " bytes");
        XKDict* d = xk_dict_load(writeDict(whole.substr(0, size)).c_str());
        CHECK(d == nullptr);
        xk_dict_free(d);
    }
    for (const std::string& bytes : {ints({0, 0, 0}), ints({1, 0, 0}), ints({-5, 0, 0}), ints({INT32_MAX, 0, 0}),
                                     std::string("ko\tkh\xc3\xb4ng\n")}) {
        XKDict* d = xk_dict_load(writeDict(bytes).c_str());
        CHECK(d == nullptr);
        xk_dict_free(d);
    }
    XKDict* d = xk_dict_load(writeDict(whole).c_str());
    CHECK(d != nullptr);
    xk_dict_free(d);
}

TEST_CASE("a damaged dictionary whose edges go in a circle still ends", "[userdict]") {
    // Node 1 (the root) leads to 98 by 'a', and 98 back to the root by '\x01'; no word ends anywhere.
    constexpr int32_t kNodes = 128;
    std::vector<int32_t> nodes(1 + 2 * kNodes, 0);
    int32_t* base = &nodes[1];
    int32_t* parent = base + kNodes;
    nodes[0] = kNodes;
    base[1] = 1;
    parent[98] = 1;
    parent[1] = 98;
    XKDict* d = xk_dict_load(writeDict(ints(nodes)).c_str());
    REQUIRE(d != nullptr);
    CHECK(complete(d, "a").empty());
    CHECK(xk_dict_lookup(d, "aaaa") == 0);
    xk_dict_free(d);
}

TEST_CASE("a user word that isn't UTF-8 is skipped", "[userdict]") {
    // user-dict.txt saved as Latin-1, or a word cut in the middle of a letter: offered as a
    // suggestion, its broken bytes went into the field.
    XKDict* d = xk_dict_load(XRNKEY_TEST_DICT);
    REQUIRE(d != nullptr);
    xk_dict_reload_user(d, writeUserFile("xrnzz\xe1\t900\nxrnzz\xc3\t900\nxrnzz\xed\xa0\x80\t900\nxrnzz\xc0\xaf\t900\n"
                                         "xrnzz\x01\t900\nxrnzz\xc3\xa1\t50\n").c_str());
    CHECK(complete(d, "xrnzz") == std::vector<std::string>{"xrnzz\xc3\xa1"});
    xk_dict_free(d);
}

TEST_CASE("a long word is weighed for a slip without writing past its copy", "[userdict]") {
    XKDict* d = xk_dict_load(XRNKEY_TEST_DICT);
    REQUIRE(d != nullptr);
    XKCandidate out[4];
    CHECK(xk_autocorrect(d, nullptr, std::string(500, 'z').c_str(), nullptr, 0, out, 4) == 0);
    xk_dict_free(d);
}
