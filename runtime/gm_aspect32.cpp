// The picture 4:3, chosen in the game's own list of resolutions.
//
// The game shows 1920x1080 of its world and lays its interface out for the same size. Here the window is 4:3
// (gmport.Shape), the world is seen 1440 high around the same middle, and the interface keeps its 16:9 in the middle.
// The game's camera is not touched: only the engine's matrix is changed while a room is drawn. What must cover
// everything, fades and darkness, is made higher; health and the area's name go to the real top edge; where a room
// ends, there is black.
#include <jni.h>
#include <math.h>
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "gmport", "picture: " __VA_ARGS__)
#include "gm_engine32.h"

extern int g_ApplicationSurface, g_ApplicationWidth, g_ApplicationHeight, g_DeviceWidth, g_DeviceHeight;
extern bool g_InGUI_Zone, g_GUI_Maximise;
bool GV_RoomHeight(CInstance *, int, RValue *);
bool GV_Room(CInstance *, int, RValue *);
struct yyMatrix { float m[16]; };
struct CCamera {
    void BuildView();
    yyMatrix GetProjMat(); yyMatrix GetViewMat(); void SetProjMat(yyMatrix &);
    float GetViewWidth(); float GetViewHeight(); float GetViewY(); void SetViewHeight(float); void SetViewY(float);
};
struct GmlFunction { const char *name; void *f; void *var; };

