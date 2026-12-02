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


def main():
    d.wait_for_fcitx5()
    # Without the models these give "my lít " and "tủn left " (the syllable always wins).
    d.expect("an English word after an English one stays English", typed("my list "), "my list ")
    d.expect("an English phrase stays English", typed("turn left "), "turn left ")
    d.expect("the same keys after a Vietnamese word are Vietnamese", typed("hai list "), "hai lít ")
    d.expect("Telex goes on as before", typed("dduowcj khoong "), "được không ")
    sys.exit(1 if d.failures else 0)


if __name__ == "__main__":
    main()
