#include <catch2/catch_test_macros.hpp>
#include <xrnkey.h>
#include <cstring>
#include <string>

static XKState* make_telex() { return xk_state_new(XK_MODE_TELEX); }

static std::string process_string(XKState* s, const char* input) {
    std::string result;
    for (const char* p = input; *p; ++p) {
        XKResult r = xk_process_key(s, static_cast<uint32_t>(*p), 0);
        if (r.commit[0]) result += r.commit;
    }
    XKResult r = xk_process_key(s, 0x20, 0);
    if (r.commit[0]) result += r.commit;
    return result;
}

TEST_CASE("Telex basic vowels", "[telex]") {
    /* Catch2 runs the test case once per SECTION, so a state made out here
     * leaked on every run whose section makes its own. */
    XKState* s = nullptr;

    SECTION("aa -> â") {
        s = make_telex();
        XKResult r = xk_process_key(s, 'a', 0);
        r = xk_process_key(s, 'a', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("ee -> ê") {
        s = make_telex();
        xk_process_key(s, 'e', 0);
        XKResult r = xk_process_key(s, 'e', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("oo -> ô") {
        s = make_telex();
        xk_process_key(s, 'o', 0);
        XKResult r = xk_process_key(s, 'o', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("dd -> đ") {
        s = make_telex();
        xk_process_key(s, 'd', 0);
        XKResult r = xk_process_key(s, 'd', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("ow -> ơ") {
        s = make_telex();
        xk_process_key(s, 'o', 0);
        XKResult r = xk_process_key(s, 'w', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("aw -> ă") {
        s = make_telex();
        xk_process_key(s, 'a', 0);
        XKResult r = xk_process_key(s, 'w', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }
}

TEST_CASE("Telex tone marks", "[telex]") {
    SECTION("as -> á (sắc)") {
        XKState* s = make_telex();
        xk_process_key(s, 'a', 0);
        XKResult r = xk_process_key(s, 's', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("af -> à (huyền)") {
        XKState* s = make_telex();
        xk_process_key(s, 'a', 0);
        XKResult r = xk_process_key(s, 'f', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("ar -> ả (hỏi)") {
        XKState* s = make_telex();
        xk_process_key(s, 'a', 0);
        XKResult r = xk_process_key(s, 'r', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("ax -> ã (ngã)") {
        XKState* s = make_telex();
        xk_process_key(s, 'a', 0);
        XKResult r = xk_process_key(s, 'x', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }

    SECTION("aj -> ạ (nặng)") {
        XKState* s = make_telex();
        xk_process_key(s, 'a', 0);
        XKResult r = xk_process_key(s, 'j', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }
}

TEST_CASE("Telex word composition", "[telex]") {
    SECTION("xin chao -> xin chào") {
        XKState* s = make_telex();
        std::string result = process_string(s, "xin chao");
        REQUIRE(result.find("xin") != std::string::npos);
        xk_state_free(s);
    }

    SECTION("viet nam") {
        XKState* s = make_telex();
        std::string result = process_string(s, "viet nam");
        REQUIRE(result.find("viet") != std::string::npos);
        xk_state_free(s);
    }
}

TEST_CASE("Telex backspace undo", "[telex]") {
    XKState* s = make_telex();
    xk_process_key(s, 'a', 0);
    xk_process_key(s, 'a', 0);
    XKResult r = xk_process_key(s, 0xFF08, 0);
    REQUIRE(r.consumed == 1);
    xk_state_free(s);
}

TEST_CASE("Telex pass-through English", "[telex]") {
    XKState* s = make_telex();
    std::string result = process_string(s, "hello");
    REQUIRE(result.find("hello") != std::string::npos);
    xk_state_free(s);
}

TEST_CASE("Telex Ctrl+Shift toggle", "[telex]") {
    XKState* s = make_telex();
    XKResult r = xk_process_key(s, 0, 0x05);
    REQUIRE(r.consumed == 1);
    REQUIRE(r.reset == 1);
    xk_state_free(s);
}

TEST_CASE("Telex multiple vowels", "[telex]") {
    SECTION("uuw -> ư") {
        XKState* s = make_telex();
        xk_process_key(s, 'u', 0);
        xk_process_key(s, 'u', 0);
        XKResult r = xk_process_key(s, 'w', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }
}

TEST_CASE("Telex tone on multi-char syllable", "[telex]") {
    SECTION("tooi -> tôi with tone") {
        XKState* s = make_telex();
        xk_process_key(s, 't', 0);
        xk_process_key(s, 'o', 0);
        xk_process_key(s, 'o', 0);
        xk_process_key(s, 'i', 0);
        XKResult r = xk_process_key(s, 's', 0);
        REQUIRE(r.consumed == 1);
        xk_state_free(s);
    }
}

/* Regression: Telex `w` is a syllable-level modifier. It used to fire only
 * when the buffer ENDED in o/a/u, so "nguoiw" (ending in 'i') appended a
 * literal w and a following tone key landed on the wrong vowel --
 * "nguoiwf" came out "nguoìw". It also horned one vowel and stopped, so the
 * "uo" cluster Vietnamese writes "ươ" came out "uơ". */
TEST_CASE("Telex w applies across the whole vowel nucleus", "[telex]") {
    /* process_string() finalizes with Space, so expectations carry it. */
    SECTION("uo takes a horn on both vowels") {
        XKState* s = make_telex();
        REQUIRE(process_string(s, "uow") == "ươ "); /* ươ */
        xk_state_free(s);
    }

    SECTION("w reaches the nucleus from after a later nucleus vowel") {
        XKState* s = make_telex();
        REQUIRE(process_string(s, "nguoiwf") == "người "); /* người */
        xk_state_free(s);
    }

    SECTION("w reaches the nucleus from behind the coda") {
        XKState* s = make_telex();
        REQUIRE(process_string(s, "duongw") == "dương "); /* dương */
        xk_state_free(s);
    }

    SECTION("canonical spelling still works") {
        XKState* s = make_telex();
        REQUIRE(process_string(s, "nguwowif") == "người "); /* người */
        xk_state_free(s);
    }

    SECTION("w stays literal when the nucleus takes no mark") {
        XKState* s = make_telex();
        REQUIRE(process_string(s, "new") == "new ");
        xk_state_free(s);
    }
}

/* Bilingual auto-switch: a tone key must not fire inside a word Vietnamese
 * could not spell. "word" used to become "wỏd" because 'r' followed a vowel,
 * and "hello" became "helló". The decision comes from the real onset/coda
 * tables via can_begin_vn_syllable(), not from counting vowel-less letters --
 * that older heuristic rejected "ngh", so "nghieeng" never reached
 * "nghiêng". */
TEST_CASE("Telex leaves English words alone", "[telex]") {
    struct Case { const char* keys; const char* want; };
    /* Impossible onsets (w-, sh-, st-, br-, j-, z-, fl-) and impossible
     * codas (hel-, wor-, hel-p) each rule the word out. */
    const Case cases[] = {
        {"word", "word "},   {"show", "show "},   {"hello", "hello "},
        {"star", "star "},   {"brown", "brown "}, {"just", "just "},
        {"zero", "zero "},   {"flow", "flow "},   {"world", "world "},
        {"help", "help "},   {"first", "first "}, {"stress", "stress "},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        REQUIRE(process_string(s, c.keys) == c.want);
        xk_state_free(s);
    }
}

TEST_CASE("Telex still composes real Vietnamese syllables", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"xin", "xin "},
        {"chaof", "chào "},
        {"vieejt", "việt "},
        {"khoong", "không "},
        {"quoocs", "quốc "},
        {"ddaau", "đâu "},
        /* "ngh" is a real onset -- the old vowel-less-letter count rejected it */
        {"nghieeng", "nghiêng "},
        {"nghee", "nghê "},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        REQUIRE(process_string(s, c.keys) == c.want);
        xk_state_free(s);
    }
}

/* Chat spells words outside quốc ngữ, typing their marks on purpose: "đơu"
 * for đâu, "zậy" and "dzậy" for vậy, "kái" for cái, "ngèo" for nghèo, "wá"
 * for quá. They used to fall back to their keys as an English word does once
 * the spelling went wrong ("ddowu", "kais", "ngeof"), or never took the mark
 * ("zaa"). Typing now takes Vietnamese onsets (and z, dz, w, f, j) before any
 * rime, so marks and tones always land; a word whose keys are English still
 * ends as English, and onsets or codas Vietnamese has none of still leave a
 * word as typed. */
TEST_CASE("Telex keeps the spellings chat uses", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"ddowu", "đơu "},   {"ddowus", "đớu "},  {"ddoou", "đôu "},
        {"zaayj", "zậy "},   {"dzaayj", "dzậy "}, {"zeef", "zề "},
        {"zui", "zui "},     {"kais", "kái "},    {"ngeof", "ngèo "},
        {"quaas", "quấ "},   {"moaf", "mòa "},    {"fair", "fair "},
        {"zoom", "zoom "},   {"zone", "zone "},   {"zero", "zero "},
        {"text", "text "},   {"user", "user "},   {"law", "law "},
        {"just", "just "},   {"word", "word "},   {"ckoongf", "ckoongf "},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        REQUIRE(process_string(s, c.keys) == c.want);
        xk_state_free(s);
    }
    /* With w alone a letter (Laban Key's simple Telex): "wá" while typed;
     * its keys are English, so Space ends it "was". */
    XKState* s = make_telex();
    xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
    REQUIRE(process_string(s, "waf") == "wà ");
    std::string shown;
    for (const char* p = "was"; *p; ++p) shown = xk_process_key(s, static_cast<uint32_t>(*p), 0).preedit;
    REQUIRE(shown == "wá");
    REQUIRE(std::string(xk_process_key(s, 0x20, 0).commit) == "was ");
    xk_state_free(s);
}

/* Typed for feeling, a word goes on in its last letter: Laban Key keeps the syllable, its tone
 * where it was, and the letters after it as typed, Space too. These are what it showed on the
 * owner's phone. This showed the keys once the word was no syllable ("naofoooooo"); after
 * BackSpace reopened "nào", the tone key among them ("nafoooo"). */
TEST_CASE("A word stretched for feeling stays its syllable, as in Laban Key", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"naofoooooo", "nàooooooo"}, {"vaixiiiiii", "vãiiiiiii"}, {"trowfiiiii", "trờiiiii"},
        {"ddaayyyyyy", "đâyyyyyy"},  {"owiiiiii", "ơiiiiii"},     {"khoongggg", "khôngggg"},
        {"uwfuuuu", "ừuuuu"},        {"naofo", "nàoo"},           {"Naofooo", "Nàoooo"},
        // An a after "quá" is "quấ" while that can still be a syllable; the next takes it back.
        {"quasaaaaa", "quáaaaa"},    {"dajaaaaa", "dạaaaa"},
        // As before, and as in Laban Key: no syllable before the run, or its mark taken back.
        {"naoooooof", "naoooooof"},  {"vaiiiiiix", "vaiiiiiix"},  {"hahaaaaaa", "hahaaaaaa"},
        {"tooooo", "toooo"},         {"ddeeeeee", "đeeeee"},      {"hixxxxx", "hixxxx"},
        // An English word with a key too many is a slip in it, not a syllable stretched.
        {"costt", "costt"},          {"lastt", "lastt"},          {"thesee", "these"},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
        INFO("typing " << c.keys);
        std::string shown;
        for (const char* p = c.keys; *p; ++p) shown = xk_process_key(s, static_cast<uint32_t>(*p), 0).preedit;
        if (std::string(c.keys) != "thesee") CHECK(shown == c.want);
        CHECK(std::string(xk_process_key(s, 0x20, 0).commit) == std::string(c.want) + " ");
        xk_state_free(s);
    }
    // "nào", BackSpace, then o's: the o that went comes back, and the rest are stretched.
    XKState* s = make_telex();
    std::string shown;
    for (const char* p = "naof"; *p; ++p) xk_process_key(s, static_cast<uint32_t>(*p), 0);
    xk_process_key(s, 0xFF08, 0);
    for (const char* p = "oooo"; *p; ++p) shown = xk_process_key(s, static_cast<uint32_t>(*p), 0).preedit;
    CHECK(shown == "nàoooo");
    xk_state_free(s);
    // Without auto-restore the tone stays on its syllable, not over the o's.
    s = make_telex();
    xk_state_set_option(s, XK_OPT_AUTO_RESTORE, 0);
    REQUIRE(process_string(s, "naofooo") == "nàoooo ");
    xk_state_free(s);
}

/* The phone's English keyboard: no marks at all, so Telex's keys are letters
 * ("vieetj", "off", "text"); a digit or an apostrophe stays inside the word;
 * punctuation and Space end it as typed. */
TEST_CASE("Plain mode types letters as they are", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"vieetj", "vieetj "}, {"off", "off "},   {"text", "text "}, {"of", "of "},
        {"don't", "don't "},   {"mp3", "mp3 "},   {"ddaau", "ddaau "},
    };
    for (const auto& c : cases) {
        XKState* s = xk_state_new(XK_MODE_PLAIN);
        INFO("typing " << c.keys);
        REQUIRE(process_string(s, c.keys) == c.want);
        xk_state_free(s);
    }
    XKState* s = xk_state_new(XK_MODE_PLAIN);
    REQUIRE(process_string(s, "hi,") == "hi,");  /* the comma ends "hi"; Space then goes to the app */
    xk_state_free(s);
}

/* Enter used to be unhandled: it reached the application while the composing
 * block was still pending, so the word was silently abandoned. It then
 * registered the word but swallowed the Enter, so every line needed two.
 * It now commits the pending syllable the way Space does, minus the
 * trailing character, and still reaches the application. */
TEST_CASE("Enter registers the pending word", "[telex]") {
    SECTION("Enter commits the composed syllable and passes through") {
        XKState* s = make_telex();
        for (const char* p = "chaof"; *p; ++p) {
            xk_process_key(s, static_cast<uint32_t>(*p), 0);
        }
        XKResult r = xk_process_key(s, 0xFF0D, 0); /* Return */
        REQUIRE(std::string(r.commit) == "chào");
        REQUIRE(r.consumed == 0);
        xk_state_free(s);
    }

    SECTION("Space still appends its space") {
        XKState* s = make_telex();
        for (const char* p = "chaof"; *p; ++p) {
            xk_process_key(s, static_cast<uint32_t>(*p), 0);
        }
        XKResult r = xk_process_key(s, 0x20, 0);
        REQUIRE(std::string(r.commit) == "chào ");
        xk_state_free(s);
    }

    SECTION("Enter with nothing pending passes through unconsumed") {
        XKState* s = make_telex();
        XKResult r = xk_process_key(s, 0xFF0D, 0);
        REQUIRE(r.consumed == 0);
        REQUIRE(r.commit[0] == '\0');
        xk_state_free(s);
    }
}

/* Found by round-tripping the whole dictionary: keystrokes -> engine -> word.
 * Open syllables took the tone on the FIRST vowel, which is right for two
 * vowels but wrong for a triphthong -- "ngoai"+f gave "ngòai". And "DD"
 * always produced lowercase đ. */
TEST_CASE("Telex tone lands correctly on open triphthongs", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"ngoaif", "ngoài "},  {"xoaif", "xoài "},   {"loaij", "loại "},
        {"thoaij", "thoại "},  {"ngoaij", "ngoại "},
        /* two-vowel open syllables must be unchanged */
        {"chaof", "chào "},    {"hoaf", "hòa "},     {"cuar", "của "},
        /* coda still takes the last vowel */
        {"toans", "toán "},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        REQUIRE(process_string(s, c.keys) == c.want);
        xk_state_free(s);
    }
}

TEST_CASE("Telex DD keeps its case", "[telex]") {
    XKState* s = make_telex();
    REQUIRE(process_string(s, "DDaf") == "Đà ");
    xk_state_free(s);
    s = make_telex();
    REQUIRE(process_string(s, "ddaf") == "đà ");
    xk_state_free(s);
}

/* What the field shows after `keys` (BackSpace is '<'), and the preedit before the last key's
 * result is committed: Space is a key like the others here. */
static std::string shown_after(XKState* s, const char* keys) {
    std::string shown;
    for (const char* p = keys; *p; ++p)
        shown = xk_process_key(s, *p == '<' ? 0xFF08u : static_cast<uint32_t>(*p), 0).preedit;
    return shown;
}

/* A key typed again takes back its effect (Telex's "ass" is "as"), and it did so from afar:
 * the second x of "hixhix" took back the first x's tone, and the word ended as "hihix", which
 * is neither what was typed nor a word. Laban Key keeps "hixhix". Such a word now shows and
 * ends as its keys; an English word did end so ("marker"), but showed "maker" while typed, and
 * BackSpace in "answers" gave "anwer". */
TEST_CASE("A key that takes back one typed far before it leaves a word that is none as typed", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"hixhix", "hixhix"},       {"mixmix", "mixmix"},     {"Hixhix", "Hixhix"},
        {"hixhixhix", "hixhixhix"}, {"usiness", "usiness"},   {"tesms", "tesms"},
        {"business", "business"},   {"answers", "answers"},   {"marker", "marker"},
        // A key typed again right after itself is how Telex types its letter, as before.
        {"ass", "as"},              {"hixx", "hix"},          {"mixx", "mix"},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        CHECK(shown_after(s, c.keys) == c.want);
        CHECK(std::string(xk_process_key(s, 0x20, 0).commit) == std::string(c.want) + " ");
        xk_state_free(s);
    }
    // BackSpace takes the last key shown.
    const Case backspaced[] = {{"hixhix<", "hixhi"}, {"answers<", "answer"}, {"mixmix<<", "mixm"}};
    for (const auto& c : backspaced) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        CHECK(shown_after(s, c.keys) == c.want);
        CHECK(std::string(xk_process_key(s, 0x20, 0).commit) == std::string(c.want) + " ");
        xk_state_free(s);
    }
    // With auto-restore off the word is what Telex made of it, as before.
    XKState* s = make_telex();
    xk_state_set_option(s, XK_OPT_AUTO_RESTORE, 0);
    CHECK(process_string(s, "hixhix") == "hihix ");
    xk_state_free(s);
}

/* "hix" is chat (a sob), and Laban Key keeps it; its keys make "hĩ", which no Vietnamese word
 * uses on its own. It shows "hĩ" while typed, as "meet" shows "mêt", and ends "hix". */
TEST_CASE("Chat whose keys make a syllable ends as typed: hix", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"hix", "hix "},  {"Hix", "Hix "},  {"HIX", "HIX "},  {"hix,", "hix,"},
        // Real words with the same keys and others stay Vietnamese.
        {"mix", "mĩ "},   {"kix", "kĩ "},   {"hixnh", "hĩnh "}, {"nghix", "nghĩ "},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        std::string doc;
        for (const char* p = c.keys; *p; ++p) doc += xk_process_key(s, static_cast<uint32_t>(*p), 0).commit;
        if (c.want[std::strlen(c.want) - 1] == ' ') doc += xk_process_key(s, 0x20, 0).commit;
        CHECK(doc == c.want);
        xk_state_free(s);
    }
    XKState* s = make_telex();
    CHECK(shown_after(s, "hix") == "hĩ");
    xk_state_free(s);
    // Without auto-restore, and in VNI, "hĩ" is what the keys make.
    s = make_telex();
    xk_state_set_option(s, XK_OPT_AUTO_RESTORE, 0);
    CHECK(process_string(s, "hix") == "hĩ ");
    xk_state_free(s);
    s = xk_state_new(XK_MODE_VNI);
    CHECK(process_string(s, "hi4") == "hĩ ");
    xk_state_free(s);
}

/* A wrong letter in a Vietnamese word. The word used to go back to its keys at once ("đợ" and a y
 * was "ddowjy"), and after BackSpace it was letters for good ("ddowj", "ddowjt"), so the whole word
 * had to be deleted and typed again. Laban Key and UniKey keep the marks, with the wrong letter
 * after them: BackSpace and the right letter are enough. */
TEST_CASE("A wrong letter leaves the word its marks", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"ddowjy", "đợy"},     {"ddowjy<", "đợ"},      {"ddowjy<t", "đợt"},
        {"Ddowjy<t", "Đợt"},   {"DDOWJY", "ĐỢY"},      {"vieejy<t", "việt"},
        {"vieejtf", "việtf"},  {"vieejtf<", "việt"},   {"dduowcjh<", "được"},
        {"hojmk<<c", "học"},   {"nguwowfk<i", "người"}, {"toansk", "toánk"},
        // Letters after the syllable never move its tone.
        {"ddowjya", "đợya"},   {"hoafkoa", "hòakoa"},
        // A slip that spelled an English word: the next key goes through all the keys again.
        {"took", "took"},      {"took<", "too"},       {"took<if", "tồi"},
        // A key that took back one far before it, taken out.
        {"khoongfo", "khoongfo"}, {"khoongfo<", "khồng"},
        // Stretched, then one letter fewer.
        {"naofoooo<", "nàoooo"},
        // English still shows as typed, also while it is edited.
        {"text", "text"},      {"text<", "tex"},       {"text<t", "text"},
        {"vercel", "vercel"},  {"password", "password"}, {"costt", "costt"},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
        INFO("typing " << c.keys);
        CHECK(shown_after(s, c.keys) == c.want);
        xk_state_free(s);
    }
    // What is shown stays when the word ends; a word like English is its keys.
    const Case ended[] = {{"ddowjy", "đợy "}, {"vieejtf", "việtf "}, {"text", "text "}, {"text<", "tex "},
                          {"haruto", "haruto "}, {"user", "user "}};
    for (const auto& c : ended) {
        XKState* s = make_telex();
        xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
        INFO("typing " << c.keys);
        shown_after(s, c.keys);
        CHECK(std::string(xk_process_key(s, 0x20, 0).commit) == c.want);
        xk_state_free(s);
    }
    // VNI's keys are digits, and a wrong letter the same slip.
    XKState* s = xk_state_new(XK_MODE_VNI);
    CHECK(shown_after(s, "d9o75y") == "đợy");
    xk_state_free(s);
    s = xk_state_new(XK_MODE_VNI);
    CHECK(shown_after(s, "d9o75y<t") == "đợt");
    xk_state_free(s);
}

/* Any word already written opens again as it stands, so it can be changed in place: "of" and
 * "test" used to stay closed, since their keys make "ò" and "tét". */
TEST_CASE("A written word opens again as it stands", "[telex]") {
    struct Case { const char* word; const char* keys; const char* want; };
    const Case cases[] = {
        {"việt", "", "việt"},    {"việt", "s", "viết"},  {"Việt", "<n", "Viện"}, {"đợy", "<t", "đợt"},
        {"được", "<", "đượ"},    {"THUỞ", "", "THUỞ"},   {"nàoooo", "<", "nàooo"}, {"khong", "", "khong"},
        {"khoong", "", "khoong"},
        {"test", "", "test"},    {"test", "s", "tests"}, {"test", "<", "tes"},   {"of", "f", "off"},
        {"was", "h", "wash"},    {"test", "<<<ois", "tói"}, {"coffee", "<", "coffe"},
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
        INFO(c.word << " and " << c.keys);
        REQUIRE(xk_state_open_word(s, c.word) == 1);
        char* shown = xk_state_get_preedit(s);
        CHECK(std::string(shown) == c.word);
        std::free(shown);
        if (*c.keys) CHECK(shown_after(s, c.keys) == c.want);
        xk_state_free(s);
    }
    XKState* s = make_telex();
    for (const char* no : {"", "don't", "2nd", "a b", "かな", "straße"}) {
        INFO(no);
        CHECK(xk_state_open_word(s, no) == 0);
        CHECK(shown_after(s, "a") == "a");
        xk_state_reset(s);
    }
    xk_state_free(s);
}

/* Words every chat has, though the 2020 English lists don't: "wifi" ended "wìi",
 * "messenger" "mesenger", "buffet" "bufet". A well-formed syllable no dictionary has is still
 * Vietnamese, though its keys are an English word outside the lists. */
TEST_CASE("Modern loanwords end as typed", "[telex]") {
    for (const char* w : {"wifi", "messenger", "buffet", "matcha", "Wifi", "canva", "ex", "otp"}) {
        XKState* s = make_telex();
        xk_state_set_option(s, XK_OPT_W_SHORTCUT, 0);
        INFO("typing " << w);
        CHECK(process_string(s, w) == std::string(w) + " ");
        xk_state_free(s);
    }
    struct Case { const char* keys; const char* want; };
    const Case vietnamese[] = {{"moms", "móm "}, {"cops", "cóp "}, {"gif", "gì "}, {"teen", "tên "}, {"nerf", "nè "}};
    for (const auto& c : vietnamese) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        CHECK(process_string(s, c.keys) == c.want);
        xk_state_free(s);
    }
}

/* UniKey and Laban Key take a dd after another consonant as đ, though no syllable starts so: "sđt"
 * is in every chat, and came out "sddt". */
TEST_CASE("dd after a consonant is an abbreviation's đ", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {
        {"sddt", "sđt "}, {"gdd", "gđ "}, {"hdd", "hđ "}, {"vdd", "vđ "}, {"qdd", "qđ "}, {"SDDT", "SĐT "},
        {"ddc", "đc "}, {"ddt", "đt "}, {"dddt", "ddt "},
        {"sddd", "sdd "},  // typed again, the bar comes off, as everywhere
        {"add", "add "}, {"odd", "odd "}, {"buddy", "buddy "}, {"middle", "middle "}, {"ddd", "dd "},
        {"findd", "findd "},  // after a vowel it is English, or a slip in it
    };
    for (const auto& c : cases) {
        XKState* s = make_telex();
        INFO("typing " << c.keys);
        CHECK(process_string(s, c.keys) == c.want);
        xk_state_free(s);
    }
}

/* The tone's keys stayed after z took it off, and came out as letters once their vowel was
 * deleted: "tòi" z, Backspace twice, was "tfz". */
TEST_CASE("Backspace after z leaves no keys behind", "[telex]") {
    struct Case { const char* keys; const char* want; };
    const Case cases[] = {{"asz<", ""}, {"tofiz<<", "t"}, {"vieejtz<<<", "v"}, {"ddowjz<", "đ"}, {"vieejtz<t", "viêt"},
                          /* a tone key typed again is a letter, and stays one */
                          {"asst<", "as"}, {"ass<", "a"}};
    for (const auto& c : cases) {
        XKState* s = make_telex();
        std::string shown;
        for (const char* p = c.keys; *p; ++p)
            shown = xk_process_key(s, *p == '<' ? 0xFF08u : static_cast<uint32_t>(*p), 0).preedit;
        INFO("typing " << c.keys);
        CHECK(shown == c.want);
        xk_state_free(s);
    }
}
