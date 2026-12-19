#include "score.h"

#include "learn.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace xrnkey {

/* The owner writes mostly Vietnamese. English words that Vietnamese text
 * itself uses need no switch: the Vietnamese model has them ("file",
 * "check"). The switch covers English that Vietnamese text does not use,
 * which right after a Vietnamese word is rare: at 0.01 a rare syllable
 * after "tôi" lost to a common English word 0.65 % of the time (set V);
 * at 0.002 it is 0.46 %, and no other xk-eval figure moved. English runs
 * are short. */
double frame_prob(uint8_t prev, uint8_t next) {
    static const double p[3][3] = {
        /* to:  none  vi      en  */
        {0.0, 0.85,  0.15},   /* from the start of a sentence */
        {0.0, 0.998, 0.002},  /* from Vietnamese */
        {0.0, 0.30,  0.70},   /* from English */
    };
    return p[prev][next];
}

bool may_offer(const Models& m, const std::string& word) {
    const Slang* slang = slang_token(word);
    if (!slang || !slang->coarse) return true;
    if (!m.user) return false;
    const auto own = m.user->words.find(word);
    return own != m.user->words.end() && own->second >= 2.0;
}

uint8_t previous_lang(const Context& c) {
    for (size_t i = c.langs.size(); i-- > 0;)
        if (c.langs[i] != LANG_NONE) return c.langs[i];
    return LANG_NONE;
}

namespace {

/* The context's ids in model `m`, from the context's cache. */
const std::vector<uint32_t>& context_ids(const Lm& m, const Context& c) {
    for (int slot = 0; slot < 2; ++slot)
        if (c.id_model[slot] == &m) return c.id_cache[slot];
    const int slot = c.id_model[0] == nullptr ? 0 : 1;
    std::vector<uint32_t>& ids = c.id_cache[slot];
    ids.clear();
    if (c.start) ids.push_back(lmfmt::kBos);
    for (const auto& t : c.tokens) ids.push_back(lm_id(m, t));
    c.id_model[slot] = &m;
    return ids;
}

/* log10 P(word id | context) under one model; an unknown word gets its
 * share of the unknown mass. */
float id_logprob(const Lm& m, const Context& c, uint32_t w) {
    const std::vector<uint32_t>& all = context_ids(m, c);
    const size_t keep = m.hdr->order - 1;
    const size_t from = all.size() > keep ? all.size() - keep : 0;
    float p = lm_logprob(m, all.data() + from, static_cast<int>(all.size() - from), w);
    if (w == lmfmt::kUnk) p -= lm_unk_share(m);
    return p;
}

bool ascii_letters(std::string_view t) {
    if (t.empty()) return false;
    for (char c : t)
        if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) return false;
    return true;
}

}  // namespace

float token_logprob(const Lm& m, const Context& c, const std::string& token) {
    return id_logprob(m, c, lm_id(m, token));
}

bool is_ascii_word(const std::string& t) {
    if (t.empty()) return false;
    for (char c : t)
        if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) return false;
    return true;
}

/* A word of chat's is no rarer than this in its language (log10): the models learned from news and
 * edited text, where "rizz" and "ngta" are as unknown as "xqzv". One kept over a syllable ("hix")
 * has its lead there instead (context_prefers_syllable). */
constexpr float kSlang = -5.5f;

void mix_parts(const Models& m, const Context& c, std::string_view token, uint32_t vi_id, uint32_t en_id,
               double* pv, double* pe) {
    const uint8_t prev = previous_lang(c);
    const bool both = m.vi && m.en;
    *pv = 0.0;
    *pe = 0.0;
    auto logprob = [&](const Lm& lm, uint32_t id, bool vi) {
        const float p = id_logprob(lm, c, id);
        if (p >= kSlang) return p;
        const Slang* slang = slang_token(token);
        return slang && slang->vi == vi && !slang->over_syllable ? kSlang : p;
    };
    if (m.vi) *pv = (both ? frame_prob(prev, LANG_VI) : 1.0) * std::pow(10.0, logprob(*m.vi, vi_id, true));
    if (m.en && ascii_letters(token))
        *pe = (both ? frame_prob(prev, LANG_EN) : 1.0) * std::pow(10.0, logprob(*m.en, en_id, false));
}

