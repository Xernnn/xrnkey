/* Scoring words in context with the language models: one mixture that the
 * English/Vietnamese choice (bilingual_switch.cpp) and accent restoration
 * (restore.cpp) share, so a word scores the same whichever way it was
 * typed. */
#ifndef XRNKEY_SCORE_H
#define XRNKEY_SCORE_H

#include "keys.h"
#include "lm_internal.h"
#include "xrnkey_internal.h"

#include <string>
#include <string_view>

namespace xrnkey {

struct User;

/* What scoring uses, behind XKModels. Nothing is owned. */
struct Models {
    const Lm* vi = nullptr;
    const Lm* en = nullptr;
    User* user = nullptr;  /* personal words (learn.cpp); learning writes to it */
    int correction = 0;    /* XK_CORRECT_*: typo correction in restoration */
    Keyboard keyboard;     /* the touch keyboard's keys, for typo fixes (typos.cpp) */
};

/* P(next frame | language of the word before); LANG_NONE is the start of
 * a sentence. */
double frame_prob(uint8_t prev, uint8_t next);
/* The language of the latest word in the context, skipping numbers and
 * pauses; LANG_NONE at the start of a sentence. */
uint8_t previous_lang(const Context& c);
/* `word` may be offered: not a coarse one of chat's, unless the owner has typed it twice. */
bool may_offer(const Models& m, const std::string& word);
/* log10 P(token | context) under one model; an unknown token gets its
 * share of the unknown mass. */
float token_logprob(const Lm& m, const Context& c, const std::string& token);

/* log10 P(token next | context) under the mixture
 *
 *   P = P(vi frame | prev) * P_vi(token) + P(en frame | prev) * P_en(token)
 *
 * The English part counts only for a-z tokens, and only with both models
 * (with one model, it is that model alone). The owner's personal words,
 * when there are any, are mixed in on top (learn.cpp). `lang`, when given,
 * gets the frame that explains the token better. */
double mix_logprob(const Models& m, const Context& c, const std::string& token, uint8_t* lang = nullptr);
/* The two parts of that mixture, before the personal words: the Vietnamese frame's
 * P(vi frame | prev) * P_vi(token) and the English frame's (0 when a part has nothing). */
void mix_parts(const Models& m, const Context& c, std::string_view token, uint32_t vi_id, uint32_t en_id,
               double* pv, double* pe);
/* The same, for a token whose ids in each model are known already
 * (lmfmt::kUnk where a model lacks it). */
double mix_logprob_ids(const Models& m, const Context& c, std::string_view token, uint32_t vi_id,
                       uint32_t en_id, uint8_t* lang = nullptr);

/* How a word was typed, for what is offered for it to keep: "khong", "Khong", "KHONG". */
enum class Case { Lower, Capital, Upper };
/* `typed` is ASCII letters only (at most 31): its lowercase and its case. */
bool typed_word(const char* typed, std::string* lower, Case* cs);
/* `text` (lowercase, UTF-8) in that case: "không" as "Không" or "KHÔNG". */
std::string with_case(const std::string& text, Case cs);

bool is_ascii_word(const std::string& t);
/* Learn `text` as typed after the context's last word (learn.cpp). */
void learn_word(User& u, const Context& c, const std::string& text);
/* Add a finished word, or a number, to the context, with its language. */
void context_push_text(const Models* m, Context& c, const std::string& text);
/* Add a punctuation key to the context: , ; : pause, . ! ? end the sentence. */
void context_push_char(const Models* m, Context& c, char ch);
/* The context for `words` (oldest first). "<s>" marks the start of a
 * sentence; without it the words follow the start only if `start`. */
Context context_from(const Models* m, const char* const* words, int n, bool start);

}  // namespace xrnkey

#endif
