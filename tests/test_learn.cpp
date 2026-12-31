// Personal words, against the small test models: vi-general.xklm lacks the
// five rare words (data/lm/test/vi-rare.txt) that the real model also gets
// wrong after a Vietnamese word, so learning has something to put right.
#include <catch2/catch_test_macros.hpp>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include <climits>
#include <sys/syscall.h>
#include <unistd.h>

#include "xrnkey.h"
#include "xrnkey_internal.h"

/* Every fsync the library makes, by what the descriptor names: the test's own
 * fsync stands in for libc's (the executable's symbol wins), records the path,
 * and does the real one. */
static std::vector<std::string> g_synced;
extern "C" int fsync(int fd) {
    char link[64], target[PATH_MAX];
    std::snprintf(link, sizeof link, "/proc/self/fd/%d", fd);
    const ssize_t n = readlink(link, target, sizeof target - 1);
    g_synced.emplace_back(n > 0 ? std::string(target, static_cast<size_t>(n)) : std::string());
    return static_cast<int>(syscall(SYS_fsync, fd));
}

namespace {

struct Setup {
    XKLm* vi = xk_lm_open((std::string(XRNKEY_TEST_LM_DIR) + "/vi-general.xklm").c_str());
    XKLm* en = xk_lm_open((std::string(XRNKEY_TEST_LM_DIR) + "/en.xklm").c_str());
    XKUser* user = xk_user_new();
    XKModels* models = xk_models_new(vi, en);
    Setup() { xk_models_set_user(models, user); }
    ~Setup() {
        xk_models_free(models);
        xk_user_free(user);
        xk_lm_free(vi);
        xk_lm_free(en);
    }

    /* What the app shows after typing `keys` (space-separated words) into a
     * fresh state, learning from them when `learn`. */
    std::string type(const std::string& keys, bool learn = false) const {
        XKState* s = xk_state_new(XK_MODE_TELEX);
        xk_state_set_models(s, models);
        xk_state_set_option(s, XK_OPT_LEARN, learn ? 1 : 0);
        std::string doc;
        for (char c : keys) doc += xk_process_key(s, static_cast<unsigned char>(c), 0).commit;
        xk_state_free(s);
        return doc;
    }
};

std::string tmp(const char* name) { return std::string(XRNKEY_TEST_TMP) + "/" + name; }

struct Pair {
    const char* keys;         // what is typed, Vietnamese context first
    const char* english;      // what comes out before learning
    const char* vietnamese;   // what the owner meant
    const char* unambiguous;  // keys for the same words that are not English
};

// The five rows the real model gets wrong (xk-eval, "the 19 words").
const std::vector<Pair> kFive = {
    {"ddooi boots ", "đôi boots ", "đôi bốt ", "ddooi bosot "},
    {"loox runs ", "lỗ runs ", "lỗ rún ", "loox rusn "},
    {"ddungs tips ", "đúng tips ", "đúng típ ", "ddungs tisp "},
    {"ngawns turn ", "ngắn turn ", "ngắn tủn ", "ngawns tunr "},
    {"nius virus ", "níu virus ", "níu víu ", "nius vius "},
};

}  // namespace

TEST_CASE("the five rare pairs come out right once learned", "[learn]") {
    Setup m;
    REQUIRE(m.vi != nullptr);
    REQUIRE(m.en != nullptr);
    for (const Pair& p : kFive) {
        INFO(p.keys);
        REQUIRE(m.type(p.keys) == p.english);         // the model alone: English
        REQUIRE(m.type(p.unambiguous) == p.vietnamese);  // keys that can only be Vietnamese
    }
    // The owner types each pair the unambiguous way, twice, with learning on.
    for (int i = 0; i < 2; ++i)
        for (const Pair& p : kFive) m.type(p.unambiguous, true);
    for (const Pair& p : kFive) {
        INFO(p.keys);
        CHECK(m.type(p.keys) == p.vietnamese);
    }
    // After an English word the same keys stay English: learning is by
    // pair, after the word before. Learned on its own, "bốt" was pushed
    // everywhere, and the real models made "my boots" Vietnamese.
    CHECK(m.type("my boots ") == "my boots ");
    CHECK(m.type("your turn ") == "your turn ");
    CHECK(m.type("the virus ") == "the virus ");
    for (const char* keys : {"two boots ", "it runs ", "two tips ", "it turn ", "two virus "}) {
        INFO(keys);
        std::string want = keys;
        CHECK(m.type(keys) == want);
    }
}

