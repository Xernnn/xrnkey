// Chat's own words (core/data/slang-vi.txt, slang-en.txt): kept as typed, read by the models as what
// they stand for, and offered, but for the coarse ones.

#include <algorithm>
#include <catch2/catch_test_macros.hpp>
#include <cstdlib>
#include <fstream>
#include <map>
#include <set>
#include <string>
#include <vector>

#include "xrnkey.h"
#include "xrnkey_internal.h"

namespace {

struct Entry {
    char flag;  // '!', '=' or 0
    std::string word, means;
};

std::vector<Entry> entries(const char* name) {
    std::vector<Entry> out;
    std::ifstream f(std::string(XRNKEY_DATA_DIR) + "/" + name);
    for (std::string line; std::getline(f, line);) {
        if (line.empty() || line[0] == '#') continue;
        Entry e{0, line, ""};
        if (line[0] == '!' || line[0] == '=') {
            e.flag = line[0];
            e.word.erase(0, 1);
        }
        if (const size_t sp = e.word.find(' '); sp != std::string::npos) {
            e.means = e.word.substr(sp + 1);
            e.word.resize(sp);
        }
        out.push_back(e);
    }
    return out;
}

struct Models {
    XKLm* vi = xk_lm_open((std::string(XRNKEY_TEST_LM_DIR) + "/vi-general.xklm").c_str());
    XKLm* en = xk_lm_open((std::string(XRNKEY_TEST_LM_DIR) + "/en.xklm").c_str());
    XKUser* user = xk_user_new();
    XKModels* models = xk_models_new(vi, en);
    Models() { xk_models_set_user(models, user); }
    ~Models() {
        xk_models_free(models);
        xk_user_free(user);
        xk_lm_free(vi);
        xk_lm_free(en);
    }
};

// What the app holds after typing `keys` as the phone does, where a w alone stays a w.
std::string type(const std::string& keys, const XKModels* models = nullptr) {
    XKState* s = xk_state_new(XK_MODE_TELEX);
    xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
    if (models) xk_state_set_models(s, models);
    std::string doc;
    for (char c : keys) doc += xk_process_key(s, static_cast<unsigned char>(c), 0).commit;
    xk_state_free(s);
    return doc;
}

bool offers(const Models& m, const char* typed, const std::string& word) {
    const char* context[] = {"<s>"};
    char* out[64];
    const int n = xk_complete(m.models, context, 1, typed, out, nullptr, 64);
    bool found = false;
    for (int i = 0; i < n; ++i) {
        found = found || word == out[i];
        std::free(out[i]);
    }
    return found;
}

}  // namespace

TEST_CASE("the chat lists hold words no other list has, each once", "[slang]") {
    for (const char* name : {"slang-vi.txt", "slang-en.txt"}) {
        std::set<std::string> seen;
        const std::vector<Entry> all = entries(name);
        REQUIRE(all.size() > 400);
        const bool vi = std::string(name) == "slang-vi.txt";
        for (const Entry& e : all) {
            INFO(name << ": " << e.word);
            CHECK(seen.insert(e.word).second);
            std::u32string letters;
            int tone;
            REQUIRE(xrnkey::syllable_split(e.word, &letters, &tone));
            const xrnkey::Slang* s = xrnkey::slang_find(e.word);
            REQUIRE(s != nullptr);
            CHECK(s->coarse == (e.flag == '!'));
            CHECK(s->over_syllable == (e.flag == '='));
            if (vi) continue;
            CHECK(s->vi == false);
            CHECK(e.means.empty());
            CHECK(std::all_of(e.word.begin(), e.word.end(), [](char c) { return c >= 'a' && c <= 'z'; }));
        }
    }
}

TEST_CASE("every chat word ends as typed", "[slang]") {
    for (const char* name : {"slang-vi.txt", "slang-en.txt"}) {
        for (const Entry& e : entries(name)) {
            // Their keys are another word too ("was", "wee", "gets", "tú", "hớ"), and nothing before says which.
            if (e.word == "wá" || e.word == "wê" || e.word == "gét" || e.word == "tus" || e.word == "hows") continue;
            XKState* s = xk_state_new(XK_MODE_TELEX);
            xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
            INFO(name << ": " << e.word);
            // Typed key by key when its letters are its keys; else opened, which types its keys.
            std::string doc;
            if (std::all_of(e.word.begin(), e.word.end(), [](unsigned char c) { return c < 0x80; })) {
                for (char c : e.word) doc += xk_process_key(s, static_cast<unsigned char>(c), 0).commit;
                doc += xk_process_key(s, ' ', 0).commit;
                CHECK(doc == e.word + " ");
            } else {
                CHECK(xk_state_open_word(s, e.word.c_str()) == 1);
                CHECK(std::string(xk_process_key(s, ' ', 0).commit) == e.word + " ");
            }
            xk_state_free(s);
        }
    }
}

