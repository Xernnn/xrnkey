#ifndef XRNKEY_INTERNAL_H
#define XRNKEY_INTERNAL_H

#include "xrnkey.h"
#include <string>
#include <string_view>
#include <vector>
#include <cstdint>
#include <cstring>
#include <memory>

namespace xrnkey {

/* Unicode combining marks */
constexpr char COMB_SAC[]   = "\xCC\x81";  /* U+0301 */
constexpr char COMB_HUYEN[] = "\xCC\x80";  /* U+0300 */
constexpr char COMB_HOI[]   = "\xCC\x89";  /* U+0309 */
constexpr char COMB_NGA[]   = "\xCC\x83";  /* U+0303 */
constexpr char COMB_NANG[]  = "\xCC\xA3";  /* U+0323 */

/* Marks a letter can carry (the tone is separate and belongs to the word). */
enum Mark : uint8_t {
    MARK_NONE = 0,
    MARK_HAT,    /* â ê ô */
    MARK_BREVE,  /* ă */
    MARK_HORN,   /* ơ ư */
    MARK_BAR,    /* đ */
};

/* One letter of the word being typed. */
struct Letter {
    char base;      /* the key's letter, lowercased ('a'..'z', or a VNI digit) */
    bool upper;     /* case of the key that typed it */
    uint8_t mark;   /* Mark */
    int key;        /* index into Word::keys of the key that typed it */
    int mark_key;   /* index of the key that set `mark`, -1 if none */
    bool soft;      /* horn put on the u of "uo" by one w: shown or not by
                       the spelling rule in word_letters() */
};

/* What a keystroke did to the word. */
enum KeyKind : uint8_t {
    K_LETTER,  /* added a letter */
    K_MARK,    /* put a mark on letters already typed */
    K_TONE,    /* set the word's tone */
};

struct KeyRec {
    uint8_t kind = K_LETTER;
    /* K_MARK: the letters it marked, by the index of the key that typed them. */
    int target = -1;
    int target2 = -1;
    /* Typing a key twice undoes it: the second key is then a letter that
     * `undoes` the first, and the first is `undone`. */
    int undoes = -1;
    bool undone = false;
};

/* The word in progress. `keys` is the source of truth: everything else is
 * recomputed from it by word_replay() after every change, so the word can
 * always be shown exactly as typed again. */
struct Word {
    std::string keys;             /* raw keystrokes, as typed */
    std::vector<KeyRec> recs;     /* what each key did */
    std::vector<Letter> letters;  /* the composition */
    int tone = XK_TONE_NONE;
    int tone_key = -1;            /* the key that set `tone` */
    uint64_t locked = 0;          /* keys (bit per a..z, 0..9) undone this word:
                                     later presses of them are just letters */
    /* Every key is just its letter: a word with a digit in it, one too long to be a syllable, or
     * one shown as typed that BackSpace edited, so "text" gives "tex", not "tẽ". */
    bool literal = false;
    /* `literal` only until the next key (BackSpace set it). */
    bool until_key = false;
    /* The mode the keys were last replayed in (XK_MODE_*). */
    int mode = XK_MODE_TELEX;