namespace {
const float EDGE = 180;                                  // what is added above and below, in the interface's units
bool on;                                                 // the picture is 4:3 now
volatile int wish;                                       // for Java: 0 not known yet, 1 as the game was made, 2 4:3, 3 4:3 at 1280x960
int control = -1;                                        // the object o_Persistent_Game_Control

// ---- the choice ----
// The list has four sizes, fixed in the game's code. The second one, "1440x900" by name and 1366x768 in fact, and the
// third, 1600x900, stand for 4:3; gm_rt.cpp gives them their names. The game keeps the choice in its settings.
void choose() {
    static int tick, same, last;
    if (++tick % 4) return;
    double w = global("res_width").number(), h = global("res_height").number();
    int now = w < 320 || h < 180 ? 0 : fabs(w - 1366) < 1 && fabs(h - 768) < 1 ? 2 : fabs(w - 1600) < 1 && fabs(h - 900) < 1 ? 3 : 1;
    same = now == last ? same + 1 : 0;
    last = now;
    if (!now || now == wish || same < (tick < 1200 ? 45 : 1)) return;   // at the start the settings are not read yet
    LOG("%.0fx%.0f is chosen, so %s", w, h, now == 1 ? "16:9" : now == 2 ? "4:3" : "4:3 at 1280x960");
    wish = now;
}

// ---- the world ----
double view_w = 1920, view_h = 1080;                     // the game's view, larger or smaller when it zooms
double top_gap, low_gap;                                 // how much of the picture lies outside the room, in interface units
bool drawn;                                              // those parts are covered already in this frame
CCamera *changed;
yyMatrix old_proj;
float old_y, old_h;

// The title is painted far beyond its room, and its name stands partly there.
bool title() {
    static double menu = asset_get_index(V("rm_Menu")).number(-1);
    RValue r{}; GV_Room(nullptr, 0x80000000, &r);
    return menu >= 0 && r.real == menu;
}
double room_height() { RValue r{}; GV_RoomHeight(nullptr, 0x80000000, &r); return r.real; }
// The top of the higher view for the game's own top. The game stops its camera at the edge of the room, so there the
// added part would lie outside: the view is moved back in, unless the room is too low for it.
double higher_top(double top, double h) {
    double room = room_height(), t = top - h / 6;
    return room < h * 4 / 3 - 1 ? t : fmax(0, fmin(room - h * 4 / 3, t));
}
void gaps(double top, double h) {                        // of the higher view; h: the game's own height
    double k = 1080 / h;
    top_gap = -top * k; low_gap = (top + h * 4 / 3 - room_height()) * k;
    if (title()) top_gap = low_gap = 0;
    drawn = false;
}
void restore() {
    if (!changed) return;
    changed->SetProjMat(old_proj); changed->SetViewY(old_y); changed->SetViewHeight(old_h);
    changed = nullptr;
}

// ---- the interface ----
double lift;                                             // how far up it is moved now
int aside;                                               // surfaces set as the target meanwhile
void raise_by(double by) { matrix_set(V(2), matrix_build(V(0), V(-by), V(0), V(0), V(0), V(0), V(1), V(1), V(1))); }

typedef void (*Event)(CInstance *, CInstance *);
const char *const watched[] = {"gml_Object_o_Persistent_Game_Control_Draw_64", "gml_Object_o_Persistent_Game_Control_Draw_74", "gml_Object_o_minimap_Draw_64",
    "gml_Object_o_double_beam_Create_0"};
enum { COUNT = sizeof watched / sizeof *watched, MINIMAP = 2, BEAM = 3 };
Event original[COUNT];

bool paused() {
    Val c = instance_find(V(control), V(0));
    if (c.number(-1) < 0) return false;
    for (const char *n : {"pause", "map_pause", "tel_pause"}) {
        Val v = variable_instance_get(c, V(n));
        if (v.nothing()) v = global(n);
        if (v.number() > 0) return true;
    }
    return false;
}
// The pause menu and the map, drawn by the same events, stay in the middle. The way takes a quarter of a second.
void lifted(int which, CInstance *a, CInstance *b) {
    static double up = 1;
    CInstance *before = self_;
    self_ = a;
    if (which == 0) up = fmin(1, fmax(0, up + (paused() ? -1 : 1) / 15.0));
    lift = EDGE * up * up * (3 - 2 * up) * (which == MINIMAP ? -1 : 1);
    raise_by(lift);
    original[which](a, b);
    self_ = a;
    raise_by(0);
    lift = 0; aside = 0;
    self_ = before;
}
template <int I> void watch(CInstance *a, CInstance *b) {
    if (I == BEAM) {                                     // its length is counted from the chosen height
        double h = global("res_height").number();
        if (wish > 1) variable_global_set(V("res_height"), V(1080));
        original[I](a, b);
        if (wish > 1) variable_global_set(V("res_height"), V(h));
    } else if (on) lifted(I, a, b);
    else original[I](a, b);
}
constexpr Event replacement[COUNT] = {watch<0>, watch<1>, watch<2>, watch<3>};

bool higher(float &b, float &d) {                        // from edge to edge: over the added parts too
    if (b > d) { float t = b; b = d; d = t; }
    bool up = b <= 0, down = d >= 1079;
    if (up) b -= 2 * EDGE + 4;
    if (down) d += 2 * EDGE + 4;
    return up || down;
}
bool whole(float a, float c) { return on && g_InGUI_Zone && !aside && fmin(a, c) <= 0 && fmax(a, c) >= 1919; }

// ---- functions of the engine that are changed ----
Builtin real_x, real_y, real_xscale, real_yscale, real_size, real_capture, real_colour, real_gui_w, real_gui_h;
int picture = -1;                                        // the game's picture behind its pause menu
float picture_size = 1;                                  // units of the interface for one of its points
bool picture_high;                                       // taken while 4:3; the size can be changed under the menu
double num(const RValue &v) { return static_cast<const Val &>(v).number(); }
void one(Builtin f, RValue &r, CInstance *s, CInstance *o, int n, RValue *a, double add, double times) {
    RValue b[2] = {a[0], a[1]};
    if (on && n == 2) { b[1].real = num(a[1]) * times + add; b[1].kind = 0; }
    f(r, s, o, n, n == 2 ? b : a);
}
// Only the camera moves layers and stretches backgrounds: far ones that always fill its view.
void layer_x(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) { one(real_x, r, s, o, n, a, -view_w / 6, 1); }
void layer_y(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) { one(real_y, r, s, o, n, a, n == 2 ? higher_top(num(a[1]), view_h) - num(a[1]) : 0, 1); }
void layer_xscale(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) { one(real_xscale, r, s, o, n, a, 0, 4 / 3.0); }
void layer_yscale(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) { one(real_yscale, r, s, o, n, a, 0, 4 / 3.0); }
void view_size(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) {
    if (n == 3 && num(a[1]) > 1 && num(a[2]) > 1) { view_w = num(a[1]); view_h = num(a[2]); }
    real_size(r, s, o, n, a);
}
void capture(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) {
    bool all = n > 0 && num(a[0]) == g_ApplicationSurface;
    real_capture(r, s, o, n, a);
    int id = static_cast<int>(num(r));
    if (all) { picture = id; picture_high = on; picture_size = 1920.0f / static_cast<float>(g_ApplicationWidth); } else if (picture == id) picture = -1;
}
void colour_box(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) {
    if (n == 9 && whole(static_cast<float>(num(a[0])), static_cast<float>(num(a[2]))) && num(a[8]) < 0.5) {
        RValue b[9];
        for (int i = 0; i < 9; i++) b[i] = a[i];
        float y = static_cast<float>(num(a[1])), z = static_cast<float>(num(a[3]));
        if (y <= z && higher(y, z)) { b[1].real = y; b[3].real = z; b[1].kind = b[3].kind = 0; }
        real_colour(r, s, o, n, b);
    } else real_colour(r, s, o, n, a);
}
void gui_w(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) { real_gui_w(r, s, o, n, a); if (on) { r.real = 1920; r.kind = 0; } }
void gui_h(RValue &r, CInstance *s, CInstance *o, int n, RValue *a) { real_gui_h(r, s, o, n, a); if (on) { r.real = 1080; r.kind = 0; } }
}