TEST_CASE("chat's words keep the marks typed on them", "[slang]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"trmuas ", "trmúa "}, {"ngkhacs ", "ngkhác "}, {"bmej ", "bmẹ "}, {"buhr ", "bủh "}, {"Trmuas ", "Trmúa "},
        {"nhmaf ", "nhmà "}, {"rizz ", "rizz "}, {"sus ", "sus "}, {"homie ", "homie "}, {"asap ", "asap "},
        {"hix ", "hix "}, {"ngta ", "ngta "}, {"hahaha ", "hahaha "}, {"hahah ", "hahah "}, {"ahihi ", "ahihi "},
        // Keys that are the way to type an everyday syllable still type it.
        {"oof ", "ồ "}, {"af ", "à "}, {"kys ", "ký "}, {"tit ", "tit "}, {"ass ", "as "}, {"tho ", "tho "},
        {"uwu ", "ưu "},
    };
    for (const Case& c : cases) {
        INFO("typing " << c.keys);
        CHECK(type(c.keys) == c.want);
    }
}

TEST_CASE("chat words are offered, the coarse ones never, unless the owner uses them", "[slang]") {
    Models m;
    CHECK(offers(m, "finn", "finna"));
    CHECK(offers(m, "ngt", "ngta"));
    CHECK(offers(m, "trmu", "trmúa"));
    CHECK_FALSE(offers(m, "kk", "kkk"));  // a laugh is nothing to finish
    CHECK_FALSE(offers(m, "haha", "hahaha"));
    for (const char* name : {"slang-vi.txt", "slang-en.txt"})
        for (const Entry& e : entries(name)) {
            if (e.flag != '!') continue;
            const std::string shape = xrnkey::letters_shape(e.word);
            for (size_t n = 1; n < shape.size(); ++n) {
                INFO(name << ", one that starts with " << shape.substr(0, n));
                CHECK_FALSE(offers(m, shape.substr(0, n).c_str(), e.word));
            }
        }
    const std::vector<Entry> all = entries("slang-en.txt");
    const auto coarse = std::find_if(all.begin(), all.end(), [](const Entry& e) { return e.flag == '!' && e.word.size() > 4; });
    REQUIRE(coarse != all.end());
    for (int i = 0; i < 2; ++i) xk_user_learn(m.user, "<s>", coarse->word.c_str());
    CHECK(offers(m, coarse->word.substr(0, 3).c_str(), coarse->word));
}

// A word with marks that is on no list used to be "<unk>": typed a hundred times, it was never learned.
TEST_CASE("a marked word of the owner's own is learned and then kept", "[slang]") {
    Models m;
    CHECK(xrnkey::context_token("Hảuto") == "hảuto");
    CHECK(xrnkey::context_token("Đkm") == "đkm");
    CHECK(xrnkey::context_token("straße") == "<unk>");
    CHECK(type("bufeet ", m.models) == "bufeet ");
    for (int i = 0; i < 2; ++i) xk_user_learn(m.user, "<s>", "buềt");
    CHECK(xk_user_count(m.user, nullptr, "buềt") == 2.0);
    CHECK(type("bufeet ", m.models) == "buềt ");
}

TEST_CASE("each letter of Vietnamese splits into its base and its tone, and nothing else does", "[letters]") {
    // plain, sắc, huyền, hỏi, ngã, nặng
    const std::vector<std::u32string> rows = {U"aáàảãạ", U"ăắằẳẵặ", U"âấầẩẫậ", U"eéèẻẽẹ", U"êếềểễệ", U"iíìỉĩị",
                                              U"oóòỏõọ", U"ôốồổỗộ", U"ơớờởỡợ", U"uúùủũụ", U"ưứừửữự", U"yýỳỷỹỵ"};
    std::map<char32_t, std::pair<char32_t, int>> want;
    for (char32_t c = U'a'; c <= U'z'; ++c) want[c] = want[c - 32] = {c, XK_TONE_NONE};
    want[U'đ'] = want[U'Đ'] = {U'đ', XK_TONE_NONE};
    for (const auto& row : rows)
        for (size_t t = 0; t < row.size(); ++t) want[row[t]] = want[xrnkey::vn_upper(row[t])] = {row[0], static_cast<int>(t)};
    REQUIRE(want.size() == 2 * (12 * 6 + 20 + 1));  // the vowels, the consonants of a-z, đ
    int wrong = 0;
    for (char32_t c = 1; c < 0x3000; ++c) {
        char utf8[5] = {};
        xrnkey::utf8_encode(c, utf8);
        std::u32string letters;
        int tone = -1;
        const bool split = xrnkey::syllable_split(utf8, &letters, &tone);
        const auto it = want.find(c);
        if (split != (it != want.end()) || (split && (letters != std::u32string(1, it->second.first) || tone != it->second.second))) {
            UNSCOPED_INFO("U+" << std::hex << static_cast<uint32_t>(c));
            ++wrong;
        }
    }
    CHECK(wrong == 0);
}