    bool empty() const { return keys.empty(); }
    void clear() {
        keys.clear(); recs.clear(); letters.clear();
        tone = XK_TONE_NONE; tone_key = -1; locked = 0; literal = until_key = false;
    }
};

struct Lm;
struct Models;

struct Options {
    bool auto_restore = true;
    bool modern_style = false;
    bool free_marking = true;
    bool w_shortcut = true;
    bool learn = false;
};

/* Which language a finished word is in, as far as choosing the next one
 * goes. Numbers and pauses have none. */
enum Lang : uint8_t { LANG_NONE = 0, LANG_VI, LANG_EN };

/* The words before the next one, as model tokens (bilingual_switch.cpp), so the
 * choice between a word's English and Vietnamese readings can use them. */
struct Context {
    std::vector<std::string> tokens;  /* oldest first, at most kKeep */
    std::vector<uint8_t> langs;       /* Lang of each token */
    bool start = true;                /* tokens follow the start of a sentence */
    static constexpr size_t kKeep = 3;
    /* The tokens' ids in each model (<s> first when `start`), looked up once
     * and kept until the context changes (score.cpp): scoring every
     * candidate used to look them up again, string by string. */
    mutable const void* id_model[2] = {nullptr, nullptr};
    mutable std::vector<uint32_t> id_cache[2];
    void forget_ids() const { id_model[0] = id_model[1] = nullptr; }
    void clear() { tokens.clear(); langs.clear(); start = true; forget_ids(); }
    void push(std::string token, uint8_t lang) {
        tokens.push_back(std::move(token));
        langs.push_back(lang);
        if (tokens.size() > kKeep) {
            tokens.erase(tokens.begin());
            langs.erase(langs.begin());
            start = false;
        }
        forget_ids();
    }
};

struct XKStateImpl {
    int mode;
    Word word;
    std::string committed;  /* instant mode: what is in the document for this word */
    bool enabled;
    bool instant_commit;
    Options opt;
    /* Language models for the English/Vietnamese choice; not owned. */
    const Models* models = nullptr;
    Context ctx;

