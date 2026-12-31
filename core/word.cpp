#include "xrnkey_internal.h"
#include <algorithm>
#include <cctype>
#include <vector>

namespace xrnkey {

/* The word in progress is kept as the raw keystrokes. Every change replays
 * them from the start, so the composition is a pure function of the keys and
 * the keys themselves are always there to fall back to: that is what lets a
 * word that turns out not to be Vietnamese ("password", "user") come back
 * exactly as typed, instead of the half-transformed "pẳod" / "ủe". */

static char32_t glyph(char base, uint8_t mark) {
    switch (mark) {
        case MARK_HAT:
            if (base == 'a') return U'â';
            if (base == 'e') return U'ê';
            if (base == 'o') return U'ô';
            break;
        case MARK_BREVE:
            if (base == 'a') return U'ă';
            break;
        case MARK_HORN:
            if (base == 'o') return U'ơ';
            if (base == 'u') return U'ư';
            break;
        case MARK_BAR:
            if (base == 'd') return U'đ';
            break;
        default:
            break;
    }
    return static_cast<char32_t>(static_cast<unsigned char>(base));
}

void word_replay(Word& w, int mode, const Options& o) {
    w.mode = mode;
    w.letters.clear();
    w.tone = XK_TONE_NONE;
    w.tone_key = -1;
    w.locked = 0;
    w.recs.assign(w.keys.size(), KeyRec{});
    for (int i = 0; i < static_cast<int>(w.keys.size()); ++i) word_apply_key(w, i, o);
}

void word_apply_key(Word& w, int i, const Options& o) {
    if (w.literal || w.mode == XK_MODE_PLAIN) word_add_letter(w, i);
    else if (w.mode == XK_MODE_VNI) vni_apply_key(w, i, o);
    else telex_apply_key(w, i, o);
}

void word_add_letter(Word& w, int key_index) {
    char c = w.keys[static_cast<size_t>(key_index)];
    Letter l;
    l.base = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    l.upper = std::isupper(static_cast<unsigned char>(c)) != 0;
    l.mark = MARK_NONE;
    l.key = key_index;
    l.mark_key = -1;
    l.soft = false;
    w.letters.push_back(l);
    w.recs[static_cast<size_t>(key_index)].kind = K_LETTER;
}

/* "uo" horned by one w is written uơ, not ươ, when the syllable ends right
 * there after h, kh or th: huơ, khuơ, thuở. Everywhere else it is ươ
 * (hương, thương, người, and "ươ" with no onset). */
static bool soft_horn_hidden(const Word& w, size_t i) {
    const std::vector<Letter>& L = w.letters;
    if (i + 2 != L.size() || L[i + 1].base != 'o' || L[i + 1].mark != MARK_HORN) return false;
    std::string onset;
    for (size_t k = 0; k < i; ++k) onset += L[k].base;
    return onset == "h" || onset == "kh" || onset == "th";
}

std::u32string word_letters(const Word& w) {
    std::u32string out;
    out.reserve(w.letters.size());
    for (size_t i = 0; i < w.letters.size(); ++i) {
        const Letter& l = w.letters[i];
        bool plain = l.soft && soft_horn_hidden(w, i);
        out.push_back(glyph(l.base, plain ? uint8_t{MARK_NONE} : l.mark));
    }
    return out;
}

/* What typing takes, chat's spellings too: "zaa" becomes "zâ", "ddowu" stays
 * "đơu" (they used to fall back to their keys, as English words do). */
bool word_prefix_ok(const Word& w) {
    const std::u32string letters = word_letters(w);
    /* And chat's own words that are no syllable ("trmúa", "bmẹ"): they take their marks too. */
    return chat_syllable_prefix_ok(letters, w.tone) || slang_starts(letters);
}

/* Index into w.letters of the vowel that carries the tone, or -1. In a word with letters no
 * syllable takes ("đợy", a slip for "đợt"), the syllable before them keeps its tone where it was:
 * the letters after it never move it. */
static int tone_letter(const Word& w, bool modern) {
    if (w.tone == XK_TONE_NONE) return -1;
    const std::u32string all = word_letters(w);
    std::u32string letters = all;
    while (letters.size() > 1 && !chat_syllable_prefix_ok(letters, w.tone)) letters.pop_back();
    /* A word of chat's that is no syllable ("vuýp"), or whose vowel comes after letters no syllable
     * starts with ("trmúa", "ngkhác"), takes its tone as a whole. */
    if (slang_starts(all) || find_tone_vowel_index(utf8_of(letters), modern) < 0) letters = all;
    int off = find_tone_vowel_index(utf8_of(letters), modern);
    char buf[8];
    int at = 0;
    for (size_t i = 0; i < letters.size(); ++i) {
        if (at == off) return static_cast<int>(i);
        at += utf8_encode(static_cast<uint32_t>(letters[i]), buf);
    }
    return -1;
}

/* Each letter takes the case of the key that typed it, whatever later keys
 * marked or toned it: "As" is Á, "AAn" Ân, "HOAF" HÒA, "Owr" Ở. The old
 * renderer took toned and marked vowels from lowercase-only tables (and
 * lowercased doubled vowels), giving "á", "ân", "HòA", "Ơr". */
std::string word_render(const Word& w, const Options& o) {
    std::u32string lower = word_letters(w);
    const int carrier = tone_letter(w, o.modern_style);
    std::string s;
    char buf[8];
    for (size_t i = 0; i < lower.size(); ++i) {
        char32_t g = lower[i];
        if (static_cast<int>(i) == carrier) g = vn_toned(g, w.tone);
        if (w.letters[i].upper) g = vn_upper(g);
        int n = utf8_encode(static_cast<uint32_t>(g), buf);
        s.append(buf, static_cast<size_t>(n));
    }
    return s;
}

std::string word_raw(const Word& w) {
    return w.keys;
}

std::string word_raw_effective(const Word& w) {
    std::string out;
    for (size_t k = 0; k < w.keys.size(); ++k)
        if (!w.recs[k].undone) out += w.keys[k];
    return out;
}

uint64_t key_bit(char lc) {
    if (lc >= 'a' && lc <= 'z') return uint64_t{1} << (lc - 'a');
    if (lc >= '0' && lc <= '9') return uint64_t{1} << (26 + (lc - '0'));
    return 0;
}

/* Bamboo's rule: pressing an effect key again takes the effect back and
 * types the key as a letter (aaa -> aa, ass -> as, dd d -> dd), and for the
 * rest of the word that key is only a letter (aaaa -> aaa). */
void word_undo(Word& w, int i, int undone) {
    const char lc = static_cast<char>(std::tolower(static_cast<unsigned char>(w.keys[static_cast<size_t>(i)])));
    if (undone >= 0) w.recs[static_cast<size_t>(undone)].undone = true;
    word_add_letter(w, i);
    w.recs[static_cast<size_t>(i)].undoes = undone;
    w.locked |= key_bit(lc);
}

/* A key took back the effect of one typed earlier, though not the one just before it: the
 * second x of "hixhix" takes back the first x's tone. The keys less the one taken back
 * ("hihix") are then neither what was typed nor Vietnamese; a key typed again right after
 * itself ("ass" is "as") is how Telex types the letter, and stays that. */
static bool undid_from_afar(const Word& w) {
    for (size_t k = 0; k < w.keys.size(); ++k)
        if (w.recs[k].undoes >= 0 && w.recs[k].undoes != static_cast<int>(k) - 1) return true;
    return false;
}

/* The keys are chat meant as typed though they make a syllable ("hix", "hĩ"). */
static bool chat_as_typed(const Word& w) {
    const Slang* slang = slang_find(word_raw(w));
    return slang && slang->over_syllable;
}

/* Marks other than đ, or a tone: what makes text recognisably Vietnamese.
 * đ alone does not count -- "đc", "đt", "đk" are everyday abbreviations and
 * must stay as typed even though they are not syllables. */
static bool has_vn_marks(const Word& w) {
    if (w.tone != XK_TONE_NONE) return true;
    for (const Letter& l : w.letters)
        if (l.mark != MARK_NONE && l.mark != MARK_BAR) return true;
    return false;
}

/* Laban Key keeps a word stretched for feeling as the syllable it was, with its tone, and the
 * letters after it as they were typed, Space too: "nào" and six more o's is "nàooooooo", "vãi"
 * and i's "vãiiiiii", "không" and g's "khôngggg". These showed their keys instead
 * ("naofoooooo"); with the word reopened by BackSpace, the tone key in the middle of them
 * ("nafoooo"); and without auto-restore, the tone over the o's. The syllable is the keys up to
 * the run of the same letter at the end, or into it ("khoong" of "khoongggg", "owi" of
 * "owiiii"), when they spell a syllable with marks that ends in that letter. The run's keys
 * still went through Telex: "quá" and an "a" is "quấ" while that can still be a syllable, and a
 * second "a" takes the mark back, so "quá" and five a's is "quáaaaa", as in Laban Key. */
bool word_stretched(const Word& w, const Options& o, std::string* out) {
    if (w.literal || w.mode == XK_MODE_PLAIN || !has_vn_marks(w)) return false;
    /* Keys that spell an English word are that word ("thesee" is "these", a key taken back). */
    if (lexicon_is_english(word_raw(w)) || lexicon_is_english(word_raw_effective(w))) return false;
    const std::string& k = w.keys;
    const size_t n = k.size();
    auto lower = [](char ch) { return static_cast<char>(std::tolower(static_cast<unsigned char>(ch))); };
    if (n < 2) return false;
    const char c = lower(k[n - 1]);
    if (c < 'a' || c > 'z') return false;
    size_t run = n;
    while (run > 0 && lower(k[run - 1]) == c) --run;
    for (size_t end = std::max<size_t>(run, 1); end < n; ++end) {
        /* The syllable's marks must survive the run: "too" is "tô", but more o's take its hat
         * back ("tooooo" is "toooo"), as "ddeee" takes the ê of "đê". */
        bool taken_back = false;
        for (size_t i = 0; i < end; ++i) taken_back = taken_back || w.recs[i].undone;
        if (taken_back) continue;
        Word p;
        p.keys = k.substr(0, end);
        word_replay(p, w.mode, o);
        if (p.letters.empty() || p.letters.back().base != c || !has_vn_marks(p)) continue;
        const std::u32string letters = word_letters(p);
        if (!syllable_valid(letters, p.tone) && !chat_syllable_valid(letters, p.tone)) continue;
        /* Keys that are an English word are a slip in it: "costt" is "cost", not "cót" stretched. */
        if (lexicon_is_english(word_raw(p)) || lexicon_is_english(word_raw_effective(p))) continue;
        const std::string syllable = word_render(p, o);
        if (out) {
            /* A key of the run that a later one took back is gone, as in Telex. */
            *out = syllable;
            for (size_t i = end; i < n; ++i)
                if (!w.recs[i].undone) *out += k[i];
        }
        return true;
    }
    return false;
}

/* A key typed twice is one letter in Telex ("ass" is "as"), but keys only English goes on from
 * are that word: "passw" is on its way to "password", and used to show "pasw" until Space. */
static bool doubled_in_english(const Word& w) {
    const std::string raw = word_raw(w), eff = word_raw_effective(w);
    return raw != eff && !has_vn_marks(w) && starts_english(raw) && !starts_english(eff);
}

/* Letters with marks that no more keys can make a syllable. Keys that are English, or on their
 * way to it, are shown as typed ("text", not "tẽt"); anything else is a syllable with a slip in
 * it, and keeps its marks with the wrong letter after them, as Laban Key and UniKey have it:
 * "ddowjy" is "đợy", and BackSpace and a "t" make it "đợt". It used to go back to its keys,
 * "ddowjy", and had to be typed again from the start. */
constexpr double kVietnamese = -4.0;  /* english_likeness of keys that can only be Telex */
static bool broken_keeps_marks(const Word& w, const Models* m) {
    const std::string raw = word_raw(w);
    /* An English word with its last key typed again ("costt"). */
    const size_t end = raw.find_last_not_of(raw.empty() ? '\0' : raw.back());
    if (end != std::string::npos && end + 2 < raw.size() + 1 && lexicon_is_english(raw.substr(0, end + 2))) return false;
    return !looks_english(word_raw_effective(w), m) && !looks_english(raw, m);
}

/* When Space ends such a word, it stays as shown if its keys are like nothing but Vietnamese
 * ("ddowjy") or a syllable is a slip away; else it is a name or a foreign word the lists lack, and
 * goes back to its keys ("haruto", shown "hảuto"), as UniKey and Laban Key do with every word that
 * isn't Vietnamese. Measured on made-up slips in chat and on names: 93 % of the slips stay, 92 %
 * of the names come back. */
static bool ends_with_marks(const Word& w, const XKStateImpl* s) {
    constexpr double kSlip = 0.5;
    if (s && context_is_own(*s, context_token(word_render(w, s->opt)))) return true;
    if (!broken_keeps_marks(w, s ? s->models : nullptr)) return false;
    return english_likeness(word_raw(w)) < kVietnamese || (s && slip_margin(*s) > kSlip);
}

std::string word_display(const Word& w, const Options& o, const Models* m) {
    if (w.literal) return word_raw(w);
    std::string v = word_render(w, o);
    /* A key took back one far before it, and no more keys can make this Vietnamese: show what
     * the word ends as (word_final), "hixhix" and not "hihix". */
    if (o.auto_restore && !word_prefix_ok(w) && undid_from_afar(w)) return word_final(w, o);
    if (o.auto_restore && doubled_in_english(w)) return word_raw(w);
    if (!has_vn_marks(w) || word_prefix_ok(w)) return v;
    std::string stretched;
    if (word_stretched(w, o, &stretched)) return stretched;
    if (!o.auto_restore) return v;
    return broken_keeps_marks(w, m) ? v : word_raw_effective(w);
}

std::string word_final(const Word& w, const Options& o, const XKStateImpl* s) {
    if (w.literal) return word_raw(w);
    std::string v = word_render(w, o);
    if (!o.auto_restore) {
        std::string stretched;
        return word_stretched(w, o, &stretched) ? stretched : v;
    }
    /* Two readings of the keys as plain text: with keys a repeat undid left
     * out ("ass" -> "as", "pass" -> "pas"), and exactly as typed ("pass").
     * When both are English, the keys as typed win -- a repeated key in
     * the middle of a word ("losses", "basses") or one far from the key it
     * undid ("marker", "casts", "doses") is the English spelling, and the
     * shorter reading used to turn them into "loses", "maker", "cats" --
     * unless the word ends with a key typed again right after itself to
     * take its effect back: that is how Telex types "as" ("ass") and "of"
     * ("off"). */
    std::string eff = word_raw_effective(w);
    std::string raw = word_raw(w);
    if (v == eff && v == raw) return v;  /* nothing was transformed */
    const size_t n = w.keys.size();
    const bool undone_at_end = n >= 2 && w.recs[n - 1].undoes == static_cast<int>(n) - 2;
    auto english = [&]() -> const std::string* {
        const std::string* first = undone_at_end ? &eff : &raw;
        const std::string* second = undone_at_end ? &raw : &eff;
        if (lexicon_is_plain(*first)) return first;
        if (lexicon_is_plain(*second)) return second;
        return nullptr;
    };
    /* Chat spells it so ("wá", "bủh", "trmúa"), unless the keys are an English word too and the words
     * before are no Vietnamese ones ("it was"). */
    const std::u32string letters = word_letters(w);
    const Slang* slang = slang_find(letters, w.tone);
    auto spelt_so = [&](const std::string* en) {
        return slang && (!en || (s && context_prefers_slang(*s, v, *en)));
    };

    if (syllable_valid(letters, w.tone)) {
        /* Chat typed as itself: "hix" stays, as in Laban Key, though its keys make "hĩ", unless
         * the words before make the syllable far likelier ("hậu hĩ"). */
        if (chat_as_typed(w)) return s && context_prefers_syllable(*s, v, raw) ? v : raw;
        /* A real syllable, but the keys also spell a common English word and
         * the syllable is not one Vietnamese uses ("terms" -> "tém",
         * "more" -> "mỏe"): the English word was meant. */
        const std::string* en = english();
        if (!lexicon_is_attested(letters, w.tone)) return en && !spelt_so(en) ? *en : v;
        /* Both are real words: "list" is "lít", "turn" is "tủn". With the
         * language models, the words around decide ("my list", "hai lít").
         * Without them the syllable wins, as in Bamboo: typing Vietnamese
         * never turns into English. */
        if (en && s && bilingual_ready(*s) && bilingual_prefers_english(*s, v, *en)) return *en;
        return v;
    }
    const std::string* en = english();
    if (v != raw && spelt_so(en)) return v;
    if (en) return *en;
    /* A word the English model knows, where Vietnamese can't spell what it shows ("fox", not "fõ").
     * "zô" is a cheer, not a "zoo", and two keys are a mark ("aa" is "â"). Nor is a đ with only
     * letters after it English: "đc" and "đt" are chat's commonest abbreviations, and the model
     * knows "ddc" and "ddt". With nothing marked, a key typed again took its effect back ("dd"). */
    bool vowel = false;
    for (const Letter& l : w.letters) vowel = vowel || is_vowel_char(l.base);
    const bool marked = has_vn_marks(w) || (v != eff && vowel && letters[0] != U'đ');
    if (s && marked && raw.size() > 2 && letters[0] != U'z' && context_knows_english(*s, v, raw)) return raw;
    /* A spelling chat uses, its marks typed on purpose ("đơu", "zậy"). */
    if (chat_syllable_valid(letters, w.tone)) return v;
    /* Stretched for feeling, it stays so (word_stretched). */
    std::string stretched;
    if (word_stretched(w, o, &stretched)) return stretched;
    /* No word either way, and the shorter reading drops a key typed: the keys as typed
     * ("hixhix", "mixmix"; this gave "hihix", "mimix"). */
    if (undid_from_afar(w)) return raw;
    /* A syllable with a slip in it stays as shown ("đợy"). */
    if (has_vn_marks(w)) return ends_with_marks(w, s) ? v : eff;
    if (doubled_in_english(w)) return raw;
    return v;
}

/* The keys that type `text` (a word's letters, any case): each letter with its mark key, and its
 * tone key right after it, or at the end of the word when `tone_last`. False for a character no
 * key types. */
static bool keys_of(const std::string& text, int mode, bool tone_last, std::string* keys) {
    static const char kTelexTone[] = {0, 's', 'f', 'r', 'x', 'j'};
    keys->clear();
    char last_tone = 0;
    for (size_t i = 0; i < text.size();) {
        uint32_t cp;
        int len;
        if (utf8_decode(text.c_str() + i, &cp, &len) != 0 || len <= 0) return false;
        const std::string ch = text.substr(i, static_cast<size_t>(len));
        i += static_cast<size_t>(len);
        std::u32string letters;
        int tone = XK_TONE_NONE;
        if (cp < 0x80) {
            if (!std::isalpha(static_cast<int>(cp))) return false;
            *keys += static_cast<char>(cp);
            continue;
        }
        if (mode == XK_MODE_PLAIN || !syllable_split(ch, &letters, &tone) || letters.size() != 1) return false;
        char base = 0, telex = 0, vni = 0;
        switch (letters[0]) {
            case U'â': base = telex = 'a'; vni = '6'; break;
            case U'ê': base = telex = 'e'; vni = '6'; break;
            case U'ô': base = telex = 'o'; vni = '6'; break;
            case U'đ': base = telex = 'd'; vni = '9'; break;
            case U'ă': base = 'a'; telex = 'w'; vni = '8'; break;
            case U'ơ': base = 'o'; telex = 'w'; vni = '7'; break;
            case U'ư': base = 'u'; telex = 'w'; vni = '7'; break;
            default:
                if (letters[0] >= 0x80) return false;
                base = static_cast<char>(letters[0]);
        }
        /* A capital is a letter its own lowercase form isn't. */
        const bool upper = vn_upper(vn_toned(letters[0], tone)) == static_cast<char32_t>(cp);
        *keys += upper ? static_cast<char>(std::toupper(base)) : base;
        if (telex) *keys += mode == XK_MODE_VNI ? vni : telex;
        if (tone != XK_TONE_NONE) {
            const char key = mode == XK_MODE_VNI ? static_cast<char>('0' + tone) : kTelexTone[tone];
            if (tone_last) last_tone = key;
            else *keys += key;
        }
    }
    if (last_tone) *keys += last_tone;
    return !keys->empty();
}

bool word_open(Word& w, const std::string& text, int mode, const Options& o) {
    bool ascii = true;
    for (char c : text) ascii = ascii && static_cast<unsigned char>(c) < 0x80;
    for (bool tone_last : {false, true}) {
        w.clear();
        if (!keys_of(text, mode, tone_last, &w.keys)) break;
        word_replay(w, mode, o);
        if (word_render(w, o) == text) return true;
        if (ascii) {  /* letters Telex would mark ("test"): they stay letters */
            w.literal = true;
            word_replay(w, mode, o);
            return true;
        }
    }
    w.clear();
    return false;
}

/* The old BackSpace undid the last transformation instead of deleting a
 * character: "toans" BackSpace gave "toan" and typing n then gave "toann";
 * in a word passed through as English it popped bytes off a buffer that
 * also held the deleted keys' effects, so "window" BackSpace emptied the
 * word and "hello" became "he". Now the last character shown goes, with
 * every key that produced it -- the key that typed the letter, the keys that
 * marked it, and the tone keys if it carried the tone -- and the word is
 * recomposed from the keys that remain: "toán" -> "tóa" (the tone stays and
 * moves where "toa" takes it), "được" -> "đượ", "thuở" -> "thu". */

/* Key `k` (a mark key that marked two letters: one w or 7 on "uo") also
 * marked a letter other than the one typed by key `deleted`, and that letter
 * shows the mark. The key then stays, for that letter: "ngườ" BackSpace is
 * "ngư", not "ngu". (In "thuở" the u's horn is not shown, so "thu".) */
static bool marks_other_shown(const Word& w, int k, const KeyRec& rec, int deleted) {
    const int other = rec.target == deleted ? rec.target2 : rec.target;
    if (other < 0) return false;
    for (size_t i = 0; i < w.letters.size(); ++i) {
        const Letter& l = w.letters[i];
        if (l.key == other) return l.mark_key == k && !(l.soft && soft_horn_hidden(w, i));
    }
    return false;
}

void word_backspace(Word& w, int mode, const Options& o, const Models* m) {
    if (w.empty()) return;
    const std::string shown = word_display(w, o, m);
    if (w.literal || shown != word_render(w, o)) {
        /* Shown as typed: BackSpace edits the keys shown, every key typed when the word shows
         * them all ("hixhix" is "hixhi", not "hihi"). The next key goes through the keys again,
         * so a word that isn't English after all takes its marks ("rook", BackSpace, "if" is
         * "rồi"); it used to stay letters for good. */
        if (!w.literal) w.until_key = true;
        w.keys = w.literal || shown == word_raw(w) ? word_raw(w) : word_raw_effective(w);
        w.keys.pop_back();
        w.literal = true;
        /* Letters Telex would leave as they are need no keeping, nor a syllable the last key had
         * broken ("khoongfo" is "khồng" again). */
        if (w.keys.find_first_of("0123456789") == std::string::npos) {
            Word plain;
            plain.keys = w.keys;
            word_replay(plain, mode, o);
            if (word_render(plain, o) == w.keys || (word_prefix_ok(plain) && english_likeness(w.keys) < kVietnamese))
                w.literal = w.until_key = false;
        }
    } else if (!w.letters.empty()) {
        const int last = static_cast<int>(w.letters.size()) - 1;
        const int key = w.letters[static_cast<size_t>(last)].key;
        const int partner = w.recs[static_cast<size_t>(key)].undoes;  /* "aaa": the 2nd a */
        const bool carries_tone = tone_letter(w, o.modern_style) == last;
        std::vector<bool> undone(w.keys.size());
        for (const KeyRec& rec : w.recs)
            if (rec.undoes >= 0) undone[static_cast<size_t>(rec.undoes)] = true;
        std::string keep;
        for (size_t k = 0; k < w.keys.size(); ++k) {
            const KeyRec& rec = w.recs[k];
            /* Once z has taken the tone off, the tone's keys and the z type nothing: left behind,
             * they came out as letters when their vowel went ("asz", shown "a", was then "sz"). */
            const bool idle = rec.kind == K_TONE && w.tone == XK_TONE_NONE && !undone[k];
            bool drop = idle || static_cast<int>(k) == key || static_cast<int>(k) == partner ||
                        (rec.kind == K_MARK && (rec.target == key || rec.target2 == key) &&
                         !marks_other_shown(w, static_cast<int>(k), rec, key)) ||
                        (rec.kind == K_TONE && carries_tone);
            if (!drop) keep += w.keys[k];
        }
        w.keys = keep;
    }
    if (w.keys.empty()) w.clear();
    word_replay(w, mode, o);
}

} /* namespace xrnkey */
