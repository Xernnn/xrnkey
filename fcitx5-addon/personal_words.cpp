#include "personal_words.h"
#include "user_paths.h"

#include <sys/stat.h>

namespace fcitx {

std::string PersonalWords::defaultDictPath() { return userDataDir() + "/user-dict.txt"; }

std::string PersonalWords::defaultPairsPath() { return userDataDir() + "/word-pairs.txt"; }

PersonalWords::PersonalWords(std::string dictPath, std::string pairsPath)
    : dictPath_(std::move(dictPath)), pairsPath_(std::move(pairsPath)) {}

bool PersonalWords::Seen::operator==(const Seen &o) const {
    return exists == o.exists && mtime.tv_sec == o.mtime.tv_sec &&
           mtime.tv_nsec == o.mtime.tv_nsec && size == o.size && inode == o.inode;
}

PersonalWords::Seen PersonalWords::look(const std::string &path) {
    Seen seen;
    struct stat st;
    if (stat(path.c_str(), &st) == 0) {
        seen.exists = true;
        seen.mtime = st.st_mtim;
        seen.size = st.st_size;
        seen.inode = st.st_ino;
    }
    return seen;
}

void PersonalWords::refresh(XKModels *models) {
    const Seen dict = look(dictPath_), pairs = look(pairsPath_);
    if (user_ && models == models_ && dict == dict_ && pairs == pairs_) return;
    dict_ = dict;
    pairs_ = pairs;
    models_ = models;
    /* user-dict.txt first: its words decide which of the phone's pairs count. A file that
     * isn't there, or doesn't read, adds nothing. */
    std::unique_ptr<XKUser, decltype(&xk_user_free)> fresh(xk_user_new(), &xk_user_free);
    xk_user_merge(fresh.get(), dictPath_.c_str(), XK_USER_DICT);
    xk_user_merge(fresh.get(), pairsPath_.c_str(), XK_USER_FILE);
    xk_user_keep_pairs_of_words(fresh.get());
    xk_models_set_user(models, fresh.get());
    user_ = std::move(fresh);
}

} // namespace fcitx