    XKStateImpl(int m) : mode(m), enabled(true), instant_commit(false) {}
};

/* word.cpp */
/* Recompute letters and tone from w.keys. */
void word_replay(Word& w, int mode, const Options& o);
/* Key `i` on top of the keys before it, in w.mode: what word_replay does for each. It reads no key
 * after `i`, so words that start alike can share the start's composition (typos.cpp). */
void word_apply_key(Word& w, int i, const Options& o);
/* Letters as Vietnamese spells them: lowercase, marks applied, no tone. */
std::u32string word_letters(const Word& w);
/* The word as Vietnamese text (marks, tone, case). */
std::string word_render(const Word& w, const Options& o);
/* The keys exactly as typed. */
std::string word_raw(const Word& w);
/* The keys as typed, less those a repeated key undid ("ass" -> "as"). */
std::string word_raw_effective(const Word& w);
/* Bit for `locked`: a..z, then 0..9. */
uint64_t key_bit(char lc);
/* Undo the effect of key `undone` by key `i`, which becomes a letter. */
void word_undo(Word& w, int i, int undone);
/* What to show while the word is still being typed. `m`, when given, knows more English than the
 * list of common words (names: "samsung"). */
std::string word_display(const Word& w, const Options& o, const Models* m = nullptr);
/* What to commit when the word ends (auto-restore decided here). */
/* `s`, when given and holding both language models, decides between the
 * readings of keys that are both an attested syllable and an English word
 * (bilingual_switch.cpp); without it the syllable always wins. */
std::string word_final(const Word& w, const Options& o, const XKStateImpl* s = nullptr);
/* BackSpace: delete the last character shown and recompose from the keys
 * that remain. */
void word_backspace(Word& w, int mode, const Options& o, const Models* m = nullptr);
/* Make `text`, a word already written, the word in progress, so that it renders as it stands:
 * see xk_state_open_word. */
bool word_open(Word& w, const std::string& text, int mode, const Options& o);
/* The composition can still become a Vietnamese syllable. Key handlers make
 * a change, ask this, and put the word back if not. */
bool word_prefix_ok(const Word& w);
/* A word stretched for feeling ("nàoooo", "vãiiii", "khôngggg"): keys that make a syllable with
 * its marks, then that syllable's last letter typed again and again. Sets *out (when given) to
 * the syllable as Telex makes it with the letters after it as typed; false when it isn't one. */
bool word_stretched(const Word& w, const Options& o, std::string* out);
void word_add_letter(Word& w, int key_index);

/* telex.cpp / vni.cpp: apply key `i` of w.keys to the composition so far. */
void telex_apply_key(Word& w, int i, const Options& o);
void vni_apply_key(Word& w, int i, const Options& o);
/* The word is consonants and a d at the end, which takes its bar as an abbreviation's: "sđt". */
bool abbreviated_d(const Word& w);

/* tone_placement.cpp */
std::string apply_tone_to_syllable(const std::string& base, int tone);
int find_tone_vowel_index(const std::string& syllable, bool modern = false);
bool is_vietnamese_vowel_glyph(const std::string& s, size_t pos, int* out_len);
std::string nfc_compose(const std::string& nfd);
/* `vowel` (lowercase, marked or not) carrying `tone`. */
char32_t vn_toned(char32_t vowel, int tone);
char32_t vn_upper(char32_t c);
std::string nfd_decompose_char(uint32_t cp);
int utf8_decode(const char* s, uint32_t* cp, int* len);
int utf8_encode(uint32_t cp, char* out);
/* `s` is well-formed UTF-8 with no control characters: what a line of the user's files must be. */
bool clean_utf8(std::string_view s);

/* Diff old_str (previously committed) against new_str (current display) by
 * codepoint and fill r->delete_before / r->commit with the minimal
 * delete-then-insert to bring committed text in sync. Does not touch
 * r->preedit. */
void diff_commit(const std::string& old_str, const std::string& new_str, XKResult* r);

/* syllable_validator.cpp
 * `letters` is a syllable as Vietnamese spells it, lowercase, with its marks
 * (â ă ê ô ơ ư đ) and without the tone. */
bool syllable_valid(const std::u32string& letters, int tone);
/* True while more keys could still turn `letters` into a valid syllable:
 * more letters after it, marks on the letters it has, a different tone. */
bool syllable_prefix_ok(const std::u32string& letters, int tone);
/* The same with the spellings chat uses too ("zậy", "đơu"): what typing takes. */
bool chat_syllable_valid(const std::u32string& letters, int tone);
bool chat_syllable_prefix_ok(const std::u32string& letters, int tone);
/* Builds the tables of syllables that the four above read, once (xk_warm_up). */
void syllable_warm_up();
/* Split any UTF-8 syllable ("Hoà", "hòa", "thuở") into lowercase letters and
 * its tone. False if it is not made of Vietnamese letters. */
bool syllable_split(const std::string& utf8, std::u32string* letters, int* tone);
bool is_valid_vn_syllable(const std::string& word);
std::string utf8_of(const std::u32string& s);

/* lexicon.cpp */
/* A word chat uses and no dictionary has (data/slang-vi.txt, data/slang-en.txt). */
struct Slang {
    bool vi = false;             /* Vietnamese ("ngta", "zậy"), else English ("rizz") */
    bool coarse = false;         /* kept as typed, never offered */
    bool over_syllable = false;  /* kept over the syllable its keys make ("hix", "hĩ") */
    std::string means;           /* what the models read it as ("người ta"), or "" */
};
/* `word` (any case, its tone wherever it sits) in those lists, or nullptr. */
const Slang* slang_find(const std::string& word);
const Slang* slang_find(const std::u32string& letters, int tone);
/* The same for a model token (context_token), without taking it apart: the fixer asks this of
 * thousands of candidates per Space. */
const Slang* slang_token(std::string_view token);
/* One of theirs with marks starts with these letters, tones aside ("trmu": "trmúa"). */
bool slang_starts(const std::u32string& letters);
/* Their words to offer whose letters, marks aside, go on from `prefix`, added to `out`. */
void slang_completions(const std::string& prefix, std::vector<std::string>& out);

/* `word` (ASCII, any case) is in the list of common English words, or English chat's. */
bool lexicon_is_english(const std::string& word);
/* The same, or Vietnamese chat's ("ngta"): letters that are a word as they stand. */
bool lexicon_is_plain(const std::string& word);
/* How much more the letters typed (a-z) look like English than like the keys of a Vietnamese
 * syllable (log10, by their trigrams): "vercel" is 5, "ddowjy" -10; 0 when they aren't all
 * letters. */
double english_likeness(const std::string& typed);
/* Builds every table of words, letters and syllables, once (xk_warm_up). */
void lexicon_warm_up();
/* A common English word starts with these letters ("passw"), or is them. */
bool starts_english(const std::string& typed);
/* Keys that are no Vietnamese syllable are English, or on their way to it: the start of a common
 * word ("tex") or of one the English model knows well ("samsu"), or letters that look it. Else
 * they are a syllable with a slip in it ("ddowjy" for "ddowjt"). `m` may be null. */
bool looks_english(const std::string& typed, const Models* m);
/* The syllable is in the list of attested Vietnamese syllables. */
bool lexicon_is_attested(const std::u32string& letters, int tone);
/* The ASCII shape of a syllable ("được" -> "duoc"), or "" if `word` is not
 * one: how accent restoration indexes syllables (restore.cpp). */
std::string syllable_shape(const std::string& word);
/* Any word's letters without their marks ("trmúa" -> "trmua"), or "" if some are not Vietnamese. */
std::string letters_shape(const std::string& word);
/* Every attested syllable, as the list writes it (NFC, the engine's tone
 * placement). */
const std::vector<std::string>& lexicon_attested_words();

/* bilingual_switch.cpp */
/* `text` as a model token: a syllable lowercase with the engine's tone
 * placement, a-z words and other words with marks ("trmúa") lowercase,
 * digits "<num>", , ; : "<p>", else "<unk>". */
std::string context_token(const std::string& text);
/* The owner has typed this token twice or more (learn.cpp). */
bool context_is_own(const XKStateImpl& s, const std::string& token);
/* The keys spell both `slang`, Vietnamese as chat writes it, and the English `en` ("wá", "was"):
 * the words before make the first the likelier one. */
bool context_prefers_slang(const XKStateImpl& s, const std::string& slang, const std::string& en);
/* With learning on and personal words in the models, learn a finished
 * word as following the context's last one. */
void context_learn_word(XKStateImpl& s, const std::string& text);
/* Remember a finished word, or a number or pause, as context. */
void context_note_word(XKStateImpl& s, const std::string& text);
void context_note_char(XKStateImpl& s, char c);
/* Both models are there to choose with. */
bool bilingual_ready(const XKStateImpl& s);
/* The English reading `en` is likelier than the Vietnamese `vi` here. */
bool bilingual_prefers_english(const XKStateImpl& s, const std::string& vi, const std::string& en);
/* The keys `typed` are a word the English model knows, though not one of the common list ("woes"),
 * and likelier here than what they show (`shown`, "wóe"); false without both models. */
bool context_knows_english(const XKStateImpl& s, const std::string& shown, const std::string& typed);
/* The syllable `syllable` is far likelier here than chat typed as `typed` ("hậu hĩ", not "hậu
 * hix"); false without the Vietnamese model. */
bool context_prefers_syllable(const XKStateImpl& s, const std::string& syllable, const std::string& typed);

/* restore.cpp */
/* `w` (lowercase ASCII) is chat meant as typed ("oke", "hehe", "hahaha"): never corrected. */
bool keep_as_typed(const std::string& w);
/* One of them that is a laugh ("hahaha"). */
bool is_laugh(const std::string& w);

/* plain.cpp */
/* The fix of an English typo common enough that models have it ("teh" -> "the"), or nullptr. */
const char* known_english_typo(const std::string& w);

/* typos.cpp */
/* How much likelier the word in progress, letters with marks that are no syllable, is to be a
 * syllable with a slip or two in it ("đợy": "đợt") than to be meant as typed (log10, its taps
 * taken in the middle of their keys); -99 when no syllable is that near ("hảuto", "Haruto"). */
double slip_margin(const XKStateImpl& s);

/* Utility */
bool is_vowel_char(char c);
bool has_vietnamese_vowel_pattern(const std::string& s);
uint32_t keysym_to_char(uint32_t keysym);

} /* namespace xrnkey */

#endif /* XRNKEY_INTERNAL_H */
