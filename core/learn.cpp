/* Personal words: what the owner types, learned on the device and nowhere
 * else, so names, slang and their own phrasing win after a couple of uses.
 *
 * Only counts are kept, of words and of word pairs (the word before and the
 * word), never sentences. Scoring (score.cpp) mixes the pairs in on top of
 * the language models:
 *
 *   P(word | prev) = (1 - b) * P_models + b * P_pair(word | prev)
 *
 * where b grows with how often `prev` was typed (b = n / (n + 2)). A pair
 * counts once typed twice: each count has 1 taken off before use, so one
 * slip teaches nothing. Learning is by pair, after the word typed before:
 * a word learned on its own ("bốt") would be pushed everywhere, and made
 * "my boots" Vietnamese with the real models. The single words' counts are
 * kept for listing and completing the owner's words.
 *
 * A word whose fix the owner took back ("teh", kept) is a pair too, "!fix teh":
 * no text gives the token "!fix", so that pair never comes up in scoring, and
 * a keyboard, a laptop or a server from before it was thought of keeps, syncs
 * and forgets it as one more pair of the word.
 *
 * The file is plain text, one entry per line: "word<TAB>count" (the laptop's
 * user-dict.txt has the same shape) or "word word<TAB>count" for a pair.
 * It is written whole to a temporary file, flushed to the disk, and renamed,
 * and the folder is flushed too, so a crash or a power cut never leaves half
 * of it, or an empty file (which a sync would read as every word deleted). */
#include "learn.h"

#include "score.h"

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

#include <fcntl.h>
#include <unistd.h>

