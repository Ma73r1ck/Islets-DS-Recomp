// Face buttons by position. The AYN Thor in its Nintendo layout sends the printed letters (B bottom,
// A right, Y left, X top), while the game means gp_face1 bottom, gp_face2 right, gp_face3 left and
// gp_face4 top. Swap them in pairs, so jump (gp_face1) is the bottom button.
// Linked with -Wl,--wrap (link32.ps1). With an Xbox layout this swap would be wrong: the launcher's
// setting for it is the file files/xbox.on, which also decides the prompts (gm_rt.cpp).
#include <stdio.h>
#include <string.h>
#include <unistd.h>

bool gm_xbox() {
    static const bool on = [] {
        char app[128] = "", path[192];
        if (FILE *f = fopen("/proc/self/cmdline", "r")) { app[fread(app, 1, sizeof app - 1, f)] = 0; fclose(f); }
        app[strcspn(app, ":")] = 0;              // the game's process is called <package>:game
        snprintf(path, sizeof path, "/data/data/%s/files/xbox.on", app);
        return !access(path, F_OK);
    }();
    return on;
}

#ifdef GM_ERROR_TEST
void YYError(const char *, ...);                 // test app only: a script error after about ten seconds of the menu
#endif

extern "C" {

int __real__Z23TranslateGamepadButtonMii(int pad, int id);

int __wrap__Z23TranslateGamepadButtonMii(int pad, int id) {
#ifdef GM_ERROR_TEST
    static int calls;
    if (++calls == 5000) YYError("gmport test: this error was raised on purpose");
#endif
    if (!gm_xbox()) switch (id) {
        case 32769: id = 32770; break;
        case 32770: id = 32769; break;
        case 32771: id = 32772; break;
        case 32772: id = 32771; break;
    }
    return __real__Z23TranslateGamepadButtonMii(pad, id);
}

}