TEST_CASE("one use teaches nothing, and learning is off unless asked", "[learn]") {
    Setup m;
    m.type("ngawns tunr ", true);
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 1.0);
    CHECK(m.type("ngawns turn ") == "ngắn turn ");  // once is not enough
    m.type("ngawns tunr ");                          // learning off
    m.type("ngawns tunr ");
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 1.0);
    CHECK(m.type("ngawns turn ") == "ngắn turn ");
}

TEST_CASE("the frontend can teach words directly, as the phone will", "[learn]") {
    Setup m;
    for (int i = 0; i < 2; ++i) xk_user_learn(m.user, "Ngắn", "TỦN");  // stored lowercase
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 2.0);
    CHECK(xk_user_count(m.user, nullptr, "tủn") == 2.0);
    CHECK(m.type("ngawns turn ") == "ngắn tủn ");
    // Accent restoration uses the same personal words.
    std::vector<const char*> ctx = {"<s>", "ngắn"};
    std::vector<const char*> typed = {"tun"};
    char* out[1] = {nullptr};
    REQUIRE(xk_restore_run(m.models, ctx.data(), 2, typed.data(), 1, nullptr, out) == 1);
    CHECK(std::string(out[0]) == "tủn");
    std::free(out[0]);
    // Numbers, pauses and unknown text are not words to learn.
    xk_user_learn(m.user, nullptr, "<num>");
    xk_user_learn(m.user, nullptr, "123");
    CHECK(xk_user_count(m.user, nullptr, "<num>") == 0.0);
    // A word after a comma is learned after "<p>", and counted there.
    xk_user_learn(m.user, "<p>", "vâng");
    CHECK(xk_user_count(m.user, "<p>", "vâng") == 1.0);
    CHECK(xk_user_count(m.user, "<s>", "vâng") == 0.0);
}

TEST_CASE("the words learned can be listed, the most used first", "[learn]") {
    Setup m;
    char* none = xk_user_list(m.user);
    CHECK(std::string(none).empty());
    std::free(none);
    for (int i = 0; i < 3; ++i) xk_user_learn(m.user, "<s>", "alo");
    xk_user_learn(m.user, "alo", "Bạn");
    char* list = xk_user_list(m.user);
    CHECK(std::string(list) == "alo\t3\nbạn\t1\n");  // words only, not pairs; lowercase
    std::free(list);
    CHECK(xk_user_list(nullptr) == nullptr);
}

TEST_CASE("forgetting a word and fading old counts", "[learn]") {
    Setup m;
    for (int i = 0; i < 3; ++i) xk_user_learn(m.user, "ngắn", "tủn");
    xk_user_learn(m.user, "tủn", "rồi");
    CHECK(m.type("ngawns turn ") == "ngắn tủn ");
    xk_user_forget(m.user, "tủn");
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 0.0);
    CHECK(xk_user_count(m.user, "tủn", "rồi") == 0.0);
    CHECK(m.type("ngawns turn ") == "ngắn turn ");

    for (int i = 0; i < 4; ++i) xk_user_learn(m.user, "ngắn", "tủn");
    xk_user_decay(m.user, 0.5);
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 2.0);
    xk_user_decay(m.user, 0.2);  // 0.4: gone
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 0.0);
}