double mix_logprob_ids(const Models& m, const Context& c, std::string_view token, uint32_t vi_id,
                       uint32_t en_id, uint8_t* lang) {
    double pv, pe;
    mix_parts(m, c, token, vi_id, en_id, &pv, &pe);
    if (lang) *lang = pe > pv ? LANG_EN : LANG_VI;
    double p = pv + pe;
    if (m.user) {
        const std::string prev_tok = !c.tokens.empty() ? c.tokens.back() : c.start ? "<s>" : "";
        p = m.user->blend(p, prev_tok, std::string(token));
    }
    return p > 0.0 ? std::log10(p) : static_cast<double>(lmfmt::kNever);
}

double mix_logprob(const Models& m, const Context& c, const std::string& token, uint8_t* lang) {
    return mix_logprob_ids(m, c, token, m.vi ? lm_id(*m.vi, token) : lmfmt::kUnk,
                           m.en ? lm_id(*m.en, token) : lmfmt::kUnk, lang);
}

void context_push_text(const Models* m, Context& c, const std::string& text) {
    const std::string token = context_token(text);
    uint8_t lang = LANG_VI;
    const Slang* slang = slang_token(token);
    if (token == "<num>") {
        if (!c.tokens.empty() && c.tokens.back() == "<num>") return;
        lang = LANG_NONE;
    } else if (token == "<unk>") {
        lang = LANG_NONE;
    } else if (slang && slang->vi) {
        /* Vietnamese, though not a syllable: "ko" and "ngta" used to count as English. Where the
         * model doesn't know it, the words it stands for ("đc" is "được") are what it knows. */
        if (!slang->means.empty() && m && m->vi && lm_id(*m->vi, token) == lmfmt::kUnk) {
            for (size_t i = 0; i < slang->means.size();) {
                const size_t sp = std::min(slang->means.find(' ', i), slang->means.size());
                c.push(context_token(slang->means.substr(i, sp - i)), LANG_VI);
                i = sp + 1;
            }
            return;
        }
    } else if (!is_ascii_word(token)) {
        lang = LANG_VI;
    } else {
        std::u32string letters;
        int tone;
        const bool syllable = syllable_split(text, &letters, &tone) && syllable_valid(letters, tone);
        if (!syllable) lang = LANG_EN;
        else if (is_ascii_word(token) && m && m->vi && m->en)
            /* The same letters in both languages ("the", "can", "my"): the
             * frame the models find likelier here. */
            mix_logprob(*m, c, token, &lang);
    }
    c.push(token, lang);
}

void context_push_char(const Models* m, Context& c, char ch) {
    if (ch >= '0' && ch <= '9') context_push_text(m, c, std::string(1, ch));
    else if (ch == ',' || ch == ';' || ch == ':') {
        if (c.tokens.empty() || c.tokens.back() != "<p>") c.push("<p>", LANG_NONE);
    } else if (ch == '.' || ch == '!' || ch == '?') c.clear();
}

Context context_from(const Models* m, const char* const* words, int n, bool start) {
    Context c;
    c.start = start;
    for (int i = 0; words && i < n; ++i) {
        if (!words[i]) continue;
        const std::string w = words[i];
        if (w == "<s>") c.clear();
        else if (w == "<p>") context_push_char(m, c, ',');
        else if (w == "<num>") context_push_text(m, c, "0");
        else if (w.size() == 1 && !((w[0] >= 'a' && w[0] <= 'z') || (w[0] >= 'A' && w[0] <= 'Z')))
            context_push_char(m, c, w[0]);
        else context_push_text(m, c, w);
    }
    return c;
}

}  // namespace xrnkey

extern "C" void xk_word_languages(const XKModels* models, const char* const* context, int n, const char* word,
                                  float* vi, float* en) {
    if (vi) *vi = xrnkey::lmfmt::kNever;
    if (en) *en = xrnkey::lmfmt::kNever;
    if (!models || !word || !*word) return;
    const auto& m = *reinterpret_cast<const xrnkey::Models*>(models);
    const std::string w = xrnkey::context_token(word);
    const xrnkey::Context c = xrnkey::context_from(&m, context, n, n == 0);
    double pv, pe;
    xrnkey::mix_parts(m, c, w, m.vi ? xrnkey::lm_id(*m.vi, w) : xrnkey::lmfmt::kUnk,
                      m.en ? xrnkey::lm_id(*m.en, w) : xrnkey::lmfmt::kUnk, &pv, &pe);
    if (vi && pv > 0.0) *vi = static_cast<float>(std::log10(pv));
    if (en && pe > 0.0) *en = static_cast<float>(std::log10(pe));
}
