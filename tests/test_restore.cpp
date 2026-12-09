// Accent restoration, against the small model built from the made-up text
// in data/lm/test/vi.txt (which is why "bàn" follows "cái" there, and
// "cố" only ever comes before "gắng").
#include <catch2/catch_test_macros.hpp>
#include <cstdlib>
#include <string>
#include <vector>

#include "xrnkey.h"

namespace {

/* The Vietnamese model alone: restoration as it was before the English
 * model joined it (test_bilingual has both). */
struct Model {
    XKLm* vi = xk_lm_open((std::string(XRNKEY_TEST_LM_DIR) + "/vi.xklm").c_str());
    XKModels* lm = xk_models_new(vi, nullptr);
    ~Model() {
        xk_models_free(lm);
        xk_lm_free(vi);
    }
};

std::vector<XKCandidate> restore(XKModels* lm, std::vector<const char*> ctx, const char* typed) {
    std::vector<XKCandidate> out(32);
    int n = xk_restore_word(lm, ctx.data(), static_cast<int>(ctx.size()), typed, out.data(),
                            static_cast<int>(out.size()));
    out.resize(static_cast<size_t>(n));
    return out;
}

std::string best(XKModels* lm, std::vector<const char*> ctx, const char* typed) {
    auto c = restore(lm, ctx, typed);
    return c.empty() ? "" : c[0].text;
}

std::vector<std::string> run(XKModels* lm, std::vector<const char*> ctx, std::vector<const char*> typed,
                             const char* next = nullptr) {
    std::vector<char*> raw(typed.size(), nullptr);
    int n = xk_restore_run(lm, ctx.data(), static_cast<int>(ctx.size()), typed.data(),
                           static_cast<int>(typed.size()), next, raw.data());
    std::vector<std::string> out;
    for (int i = 0; i < n; ++i) {
        out.emplace_back(raw[static_cast<size_t>(i)]);
        std::free(raw[static_cast<size_t>(i)]);
    }
    return out;
}

bool offers(const std::vector<XKCandidate>& c, const std::string& text) {
    for (const auto& x : c)
        if (text == x.text) return true;
    return false;
}

}  // namespace

TEST_CASE("a word typed without marks gets its accents back", "[restore]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    CHECK(best(m.lm, {"<s>", "tôi"}, "khong") == "không");
    CHECK(best(m.lm, {"tôi", "không"}, "duoc") == "được");
    // Every syllable of the shape is offered, not only the model's.
    auto c = restore(m.lm, {"<s>"}, "duoc");
    CHECK(offers(c, "được"));
    CHECK(offers(c, "dược"));
    CHECK(offers(c, "đuốc"));  // attested, never in the test text
    for (size_t i = 1; i < c.size(); ++i) CHECK(c[i - 1].score >= c[i].score);
    CHECK(c[0].type == XK_CAND_RESTORED);
}

TEST_CASE("the words before choose between readings of the same shape", "[restore]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    CHECK(best(m.lm, {"<s>", "cái"}, "ban") == "bàn");
    CHECK(best(m.lm, {"<s>", "chào"}, "ban") == "bạn");
    CHECK(best(m.lm, {"công", "ty"}, "duoc") == "dược");
}

TEST_CASE("the typed letters' case carries over", "[restore]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    CHECK(best(m.lm, {"<s>", "tôi"}, "Khong") == "Không");
    CHECK(best(m.lm, {"<s>", "tôi"}, "KHONG") == "KHÔNG");
    CHECK(best(m.lm, {"tôi", "không"}, "Duoc") == "Được");
}

TEST_CASE("words that are not Vietnamese stay as typed", "[restore]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    auto c = restore(m.lm, {"<s>"}, "ko");  // no syllable has this shape
    REQUIRE(c.size() == 1);
    CHECK(std::string(c[0].text) == "ko");
    CHECK(c[0].type == XK_CAND_AS_TYPED);
    CHECK(best(m.lm, {"gửi"}, "file") == "file");  // a token the model knows
    // Not a word restoration takes: marks already typed, or not letters.
    CHECK(restore(m.lm, {}, "không").empty());
    CHECK(restore(m.lm, {}, "8h").empty());
    CHECK(restore(m.lm, {}, "").empty());
    CHECK(xk_restore_word(nullptr, nullptr, 0, "khong", nullptr, 0) == 0);
}

TEST_CASE("a run is decoded whole, so a later word fixes an earlier one", "[restore]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    // Alone, "co" is "có"; with "gang" after it, the pair is "cố gắng".
    CHECK(best(m.lm, {"<s>"}, "co") == "có");
    CHECK(run(m.lm, {"<s>"}, {"co", "gang"}) == std::vector<std::string>{"cố", "gắng"});
    CHECK(run(m.lm, {"<s>"}, {"Toi", "khong", "biet"}) ==
          std::vector<std::string>{"Tôi", "không", "biết"});
    CHECK(run(m.lm, {"<s>"}, {"co", "8h"}).empty());
    CHECK(run(m.lm, {"<s>"}, {}).empty());
    std::vector<const char*> nine(9, "co");
    CHECK(run(m.lm, {}, nine).empty());
}

