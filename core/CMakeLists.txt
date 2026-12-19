cmake_minimum_required(VERSION 3.27)
project(xrnkey_core VERSION 1.5.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(xrnkey SHARED
    xrnkey.cpp
    utf8_utils.cpp
    telex.cpp
    vni.cpp
    tone_placement.cpp
    syllable_validator.cpp
    dict.cpp
    ngram.cpp
    lm.cpp
    restore.cpp
    score.cpp
    predict.cpp
    complete.cpp
    plain.cpp
    learn.cpp
    keys.cpp
    typos.cpp
    shortcuts.cpp
    autocorrect.cpp
    bilingual_switch.cpp
    emoji.cpp
    word.cpp
    lexicon.cpp
    ${CMAKE_CURRENT_BINARY_DIR}/lexicon_data.cpp
)

# The word lists auto-restore consults are compiled in, so the engine needs no
# data files at run time (data/README.md says where they come from).
set(XK_ENGLISH_FILE english.txt)
set(XK_LOAN_FILE loanwords.txt)
set(XK_VI_FILE vi-syllables.txt)
set(XK_SLANG_EN_FILE slang-en.txt)
set(XK_SLANG_VI_FILE slang-vi.txt)
file(READ ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_ENGLISH_FILE} XK_ENGLISH_WORDS)
file(READ ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_LOAN_FILE} XK_LOAN_WORDS)
file(READ ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_VI_FILE} XK_VI_SYLLABLES)
file(READ ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_SLANG_EN_FILE} XK_SLANG_EN)
file(READ ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_SLANG_VI_FILE} XK_SLANG_VI)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS
    ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_ENGLISH_FILE}
    ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_LOAN_FILE}
    ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_VI_FILE}
    ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_SLANG_EN_FILE}
    ${CMAKE_CURRENT_SOURCE_DIR}/data/${XK_SLANG_VI_FILE})
configure_file(lexicon_data.cpp.in ${CMAKE_CURRENT_BINARY_DIR}/lexicon_data.cpp @ONLY)

target_include_directories(xrnkey PUBLIC
    $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}>
    $<INSTALL_INTERFACE:include/xrnkey>
)

set_target_properties(xrnkey PROPERTIES
    VERSION ${PROJECT_VERSION}
    SOVERSION 1
    PUBLIC_HEADER xrnkey.h
)

find_package(Threads REQUIRED)
target_link_libraries(xrnkey PRIVATE Threads::Threads)

install(TARGETS xrnkey
    LIBRARY DESTINATION lib
    ARCHIVE DESTINATION lib
    PUBLIC_HEADER DESTINATION include/xrnkey
)
