#pragma once

#include <memory>
#include <string>
#include <sys/types.h>
#include <ctime>
#include <xrnkey.h>

namespace fcitx {

/* The owner's personal words, in the language models' scoring as on the phone (core/learn.cpp):
 * the words of user-dict.txt (the phone's, which xk-sync brings, and the laptop's own, which
 * xk-dict adds) and the phone's word pairs, which xk-sync keeps in word-pairs.txt beside it. A
 * pair typed twice on the phone ("ngắn tủn") then decides on the laptop too ("ngawns turn" ->
 * "ngắn tủn"). Read only: the laptop learns nothing into them, so nothing here writes either
 * file. Both are read again whenever either changes. */
class PersonalWords {
public:
    static std::string defaultDictPath();
    static std::string defaultPairsPath();

    explicit PersonalWords(std::string dictPath = defaultDictPath(),
                           std::string pairsPath = defaultPairsPath());

    /* Read the files again if either changed since the last look, and put the words in
     * `models` (which must not be null). The old table is freed only after `models` has the
     * new one. */
    void refresh(XKModels *models);

private:
    struct Seen {
        bool exists = false;
        timespec mtime{};
        off_t size = -1;
        ino_t inode = 0;
        bool operator==(const Seen &o) const;
    };
    static Seen look(const std::string &path);

    std::string dictPath_;
    std::string pairsPath_;
    std::unique_ptr<XKUser, decltype(&xk_user_free)> user_{nullptr, &xk_user_free};
    Seen dict_, pairs_;
    XKModels *models_ = nullptr;
};

} // namespace fcitx
