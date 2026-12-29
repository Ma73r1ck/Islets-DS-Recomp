// Pieces of the game and of the MSVC runtime that translated Islets code calls (see build_obj32.py).
// The declarations below are our own: what the engine library expects and offers, no file of GameMaker is needed.
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include <exception>

struct RValue { union { double real; void *ptr; long long i64; }; unsigned flags, kind; };
struct YYRValue : RValue {};
struct YYVAR;                                // the game's tables, only passed on
struct YYGMLFuncs;
struct SLLVMVars {                           // filled in for the engine when it starts
    char *wad;
    int wad_length, globals, instances, functions;
    YYVAR **vars, **funcs;
    YYGMLFuncs *gml;
    void *trace;
};
struct SYYStackTrace {                       // where a script is: each running function adds one
    SYYStackTrace *next;
    const char *name;
    int line;
    static SYYStackTrace *s_pStart;
};
SYYStackTrace *SYYStackTrace::s_pStart = nullptr;
struct YYGMLException {};                    // caught by reference and handed back to the engine

void FREE_RValue__Pre(RValue *);
void YYSetString(RValue *, const char *);
void YYError(const char *, ...);
extern "C" void _ZN9_RefThingIPKcE3decEv(void *);    // one user of a text less

struct gm_string { YYRValue *value; const char *text; };
extern "C" struct gm_game_t {                // written by build_obj32.py
    int variables, wad_length, functions, strings;
    YYVAR **vars, **funcs;
    YYGMLFuncs *gml;
    const gm_string *text;
} gm_game;

extern "C" {
void gm_free_rvalue(RValue *p) { FREE_RValue__Pre(p); }
void gm_string_dec(void *p) { _ZN9_RefThingIPKcE3decEv(p); }

static const char *kind(const RValue *v) {
    static const char *const names[] = {"number", "string", "array", "pointer", "vec3", "undefined", "object", "int32", "vec4", "matrix", "int64", "accessor", "null", "bool"};
    unsigned k = v->kind & 0xFFFFFF;
    return k < sizeof names / sizeof *names ? names[k] : "unknown";
}
void gm_op_error(const char *op, const YYRValue *a, const YYRValue *b) {
    YYError("cannot use %s with these values: %s and %s", op, kind(a), kind(b));
}

int64_t gm_alldiv(int64_t a, int64_t b) { return b == -1 ? (int64_t)(0 - (uint64_t)a) : a / b; }
int64_t gm_allrem(int64_t a, int64_t b) { return b == -1 ? 0 : a % b; }

// Android kills the process instead of unloading the library: nothing to run at exit.
int gm_atexit(void *) { return 0; }

// Function-local statics. The game takes the fast path when the guard is not above the epoch, which
// build_obj32.py fixes at 0x80000001. GML runs on one thread, so no lock is needed.
void gm_static_begin(int32_t *guard) { if (*guard == 0) *guard = -1; }
void gm_static_end(int32_t *guard) { *guard = INT32_MIN + 1; }

void gm_missing(const char *name) {
    __android_log_print(ANDROID_LOG_FATAL, "gmport", "not translated: %s", name);
    abort();
}
}

// Script errors. The engine throws YYGMLException and catches it itself around every event, but translated code has
// no unwind tables, so the search stops there and std::terminate runs. Do then what the engine's own catch does:
// YYCatchGMLException logs the text, shows it to the player and exits. The game's own try blocks (4, of which one is
// reachable, in snap_from_json) are skipped by this; that one only calls show_error, which ends the same way.
void YYCatchGMLException(const YYGMLException &e);

[[noreturn]] static void gm_error() {
    static bool again;
    if (!again) {
        again = true;
        int n = 0;
        for (SYYStackTrace *s = SYYStackTrace::s_pStart; s && n < 24; s = s->next, n++)
            __android_log_print(ANDROID_LOG_ERROR, "gmport", "error in %s, line %d", s->name ? s->name : "?", s->line);
        try {
            throw;                               // the exception being handled; caught two lines below
        } catch (const YYGMLException &e) {
            __android_log_print(ANDROID_LOG_ERROR, "gmport", "script error, handing it to the engine");
            YYCatchGMLException(e);
        } catch (...) {
            __android_log_print(ANDROID_LOG_ERROR, "gmport", "a C++ exception that is not a script error");
        }
    }
    abort();
}

static const char *renamed(const char *s) {              // two entries of the list of resolutions (gm_aspect32.cpp)
    if (!strcmp(s, "1440x900")) return "1440x1080 (4:3)";
    if (!strcmp(s, "1600x900")) return "1280x960 (4:3)";
    return s;
}

// Button pictures. The game has three sets: s_controls_gui (Xbox), s_controls_gui2 (PlayStation) and s_controls_gui3
// (Nintendo), but takes the third only when global.version is "switch", which changes much more than pictures. So the
// texts by which it names the first set are exchanged for another set's. The frames have the same order in all three.
static const char *const sets[][3] = {
    {"s_controls_gui", "s_controls_gui2", "s_controls_gui3"},
    {"[s_controls_gui,0][s_controls_gui,1][s_controls_gui,2][s_controls_gui,3]",
     "[s_controls_gui2,0][s_controls_gui2,1][s_controls_gui2,2][s_controls_gui2,3]",
     "[s_controls_gui3,0][s_controls_gui3,1][s_controls_gui3,2][s_controls_gui3,3]"}};

void gm_prompts(int kind) {                              // 0 Xbox, 1 PlayStation, 2 Nintendo; between two steps only
    static YYRValue text[2][3];                          // each keeps its text for good, so the game's constants can share it
    static bool made;
    for (int i = 0; i < 6 && !made; i++) YYSetString(&text[i / 3][i % 3], sets[i / 3][i % 3]);
    made = true;
    for (int i = 0; i < gm_game.strings; i++)
        for (int k = 0; k < 2; k++)
            if (!strcmp(gm_game.text[i].text, sets[k][0])) *gm_game.text[i].value = text[k][kind];
}

void gm_aspect_start(void *table, int count);    // gm_aspect32.cpp

void InitLLVM(SLLVMVars *v) {
    gm_aspect_start(gm_game.gml, gm_game.functions);
    std::set_terminate(gm_error);
    for (int i = 0; i < gm_game.strings; i++) YYSetString(gm_game.text[i].value, renamed(gm_game.text[i].text));
    v->wad = nullptr;
    v->wad_length = gm_game.wad_length;
    v->globals = v->instances = gm_game.variables;
    v->functions = gm_game.functions;
    v->vars = gm_game.vars;
    v->funcs = gm_game.funcs;
    v->gml = gm_game.gml;
    v->trace = &SYYStackTrace::s_pStart;
}