namespace xrnkey {

namespace {

constexpr size_t kMaxWords = 50000;
constexpr size_t kMaxPairs = 200000;
constexpr double kPairWeight = 2.0;   /* b = n / (n + kPairWeight) */
constexpr double kPerCount = 1000.0;  /* user-dict.txt's frequency for a count of 1 (xk-sync) */

/* The "word before" of a refused fix, and its count: high, so neither a full table nor the fade of
 * a version that knows nothing of it takes it for a pair typed once. */
constexpr char kRefusal[] = "!fix";
constexpr double kRefusalCount = 1000.0;

double used(double count) { return std::max(count - 1.0, 0.0); }

std::string pair_key(const std::string& prev, const std::string& word) { return prev + " " + word; }

/* A token worth learning: a word, not a number, pause or unknown. */
bool learnable(const std::string& t) {
    return !t.empty() && t[0] != '<' && t.size() <= 64;
}

/* Over its cap, a table drops its rarest entries, the ones a typo or a
 * one-off left, until it fits. */
void trim(std::unordered_map<std::string, double>& table, size_t cap) {
    double floor = 1.0;
    while (table.size() > cap) {
        for (auto it = table.begin(); it != table.end();)
            it = it->second <= floor ? table.erase(it) : std::next(it);
        floor += 1.0;
    }
}

}  // namespace

/* `text` as the file at `path`, whole or not at all: written beside it,
 * flushed to the disk, renamed over it, and the folder flushed, so after a
 * power cut the path holds the old text or the new one. */
bool write_whole(const std::string& path, const std::string& text) {
    const std::string tmp = path + ".part";
    const int fd = ::open(tmp.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return false;
    bool ok = true;
    for (size_t done = 0; ok && done < text.size();) {
        const ssize_t n = ::write(fd, text.data() + done, text.size() - done);
        if (n < 0 && errno == EINTR) continue;
        ok = n > 0;
        if (ok) done += static_cast<size_t>(n);
    }
    ok = ok && ::fsync(fd) == 0;
    ok = ::close(fd) == 0 && ok;
    if (!ok || std::rename(tmp.c_str(), path.c_str()) != 0) {
        std::remove(tmp.c_str());
        return false;
    }
    const size_t slash = path.rfind('/');
    const std::string dir = slash == std::string::npos ? "." : slash == 0 ? "/" : path.substr(0, slash);
    const int dfd = ::open(dir.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dfd >= 0) {  /* best effort: the rename itself has happened */
        ::fsync(dfd);
        ::close(dfd);
    }
    return true;
}

void User::add_word(const std::string& word, double n) {
    words[word] += n;
    total += n;
    if (words.size() > kMaxWords) {
        trim(words, kMaxWords);
        recount();
    }
}

void User::add_pair(const std::string& prev, const std::string& word, double n) {
    pairs[pair_key(prev, word)] += n;
    left[prev] += n;
    if (pairs.size() > kMaxPairs) {
        trim(pairs, kMaxPairs);
        recount();
    }
}

bool User::refused(const std::string& word) const { return pairs.count(pair_key(kRefusal, word)) > 0; }

void User::recount() {
    total = 0;
    for (const auto& [w, c] : words) total += c;
    left.clear();
    for (const auto& [k, c] : pairs) left[k.substr(0, k.find(' '))] += c;
}

double User::blend(double p_models, const std::string& prev, const std::string& word) const {
    double p = p_models;
    auto l = left.find(prev);
    if (l != left.end() && l->second > 0) {
        auto it = pairs.find(pair_key(prev, word));
        const double p_pair = it == pairs.end() ? 0.0 : used(it->second) / l->second;
        const double b = l->second / (l->second + kPairWeight);
        p = (1.0 - b) * p + b * p_pair;
    }
    return p;
}

void learn_word(User& u, const Context& c, const std::string& text) {
    const std::string w = context_token(text);
    if (!learnable(w)) return;
    u.add_word(w, 1.0);
    const std::string prev = !c.tokens.empty() ? c.tokens.back() : c.start ? "<s>" : "";
    if (!prev.empty() && prev != "<unk>") u.add_pair(prev, w, 1.0);
}

/* The entries of the file at `path` into `u`: xk_user_load's lines (XK_USER_FILE), or
 * user-dict.txt's (XK_USER_DICT): "word<TAB>frequency", the frequency kPerCount times a count, a
 * word written as the owner wrote it ("Hà", "Xern": the token is "hà", "xern"), and phrases left
 * out, since a phrase is not a pair. Where `u` has the entry, the larger count stays when `merge`,
 * as the same word typed on two devices is one word; without `merge` the counts add up. The
 * entries read, or -1 when the file doesn't read. Bad lines are skipped: this runs inside the
 * input method. */
int read_entries(User& u, const char* path, int format, bool merge) {
    std::ifstream f(path);
    if (!f) return -1;
    const bool dict = format == XK_USER_DICT;
    std::string line;
    int n = 0;
    while (std::getline(f, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty() || line[0] == '#') continue;
        const size_t tab = dict ? line.find('\t') : line.rfind('\t');
        if (tab == std::string::npos || tab == 0) continue;
        const std::string key = line.substr(0, tab);
        if (!clean_utf8(key)) continue;
        const char* num = line.c_str() + tab + 1;
        char* end = nullptr;
        errno = 0;
        double count = std::strtod(num, &end);
        if (end == num || errno == ERANGE || !(count > 0.0) || count > (dict ? 2147483647.0 : 1e9)) continue;
        if (dict) count /= kPerCount;
        const size_t sp = key.find(' ');
        if (sp == std::string::npos) {
            const std::string word = dict ? context_token(key) : key;
            if (!learnable(word)) continue;
            const auto it = u.words.find(word);
            const double held = it == u.words.end() ? 0.0 : it->second;
            if (!merge) u.add_word(word, count);
            else if (count > held) u.add_word(word, count - held);
        } else {
            if (dict) continue;
            const std::string prev = key.substr(0, sp), word = key.substr(sp + 1);
            if (word.find(' ') != std::string::npos || !learnable(word) || prev.empty()) continue;
            const auto it = u.pairs.find(key);
            const double held = it == u.pairs.end() ? 0.0 : it->second;
            if (!merge) u.add_pair(prev, word, count);
            else if (count > held) u.add_pair(prev, word, count - held);
        }
        ++n;
    }
    return n;
}

}  // namespace xrnkey

using xrnkey::User;

extern "C" {

XKUser* xk_user_new(void) { return reinterpret_cast<XKUser*>(new User); }

void xk_user_free(XKUser* user) { delete reinterpret_cast<User*>(user); }

XKUser* xk_user_copy(const XKUser* user) {
    return user ? reinterpret_cast<XKUser*>(new User(*reinterpret_cast<const User*>(user))) : nullptr;
}

void xk_user_learn(XKUser* user, const char* prev, const char* word) {
    if (!user || !word) return;
    auto* u = reinterpret_cast<User*>(user);
    const std::string w = xrnkey::context_token(word);
    if (!xrnkey::learnable(w)) return;
    u->add_word(w, 1.0);
    std::string p = prev && *prev ? (std::strcmp(prev, "<s>") == 0 || std::strcmp(prev, "<p>") == 0
                                         ? std::string(prev)
                                         : xrnkey::context_token(prev))
                                  : std::string("<s>");
    if (p == "<unk>") return;
    u->add_pair(p, w, 1.0);
}

void xk_user_refuse(XKUser* user, const char* word) {
    if (!user || !word) return;
    auto* u = reinterpret_cast<User*>(user);
    const std::string w = xrnkey::context_token(word);
    if (xrnkey::learnable(w) && !u->refused(w)) u->add_pair(xrnkey::kRefusal, w, xrnkey::kRefusalCount);
}

int xk_user_refused(const XKUser* user, const char* word) {
    if (!user || !word) return 0;
    return reinterpret_cast<const User*>(user)->refused(xrnkey::context_token(word)) ? 1 : 0;
}

double xk_user_count(const XKUser* user, const char* prev, const char* word) {
    if (!user || !word) return 0.0;
    const auto* u = reinterpret_cast<const User*>(user);
    const std::string w = xrnkey::context_token(word);
    if (!prev) {
        auto it = u->words.find(w);
        return it == u->words.end() ? 0.0 : it->second;
    }
    const std::string p = std::strcmp(prev, "<s>") == 0 || std::strcmp(prev, "<p>") == 0
                              ? std::string(prev)
                              : xrnkey::context_token(prev);
    auto it = u->pairs.find(p + " " + w);
    return it == u->pairs.end() ? 0.0 : it->second;
}

char* xk_user_list(const XKUser* user) {
    if (!user) return nullptr;
    const auto* u = reinterpret_cast<const User*>(user);
    std::vector<std::pair<std::string, double>> all(u->words.begin(), u->words.end());
    std::sort(all.begin(), all.end(), [](const auto& a, const auto& b) {
        return a.second != b.second ? a.second > b.second : a.first < b.first;
    });
    std::string out;
    char num[32];
    for (const auto& [w, n] : all) {
        std::snprintf(num, sizeof num, "%g", n);
        out += w;
        out += '\t';
        out += num;
        out += '\n';
    }
    return strdup(out.c_str());
}

void xk_user_forget(XKUser* user, const char* word) {
    if (!user || !word) return;
    auto* u = reinterpret_cast<User*>(user);
    const std::string w = xrnkey::context_token(word);
    u->words.erase(w);
    for (auto it = u->pairs.begin(); it != u->pairs.end();) {
        const size_t sp = it->first.find(' ');
        const bool hit = it->first.compare(0, sp, w) == 0 && sp == w.size();
        const bool hit2 = it->first.compare(sp + 1, std::string::npos, w) == 0;
        it = hit || hit2 ? u->pairs.erase(it) : std::next(it);
    }
    u->recount();
}

void xk_user_decay(XKUser* user, double factor) {
    if (!user || !(factor >= 0.0 && factor <= 1.0)) return;
    auto* u = reinterpret_cast<User*>(user);
    const std::string refusal = xrnkey::pair_key(xrnkey::kRefusal, "");
    for (auto it = u->words.begin(); it != u->words.end();) {
        it->second *= factor;
        /* A refused word stays among the words, where the owner can remove it: the way back. */
        if (it->second < 0.5 && u->refused(it->first)) it->second = 0.5;
        it = it->second < 0.5 ? u->words.erase(it) : std::next(it);
    }
    for (auto it = u->pairs.begin(); it != u->pairs.end();) {
        if (it->first.compare(0, refusal.size(), refusal) != 0) it->second *= factor;
        it = it->second < 0.5 ? u->pairs.erase(it) : std::next(it);
    }
    u->recount();
}

int xk_user_load(XKUser* user, const char* path) {
    if (!user || !path) return -1;
    User fresh;
    const int n = xrnkey::read_entries(fresh, path, XK_USER_FILE, false);
    if (n >= 0) *reinterpret_cast<User*>(user) = std::move(fresh);
    return n;
}

int xk_user_merge(XKUser* user, const char* path, int format) {
    if (!user || !path || (format != XK_USER_FILE && format != XK_USER_DICT)) return -1;
    return xrnkey::read_entries(*reinterpret_cast<User*>(user), path, format, true);
}

void xk_user_keep_pairs_of_words(XKUser* user) {
    if (!user) return;
    auto* u = reinterpret_cast<User*>(user);
    for (auto it = u->pairs.begin(); it != u->pairs.end();)
        it = u->words.count(it->first.substr(it->first.find(' ') + 1)) ? std::next(it) : u->pairs.erase(it);
    u->recount();
}

int xk_user_save(const XKUser* user, const char* path) {
    if (!user || !path) return -1;
    const auto* u = reinterpret_cast<const User*>(user);
    std::string text = "# xrnkey: words and word pairs learned on this device\n";
    auto put = [&](const std::unordered_map<std::string, double>& table) {
        std::vector<std::pair<std::string, double>> v(table.begin(), table.end());
        std::sort(v.begin(), v.end());
        char buf[32];
        for (const auto& [k, c] : v) {
            std::snprintf(buf, sizeof(buf), "%.6g", c);
            text += k;
            text += '\t';
            text += buf;
            text += '\n';
        }
    };
    put(u->words);
    put(u->pairs);
    return xrnkey::write_whole(path, text) ? 0 : -1;
}

void xk_models_set_user(XKModels* models, XKUser* user) {
    if (!models) return;
    reinterpret_cast<xrnkey::Models*>(models)->user = reinterpret_cast<User*>(user);
}

}  /* extern "C" */