extern "C" {
void real_add(const char *, Builtin, int, bool) __asm__("__real__Z12Function_AddPKcPFvR6RValueP9CInstanceS4_iPS1_Eib");
void wrap_add(const char *, Builtin, int, bool) __asm__("__wrap__Z12Function_AddPKcPFvR6RValueP9CInstanceS4_iPS1_Eib");
void wrap_add(const char *name, Builtin f, int n, bool b) {
    static const struct { const char *n; Builtin *keep, mine; } list[] = {
        {"layer_x", &real_x, layer_x}, {"layer_y", &real_y, layer_y}, {"layer_background_xscale", &real_xscale, layer_xscale}, {"layer_background_yscale", &real_yscale, layer_yscale},
        {"camera_set_view_size", &real_size, view_size}, {"sprite_create_from_surface", &real_capture, capture},
        {"draw_rectangle_color", &real_colour, colour_box}, {"draw_rectangle_colour", &real_colour, colour_box},
        {"display_get_gui_width", &real_gui_w, gui_w}, {"display_get_gui_height", &real_gui_h, gui_h}};
    for (auto &l : list) if (!strcmp(name, l.n)) { *l.keep = f; f = l.mine; break; }
    real_add(name, f, n, b);
}

void real_begin(CCamera *) __asm__("__real__ZN7CCamera5BeginEv");
void wrap_begin(CCamera *) __asm__("__wrap__ZN7CCamera5BeginEv");
void wrap_begin(CCamera *c) {
    real_begin(c);
    restore();
    if (!on) return;
    // the game may have changed the size after the matrices: the engine would build them anew only later
    if (reinterpret_cast<unsigned char *>(c)[0x1e5]) c->BuildView();
    yyMatrix p = old_proj = c->GetProjMat(), v = c->GetViewMat();
    if (p.m[11] != 0 || p.m[5] == 0 || v.m[5] == 0) return;    // not a flat view
    double h = fabs(2 / p.m[5]);
    old_y = c->GetViewY(); old_h = c->GetViewHeight();
    double top = -v.m[13] / v.m[5] - h / 2, fresh = higher_top(top, h);
    for (int i = 1; i < 16; i += 4) p.m[i] *= 0.75f;
    p.m[13] -= static_cast<float>((fresh - (top - h / 6)) * v.m[5]) * p.m[5];
    c->SetProjMat(p);
    c->SetViewY(old_y + static_cast<float>(fresh - top)); c->SetViewHeight(old_h * 4 / 3);   // the game's waves in the air ask for them
    changed = c;
    gaps(fresh, h);
}
void real_end(CCamera *) __asm__("__real__ZN7CCamera3EndEv");
void wrap_end(CCamera *) __asm__("__wrap__ZN7CCamera3EndEv");
void wrap_end(CCamera *c) { restore(); real_end(c); }

// Rooms without a camera, the title and the story's pages: seen from their corner, as large as the picture is.
void real_update(float, float, float, float, float, CCamera *) __asm__("__real__Z12UpdateCamerafffffP7CCamera");
void wrap_update(float, float, float, float, float, CCamera *) __asm__("__wrap__Z12UpdateCamerafffffP7CCamera");
void wrap_update(float x, float y, float w, float h, float turn, CCamera *c) {
    if (on && w == static_cast<float>(g_ApplicationWidth) && h == static_cast<float>(g_ApplicationHeight)) { y -= EDGE; w = 1920; h = 1440; gaps(y, 1080); }
    real_update(x, y, w, h, turn, c);
}

void real_box(float, float, float, float, bool) __asm__("__real__Z20YYGML_draw_rectangleffffb");
void wrap_box(float, float, float, float, bool) __asm__("__wrap__Z20YYGML_draw_rectangleffffb");
void wrap_box(float a, float b, float c, float d, bool line) {
    if (!line && whole(a, c)) higher(b, d);
    real_box(a, b, c, d, line);
}

void real_sprite(CInstance *, int, int, float, float, float, float, float, int, float) __asm__("__real__Z21YYGML_draw_sprite_extP9CInstanceiifffffif");
void wrap_sprite(CInstance *, int, int, float, float, float, float, float, int, float) __asm__("__wrap__Z21YYGML_draw_sprite_extP9CInstanceiifffffif");
void wrap_sprite(CInstance *s, int n, int i, float x, float y, float kx, float ky, float turn, int colour, float alpha) {
    if ((on || picture_high) && g_InGUI_Zone && n == picture && n >= 0 && x == 0 && y == 0) { y = static_cast<float>(lift) - (picture_high ? EDGE : 0); kx *= picture_size; ky *= picture_size; }
    real_sprite(s, n, i, x, y, kx, ky, turn, colour, alpha);
}

// What is drawn aside, into a surface, is not lifted.
void real_target(int) __asm__("__real__Z24YYGML_surface_set_targeti");
void wrap_target(int) __asm__("__wrap__Z24YYGML_surface_set_targeti");
void wrap_target(int s) {
    real_target(s);
    if (on && g_InGUI_Zone && !aside++ && lift != 0) raise_by(0);
}
void real_untarget() __asm__("__real__Z26YYGML_surface_reset_targetv");
void wrap_untarget() __asm__("__wrap__Z26YYGML_surface_reset_targetv");
void wrap_untarget() {
    real_untarget();
    if (on && g_InGUI_Zone && aside && !--aside && lift != 0) raise_by(lift);
}

// Before the first piece of the interface: black where the room ends.
void real_event(CInstance *, CInstance *, int, int) __asm__("__real__Z13Perform_EventP9CInstanceS0_ii");
void wrap_event(CInstance *, CInstance *, int, int) __asm__("__wrap__Z13Perform_EventP9CInstanceS0_ii");
void wrap_event(CInstance *a, CInstance *b, int type, int sub) {
    if (on && !drawn && type == 8 && g_InGUI_Zone) {
        drawn = true; aside = 0;
        if (top_gap > 0.5 || low_gap > 0.5) {
            CInstance *before = self_;
            self_ = a;
            Val colour = draw_get_colour(), alpha = draw_get_alpha();
            draw_set_colour(V(0)); draw_set_alpha(V(1));
            if (top_gap > 0.5) real_box(-4, -EDGE - 4, 1924, static_cast<float>(top_gap) - EDGE - 1, false);
            if (low_gap > 0.5) real_box(-4, static_cast<float>(1080 + EDGE - low_gap), 1924, 1080 + EDGE + 4, false);
            draw_set_colour(colour); draw_set_alpha(alpha);
            self_ = before;
        }
    }
    real_event(a, b, type, sub);
}

JNIEXPORT jint JNICALL Java_gmport_Shape_wanted(JNIEnv *, jclass) { return wish; }

void gm_aspect_step() {                                  // at the start of every step, from gm_bottom32.cpp
    static bool ever, first = true;
    restore();
    self_ = nullptr;
    if (first) { first = false; control = static_cast<int>(asset_get_index(V("o_Persistent_Game_Control")).number(-1)); }
    choose();
    int w = g_DeviceWidth, h = g_DeviceHeight;
    if (w < 100 || h < 100) return;
    bool now = wish != 1 && fabs(static_cast<double>(w) / h - 4 / 3.0) < 0.02;
    if (now != on) {
        on = now; ever = true;
        LOG("%dx%d, %s", w, h, on ? "4:3" : "16:9");
        if (!on) g_GUI_Maximise = false;
    }
    if (!ever) return;
    if (on) display_set_gui_maximise(V(w / 1920.0), V(w / 1920.0), V(0), V((h - w * 0.5625) / 2));
    // One point of the picture for one of the world, or as few as were chosen. The engine makes the picture anew together with the window.
    Val s(g_ApplicationSurface);
    bool small = wish == 3 || (!wish && h <= 960);
    int want_w = !on ? w : small ? 1280 : 1920, want_h = !on ? h : small ? 960 : 1440;
    if (surface_exists(s).number() > 0.5 && (surface_get_width(s).number() != want_w || surface_get_height(s).number() != want_h)) surface_resize(s, V(want_w), V(want_h));
}
}

// Events that are watched, put in place of the game's own before the engine looks them up (gm_rt.cpp).
void gm_aspect_start(void *table, int count) {
    GmlFunction *g = static_cast<GmlFunction *>(table);
    int done = 0;
    for (int i = 0; i < count; i++) for (int k = 0; k < COUNT; k++) if (g[i].name && !strcmp(g[i].name, watched[k])) {
        original[k] = reinterpret_cast<Event>(g[i].f);
        g[i].f = reinterpret_cast<void *>(replacement[k]);
        done++;
    }
    LOG("watching %d of %d events", done, COUNT);
}
