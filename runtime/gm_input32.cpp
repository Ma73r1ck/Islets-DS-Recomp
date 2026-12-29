// Several controllers at once. The game takes the buttons as the device sends them (by position) and listens to one
// controller, oKeyControl.gp_slot. By itself it looks for another one only after a connection, and to none after any
// controller is unplugged. Here the one in use is the one last touched, and the button pictures follow it.
#include <math.h>
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "gmport", "pads: " __VA_ARGS__)
#include "gm_engine32.h"

void gm_prompts(int kind);                               // gm_rt.cpp

#ifdef GM_ERROR_TEST
void YYError(const char *, ...);                         // test app only: a script error after about ten seconds of the menu
extern "C" int __real__Z23TranslateGamepadButtonMii(int pad, int id);
extern "C" int __wrap__Z23TranslateGamepadButtonMii(int pad, int id) {
    static int calls;
    if (++calls == 5000) YYError("gmport test: this error was raised on purpose");
    return __real__Z23TranslateGamepadButtonMii(pad, id);
}
#endif

namespace {
Fn how_many("gamepad_get_device_count"), is_there("gamepad_is_connected"), pressed("gamepad_button_check_pressed"),
    stick("gamepad_axis_value"), guid("gamepad_get_guid"), set_of("variable_instance_set");
const int MOST = 32;
bool tilted[MOST];

bool touched(int pad) {                                  // a button went down or a stick left the middle in this step
    bool yes = false, far = false;
    for (int b = 32769; b <= 32784 && !yes; b++) yes = pressed(V(pad), V(b)).number() > 0.5;    // gp_face1 to gp_padr
    for (int a = 32785; a <= 32788; a++) far = far || fabs(stick(V(pad), V(a)).number()) > 0.6;  // both sticks
    if (far && !tilted[pad]) yes = true;
    tilted[pad] = far;
    return yes;
}

// Pads.java starts the controller's description with its vendor, "054c...", and the engine makes the GUID of the
// description's first letters, each as two hex digits.
int kind_of(int pad) {
    Val g = guid(V(pad));
    return !strncmp(g.text(), "30353463", 8) ? 1 : !strncmp(g.text(), "30353765", 8) ? 2 : 0;    // "054c" Sony, "057e" Nintendo
}
}

extern "C" void gm_pads_step() {                            // at the start of every step, from gm_bottom32.cpp
    static int now = -1, shown = 0;
    int n = static_cast<int>(how_many().number()), used = -1, first = -1;
    bool still = false;
    for (int i = 0; i < n && i < MOST; i++) {
        if (is_there(V(i)).number() < 0.5) { tilted[i] = false; continue; }
        if (first < 0) first = i;
        if (i == now) still = true;
        if (touched(i)) used = i;
    }
    if (used >= 0) {
        static int object = static_cast<int>(asset_get_index(V("oKeyControl")).number(-1));
        Val who = instance_find(V(object), V(0));
        if (object >= 0 && who.number(-4) >= 0) {
            Val had = variable_instance_get(who, V("gp_slot"));
            if (!had.nothing() && had.number(-1) != used) {
                set_of(who, V("gp_slot"), V(used));
                LOG("the game listens to %d now, before %d", used, static_cast<int>(had.number(-1)));
            }
        }
    }
    int next = used >= 0 ? used : still ? now : first;
    if (next < 0 || next == now) return;
    now = next;
    int kind = kind_of(now);
    LOG("%d is in use, pictures %d", now, kind);
    if (kind != shown) gm_prompts(shown = kind);
}