TEST_CASE("knowing the sentence ends picks the reading that ends it", "[restore]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    // In the test text "nhẹ" follows "khá" most often but never ends a
    // sentence; "khá nhé" does. So "kha nhe" is "khá nhẹ" while the
    // sentence may go on, and "khá nhé" once a full stop ends it.
    CHECK(run(m.lm, {"<s>", "bạn"}, {"kha", "nhe"}) == std::vector<std::string>{"khá", "nhẹ"});
    CHECK(run(m.lm, {"<s>", "bạn"}, {"kha", "nhe"}, "</s>") == std::vector<std::string>{"khá", "nhé"});
    // A next token the model does not know changes nothing.
    CHECK(run(m.lm, {"<s>"}, {"co", "gang"}, "xyzzy") == std::vector<std::string>{"cố", "gắng"});
}

namespace {

/* The suggestions for the word in progress once `keys` are typed into a
 * state with the model (the words before committed by Space as they go). */
std::vector<std::string> suggested(XKModels* lm, const std::string& keys, int max = 4) {
    XKState* s = xk_state_new(XK_MODE_TELEX);
    xk_state_set_models(s, lm);
    for (char c : keys) xk_process_key(s, static_cast<unsigned char>(c), 0);
    std::vector<char*> raw(static_cast<size_t>(max), nullptr);
    int n = xk_state_restore_suggestions(s, raw.data(), max);
    std::vector<std::string> out;
    for (int i = 0; i < n; ++i) {
        out.emplace_back(raw[static_cast<size_t>(i)]);
        std::free(raw[static_cast<size_t>(i)]);
    }
    xk_state_free(s);
    return out;
}

}  // namespace

TEST_CASE("the word in progress typed without marks is offered accented", "[restore][suggest]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    auto s = suggested(m.lm, "tooi khong");
    REQUIRE(!s.empty());
    CHECK(s[0] == "không");
    CHECK(suggested(m.lm, "Khong").at(0) == "Không");
    // Its other accented readings follow, none twice, never the word as typed.
    s = suggested(m.lm, "duoc", 8);
    REQUIRE(s.size() >= 2);
    CHECK(s[0] == "được");
    for (size_t i = 0; i < s.size(); ++i) {
        CHECK(s[i] != "duoc");
        for (size_t j = 0; j < i; ++j) CHECK(s[i] != s[j]);
    }
    CHECK(suggested(m.lm, "duoc", 1).size() == 1);
}

TEST_CASE("words typed without marks before the word are read with it", "[restore][suggest]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    // After "cái" the test text has "bàn", after "chào" "bạn" (as above).
    // Typed without marks, those words are "cai" and "chao" in the field;
    // read again with "ban", they still choose.
    CHECK(suggested(m.lm, "cai ban").at(0) == "bàn");
    CHECK(suggested(m.lm, "chao ban").at(0) == "bạn");
    CHECK(suggested(m.lm, "co gang").at(0) == "gắng");
    // A full stop starts afresh.
    CHECK(suggested(m.lm, "cai. ban") == suggested(m.lm, "ban"));
}

TEST_CASE("a word with marks, or one that reads best as typed, is offered nothing", "[restore][suggest]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    CHECK(suggested(m.lm, "khoong").empty());  // shows "không" already
    CHECK(suggested(m.lm, "khongf").empty());  // "không"
    CHECK(suggested(m.lm, "gui file").empty());
    CHECK(suggested(m.lm, "ko").empty());
    CHECK(suggested(m.lm, "").empty());
    CHECK(suggested(m.lm, "khong ").empty());  // no word in progress
    // Without a model, nothing.
    XKState* s = xk_state_new(XK_MODE_TELEX);
    for (char c : std::string("khong")) xk_process_key(s, static_cast<unsigned char>(c), 0);
    char* out[2] = {nullptr, nullptr};
    CHECK(xk_state_restore_suggestions(s, out, 2) == 0);
    CHECK(xk_state_restore_suggestions(nullptr, out, 2) == 0);
    xk_state_free(s);
}

TEST_CASE("Space still commits the word as typed", "[restore][suggest]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    XKState* s = xk_state_new(XK_MODE_TELEX);
    xk_state_set_models(s, m.lm);
    std::string doc;
    for (char c : std::string("toi khong ")) {
        XKResult r = xk_process_key(s, static_cast<unsigned char>(c), 0);
        doc += r.commit;
        if (!r.consumed) doc += c;
    }
    CHECK(doc == "toi khong ");
    xk_state_free(s);
}

TEST_CASE("a picked suggestion is the word before the next one", "[restore][suggest]") {
    Model m;
    REQUIRE(m.vi != nullptr);
    for (auto [pick, want] : std::vector<std::pair<const char*, const char*>>{{"cái", "bàn"}, {"chào", "bạn"}}) {
        INFO(pick);
        XKState* s = xk_state_new(XK_MODE_TELEX);
        xk_state_set_models(s, m.lm);
        for (char c : std::string("cai")) xk_process_key(s, static_cast<unsigned char>(c), 0);
        xk_state_take_word(s, pick);  // the frontend put it in the field
        char* gone = xk_state_get_preedit(s);
        CHECK(std::string(gone).empty());
        std::free(gone);
        xk_process_key(s, ' ', 0);
        for (char c : std::string("ban")) xk_process_key(s, static_cast<unsigned char>(c), 0);
        char* out[1] = {nullptr};
        REQUIRE(xk_state_restore_suggestions(s, out, 1) == 1);
        CHECK(std::string(out[0]) == want);
        std::free(out[0]);
        xk_state_free(s);
    }
}