TEST_CASE("a word whose fix was refused stays refused until it is forgotten", "[learn]") {
    Setup m;
    const std::string before = m.type("ddooi boots ngawns turn teh the ");
    xk_user_learn(m.user, nullptr, "teh");
    CHECK(xk_user_refused(m.user, "teh") == 0);
    xk_user_refuse(m.user, "Teh");
    xk_user_refuse(m.user, "Teh");  // once is all there is to say
    CHECK(xk_user_refused(m.user, "teh") == 1);
    CHECK(xk_user_refused(m.user, "the") == 0);
    CHECK(xk_user_count(m.user, nullptr, "teh") == 1.0);  // no use of the word
    // It changes nothing in how words are weighed, or what is offered next.
    CHECK(m.type("ddooi boots ngawns turn teh the ") == before);
    // Years of the monthly fade leave it, and the word in the list, where it can be removed.
    for (int i = 0; i < 100; ++i) xk_user_decay(m.user, 0.9);
    CHECK(xk_user_refused(m.user, "teh") == 1);
    char* list = xk_user_list(m.user);
    CHECK(std::string(list) == "teh\t0.5\n");
    std::free(list);

    // In the file it is one more pair, which every version so far keeps and passes on.
    const std::string path = tmp("refused.txt");
    REQUIRE(xk_user_save(m.user, path.c_str()) == 0);
    std::ifstream f(path);
    const std::string text((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
    CHECK(text.find("\n!fix teh\t1000\n") != std::string::npos);
    XKUser* back = xk_user_new();
    CHECK(xk_user_load(back, path.c_str()) == 2);
    CHECK(xk_user_refused(back, "teh") == 1);
    xk_user_forget(back, "teh");
    CHECK(xk_user_refused(back, "teh") == 0);
    xk_user_free(back);
    // What is no word can't be refused.
    xk_user_refuse(m.user, "123");
    xk_user_refuse(m.user, "");
    CHECK(xk_user_refused(m.user, "123") == 0);
    CHECK(xk_user_refused(nullptr, "teh") == 0);
}

TEST_CASE("personal words survive a save and a load, and bad lines are skipped", "[learn]") {
    Setup m;
    for (int i = 0; i < 2; ++i) xk_user_learn(m.user, "ngắn", "tủn");
    xk_user_learn(m.user, "<s>", "Linh");
    const std::string path = tmp("learned.txt");
    REQUIRE(xk_user_save(m.user, path.c_str()) == 0);

    XKUser* back = xk_user_new();
    CHECK(xk_user_load(back, path.c_str()) == 4);  // tủn, linh, ngắn tủn, <s> linh
    CHECK(xk_user_count(back, "ngắn", "tủn") == 2.0);
    CHECK(xk_user_count(back, "<s>", "linh") == 1.0);

    std::ofstream(tmp("junk.txt")) << "# comment\nok\t3\n\tnoword\nnocount\t\nneg\t-2\n"
                                      "a b c\t2\nhuge\t1e300\nfine pair\t2\r\n<num>\t5\n";
    CHECK(xk_user_load(back, tmp("junk.txt").c_str()) == 2);  // "ok" and "fine pair"
    CHECK(xk_user_count(back, nullptr, "ok") == 3.0);
    CHECK(xk_user_count(back, "ngắn", "tủn") == 0.0);  // a load replaces what was there
    CHECK(xk_user_load(back, tmp("missing.txt").c_str()) == -1);

    // A save that cannot happen leaves no half-written file behind.
    const std::string bad = tmp("no-such-dir/learned.txt");
    CHECK(xk_user_save(m.user, bad.c_str()) == -1);
    CHECK(std::fopen((bad + ".part").c_str(), "r") == nullptr);
    xk_user_free(back);
}

TEST_CASE("a save reaches the disk before it replaces the words, and the rename does too", "[learn]") {
    // A phone switched off just after a save must find the old words or the
    // new ones, never an empty file: the new file is flushed to the disk before
    // the rename, and the folder after it (an empty table syncs as deletions).
    Setup m;
    for (int i = 0; i < 2; ++i) xk_user_learn(m.user, "ngắn", "tủn");
    const std::string path = tmp("durable.txt");
    char dir[PATH_MAX];
    REQUIRE(realpath(XRNKEY_TEST_TMP, dir) != nullptr);
    g_synced.clear();
    REQUIRE(xk_user_save(m.user, path.c_str()) == 0);
    REQUIRE(g_synced.size() == 2);
    CHECK(g_synced[0].rfind(std::string(dir) + "/durable.txt.", 0) == 0);  // the new file, before its rename
    CHECK(g_synced[1] == dir);                                             // then the folder
    XKUser* back = xk_user_new();
    CHECK(xk_user_load(back, path.c_str()) == 2);
    xk_user_free(back);
}

TEST_CASE("broken UTF-8 is read no further than its own bytes", "[learn][utf8]") {
    // A Latin-1 or hand-edited user-dict.txt, or surrounding text, can end a
    // string in the middle of a character. Each test string sits in a heap
    // block of exactly its size, so a read past its NUL is a read past the
    // block (the memory checker reports it).
    for (const std::string bad : {"\xc3", "\xe1", "\xe1\xbb", "\xf0\x9f", "\xf0\x9f\x98", "\xe1" "A"}) {
        std::vector<char> heap(bad.begin(), bad.end());
        heap.push_back('\0');
        heap.shrink_to_fit();
        uint32_t cp = 0;
        int len = 0;
        CHECK(xrnkey::utf8_decode(heap.data(), &cp, &len) == -1);
        CHECK(len == 1);
    }
    uint32_t cp = 0;
    int len = 0;
    REQUIRE(xrnkey::utf8_decode("\xe1\xbb\x87", &cp, &len) == 0);  // ệ
    CHECK((cp == 0x1EC7 && len == 3));

    Setup m;
    const std::string word = "ph\xe1";  // "phá" cut short
    std::vector<char> heap(word.begin(), word.end());
    heap.push_back('\0');
    xk_user_learn(m.user, heap.data(), heap.data());
    xk_user_learn(m.user, "<s>", heap.data());
}

TEST_CASE("only whole UTF-8 counts as a letter of a personal word", "[learn][utf8]") {
    using xrnkey::clean_utf8;
    for (const char* good : {"", "a", "không", "từ mới", "\xc2\x80", "\xe0\xa0\x80", "\xf0\x9f\x98\x80", "\xf4\x8f\xbf\xbf"}) CHECK(clean_utf8(good));
    // Cut short, a stray middle byte, the long spelling of '/', half a surrogate pair, past the
    // last code point, control characters.
    for (const char* bad : {"\xc3", "a\xe1\xbb", "\x80", "\xff", "\xc0\xaf", "\xe0\x80\xaf", "\xf0\x80\x80\xaf", "\xed\xa0\x80",
                            "\xf4\x90\x80\x80", "\x1b", "\x7f"})
        CHECK_FALSE(clean_utf8(bad));

    const std::string path = tmp("not-utf8-pairs.txt");
    std::ofstream(path) << "ch\xe1o\t5\nch\xc3\xa1o\t5\n\xed\xa0\x80\t5\n";
    XKUser* u = xk_user_new();
    CHECK(xk_user_load(u, path.c_str()) == 1);
    CHECK(xk_user_count(u, nullptr, "ch\xc3\xa1o") == 5);
    xk_user_free(u);
}

// "hix" (chat, a sob) ends as typed, as in Laban Key, but "hĩ" is a word after "hậu" (hậu hĩ,
// generous): where the words before make the syllable far likelier, it wins.
TEST_CASE("chat typed as itself gives way to its syllable where the words before want it", "[learn]") {
    Setup m;
    CHECK(m.type("hix ") == "hix ");
    CHECK(m.type("haaju hix ") == "hậu hix ");  // the test models know neither
    for (int i = 0; i < 4; ++i) xk_user_learn(m.user, "hậu", "hĩ");
    CHECK(m.type("haaju hix ") == "hậu hĩ ");
    CHECK(m.type("hix ") == "hix ");
    CHECK(m.type("ddi hix ") == "đi hix ");
}

// The laptop's personal words: user-dict.txt (the phone's words, which xk-sync brings, and the
// laptop's own, which xk-dict adds) and the phone's word pairs (xk-sync's word-pairs.txt), read
// into one table, so a pair the owner taught the phone decides on the laptop too.
TEST_CASE("the laptop reads user-dict.txt and the phone's pairs into one table", "[learn][laptop]") {
    Setup m;
    const std::string dict = tmp("user-dict.txt"), pairs = tmp("word-pairs.txt");
    std::ofstream(dict) << "# a comment\n"
                           "tủn\t2000\n"        // from the phone: typed twice there
                           "Xern\t3000\n"       // added on the laptop, as the owner wrote it
                           "từ mới\t9000\n"     // a phrase, which is no pair
                           "C++\t5000\n"        // no word the models have
                           "nofreq\t\nneg\t-3\n";
    std::ofstream(pairs) << "# xk-sync: the phone's word pairs\n"
                            "ngắn tủn\t2\n";
    CHECK(m.type("ngawns turn ") == "ngắn turn ");  // the models alone
    REQUIRE(xk_user_merge(m.user, dict.c_str(), XK_USER_DICT) == 2);
    CHECK(m.type("ngawns turn ") == "ngắn turn ");  // a word alone pushes nothing anywhere
    REQUIRE(xk_user_merge(m.user, pairs.c_str(), XK_USER_FILE) == 1);
    CHECK(m.type("ngawns turn ") == "ngắn tủn ");
    CHECK(m.type("your turn ") == "your turn ");  // after an English word, still English
    CHECK(xk_user_count(m.user, nullptr, "tủn") == 2.0);
    CHECK(xk_user_count(m.user, nullptr, "xern") == 3.0);
    CHECK(xk_user_count(m.user, "từ", "mới") == 0.0);
    CHECK(xk_user_count(m.user, nullptr, "từ mới") == 0.0);

    // Read again (the next reload), nothing doubles: the same word from both sides is one word.
    REQUIRE(xk_user_merge(m.user, dict.c_str(), XK_USER_DICT) == 2);
    REQUIRE(xk_user_merge(m.user, pairs.c_str(), XK_USER_FILE) == 1);
    CHECK(xk_user_count(m.user, nullptr, "tủn") == 2.0);
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 2.0);

    // Where both have a word, the larger count stays, whichever comes first; neither wipes the
    // other's words.
    const std::string learned = tmp("laptop-learned.txt");
    std::ofstream(learned) << "tủn\t5\nkhéo\t4\nngắn tủn\t1\n";
    REQUIRE(xk_user_merge(m.user, learned.c_str(), XK_USER_FILE) == 3);
    CHECK(xk_user_count(m.user, nullptr, "tủn") == 5.0);
    CHECK(xk_user_count(m.user, nullptr, "khéo") == 4.0);
    CHECK(xk_user_count(m.user, nullptr, "xern") == 3.0);
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 2.0);

    // A file that doesn't read changes nothing.
    CHECK(xk_user_merge(m.user, tmp("missing.txt").c_str(), XK_USER_DICT) == -1);
    CHECK(xk_user_count(m.user, nullptr, "tủn") == 5.0);
    CHECK(xk_user_merge(m.user, dict.c_str(), 7) == -1);
}

TEST_CASE("a word removed from user-dict.txt takes the phone's pairs with it", "[learn][laptop]") {
    Setup m;
    const std::string dict = tmp("user-dict-removed.txt"), pairs = tmp("word-pairs-removed.txt");
    std::ofstream(dict) << "ngắn\t4000\n";  // "tủn" was removed here (xk-dict remove)
    std::ofstream(pairs) << "ngắn tủn\t2\n<s> ngắn\t3\n";  // the phone hasn't synced since
    REQUIRE(xk_user_merge(m.user, dict.c_str(), XK_USER_DICT) == 1);
    REQUIRE(xk_user_merge(m.user, pairs.c_str(), XK_USER_FILE) == 2);
    CHECK(m.type("ngawns turn ") == "ngắn tủn ");
    xk_user_keep_pairs_of_words(m.user);
    CHECK(xk_user_count(m.user, "ngắn", "tủn") == 0.0);
    CHECK(xk_user_count(m.user, "<s>", "ngắn") == 3.0);
    CHECK(m.type("ngawns turn ") == "ngắn turn ");
}
