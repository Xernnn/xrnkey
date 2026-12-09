"""The addon in the real fcitx5 with the trained language models (data/lm/README.md) beside it, as
a package built with -DXRNKEY_LM_DIR installs them: the words before decide whether keys that
spell an English word and a syllable are English. Run by dbus_session.sh, from the CMake test that
exists only when the build has XRNKEY_LM_DIR."""
import importlib.util
import os
import sys

_spec = importlib.util.spec_from_file_location(
    "dbus_driver", os.path.join(os.path.dirname(os.path.abspath(__file__)), "dbus_driver.py"))
d = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(d)


def typed(keys):
    """What a new field holds after `keys`, Return-less, the last word ended by its space."""
    f = d.Field(d.PREEDIT | d.FORMATTED | d.UNFOCUS_COMMIT | d.SURROUNDING)
    f.type(keys)
    f.close()
    return f.text


def picked(keys):
    """What a new field holds after `keys` and Ctrl+1 (the first suggestion)."""
    f = d.Field(d.PREEDIT | d.FORMATTED | d.UNFOCUS_COMMIT | d.SURROUNDING)
    f.type(keys)
    one = ord("1")
    control = 1 << 2
    d.call(f.path, d.IC, "ProcessKeyEvent", "(uuubu)", (one, 0, control, False, 0), "(b)")
    d.call(f.path, d.IC, "ProcessKeyEvent", "(uuubu)", (one, 0, control, True, 0), "(b)")
    d.pump()
    f.close()
    return f.text


def main():
    d.wait_for_fcitx5()
    # Without the models these give "my lít " and "tủn left " (the syllable always wins).
    d.expect("an English word after an English one stays English", typed("my list "), "my list ")
    d.expect("an English phrase stays English", typed("turn left "), "turn left ")
    d.expect("the same keys after a Vietnamese word are Vietnamese", typed("hai list "), "hai lít ")
    d.expect("Telex goes on as before", typed("dduowcj khoong "), "được không ")
    # A word typed without marks: Space keeps it, Ctrl+1 takes the accented reading, the words
    # before typed without marks read with it.
    d.expect("Space keeps a word typed without marks", typed("toi khong "), "toi khong ")
    d.expect("Ctrl+1 takes its accented reading", picked("khong"), "không")
    d.expect("after words typed without marks", picked("toi khong biet"), "toi khong biết")
    d.expect("an English word has none", picked("my list"), "my list")
    # The phone's personal words, as xk-sync leaves them, then fcitx5-remote -r: a pair the owner typed
    # twice on the phone decides here too, where the models alone pick the English word.
    d.expect("the models alone", typed("ngawns turn "), "ngắn turn ")
    folder = os.path.join(os.environ["XDG_DATA_HOME"], "xrnkey")
    os.makedirs(folder, exist_ok=True)
    with open(os.path.join(folder, "user-dict.txt"), "w", encoding="utf-8") as fp:
        fp.write("tủn\t2000\nngắn\t3000\n")
    with open(os.path.join(folder, "word-pairs.txt"), "w", encoding="utf-8") as fp:
        fp.write("ngắn tủn\t2\n")
    d.call("/controller", d.CONTROLLER, "ReloadConfig")
    d.pump()
    d.expect("with the phone's pair", typed("ngawns turn "), "ngắn tủn ")
    d.expect("an English word before still keeps it English", typed("your turn "), "your turn ")
    sys.exit(1 if d.failures else 0)


if __name__ == "__main__":
    main()
