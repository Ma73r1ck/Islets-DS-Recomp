// The second screen: the island's map with the player's place, always, and the page "Stats" (Parameters) of the
// game's pause menu. The window and its touches come from gmport.BottomScreen (Java).
//
// Nothing of the game is created, moved or changed. The map is drawn from the game's own pictures by the rule of
// gml_Object_oMapDraw_fromscript_Draw_0: a cell of s_mapzoom_<island> is shown once its place in the ds_map
// global.map_system holds something else than '0'. The only game functions run here are stat_refresh,
// update_abilities and translate, which the game itself runs when it is paused: they fill the texts of that page.
// Translated game code has no unwind tables, so a script error inside those three would end the game; errors of the
// engine's own functions are caught here and cost a picture.
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <math.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <initializer_list>
#include <mutex>
#include <string>
#include <vector>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "gmport", "second screen: " __VA_ARGS__)

// ---- the engine's functions by name; game thread only ----
struct CInstance;
struct RValue { union { double real; void *ptr; long long i64; int i32; }; int flags, kind; };
bool Code_Function_Find(const char *, int *);
void Code_Function_GET_the_function(int, const char **, void **, int *);
void YYCreateString(RValue *, const char *);
CInstance *YYGML_FindInstance(int);
struct YYRValue : RValue {};
YYRValue &YYGML_CallMethod(CInstance *, CInstance *, YYRValue &, int, const YYRValue &, YYRValue **);
bool GV_CurrentTime(CInstance *, int, RValue *);         // the variable current_time
class Graphics { public: static void Flush(); };
extern "C" void gm_free_rvalue(RValue *);                // gm_rt.cpp

namespace {
struct Val : RValue {                                    // owns its text or array
    Val() { i64 = 0; flags = 0; kind = 5; }
    Val(double v) { real = v; flags = 0; kind = 0; }
    Val(int v) : Val(static_cast<double>(v)) {}
    Val(const char *s) : Val() { YYCreateString(this, s); }
    Val(Val &&o) { static_cast<RValue &>(*this) = o; o.kind = 5; o.i64 = 0; }
    Val &operator=(Val &&o) { if (this != &o) { drop(); static_cast<RValue &>(*this) = o; o.kind = 5; o.i64 = 0; } return *this; }
    Val(const Val &) = delete;
    ~Val() { drop(); }
    void drop() { int k = kind & 0xFFFFFF; if (k == 1 || k == 2) gm_free_rvalue(this); kind = 5; i64 = 0; }
    int type() const { return kind & 0xFFFFFF; }
    bool is_text() const { return type() == 1 && ptr; }
    bool is_array() const { return type() == 2; }
    bool nothing() const { return type() == 5 || type() == 12; }
    const char *text() const { return is_text() && *static_cast<const char **>(ptr) ? *static_cast<const char **>(ptr) : ""; }
    double number(double other = 0) const {
        switch (type()) {
            case 0: case 13: return real;
            case 7: return i32;
            case 10: return static_cast<double>(i64);
            case 15: return static_cast<double>(i64 & 0xFFFFFFFF);
            default: return other;
        }
    }
};
typedef void (*Builtin)(RValue &, CInstance *, CInstance *, int, RValue *);
CInstance *self_;                                        // whom the functions run for: o_Persistent_Game_Control

struct Fn {                                              // one engine function, found on first use
    const char *name; Builtin f = nullptr; bool looked = false;
    explicit Fn(const char *n) : name(n) {}
    template <class... A> Val operator()(A &&...a) {
        if (!looked) {
            looked = true;
            int id = -1, n = 0; const char *s = nullptr; void *p = nullptr;
            if (Code_Function_Find(name, &id) && id >= 0) { Code_Function_GET_the_function(id, &s, &p, &n); f = reinterpret_cast<Builtin>(p); }
            if (!f) LOG("the engine has no %s", name);
        }
        Val r;
        RValue v[sizeof...(a) + 1] = {static_cast<const RValue &>(a)...};   // borrowed: a keeps them
        if (f) f(r, self_, self_, sizeof...(a), v);
        return r;
    }
};
#define FN(n) static Fn n(#n);
FN(asset_get_index) FN(instance_find) FN(instance_exists) FN(variable_global_get) FN(variable_instance_get) FN(variable_struct_get)
FN(array_get) FN(array_length) FN(ds_exists) FN(ds_map_find_first) FN(ds_map_find_next) FN(ds_map_find_value) FN(script_execute)
FN(surface_create) FN(surface_exists) FN(surface_free) FN(surface_set_target) FN(surface_reset_target) FN(surface_get_target)
FN(draw_clear_alpha) FN(draw_surface_ext) FN(draw_sprite_ext) FN(draw_sprite_part_ext) FN(draw_rectangle)
FN(draw_text_transformed) FN(draw_text_ext_transformed) FN(string_width) FN(string_height_ext)
FN(draw_set_font) FN(draw_get_font) FN(draw_set_colour) FN(draw_get_colour) FN(draw_set_alpha) FN(draw_get_alpha)
FN(draw_set_halign) FN(draw_get_halign) FN(draw_set_valign) FN(draw_get_valign)
FN(gpu_get_texfilter) FN(gpu_set_texfilter) FN(gpu_get_blendmode_src) FN(gpu_get_blendmode_dest) FN(gpu_set_blendmode_ext)
FN(sprite_get_width) FN(sprite_get_height) FN(sprite_get_xoffset) FN(sprite_get_yoffset)
#undef FN
typedef Val V;
Val global(const char *n) { return variable_global_get(V(n)); }

// ---- the window ----
struct Touch { int action, id; float x, y; };            // 0 down, 1 move, 2 up, 3 all gone
std::mutex lock;
ANativeWindow *window;                                   // the newest from Java
int serial, used = -1;                                   // its number; the one the EGL surface was made for
Touch queue_[128];
int queued;
EGLSurface surface = EGL_NO_SURFACE;
int width, height;
typedef void (*Blit)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum);
Blit blit;                                               // OpenGL ES 3, which this app does not demand

bool ready() {
    std::lock_guard<std::mutex> g(lock);
    if (used == serial) return surface != EGL_NO_SURFACE;
    EGLDisplay d = eglGetCurrentDisplay();
    if (surface != EGL_NO_SURFACE) eglDestroySurface(d, surface);
    surface = EGL_NO_SURFACE;
    used = serial;
    if (!window) return false;
    if (!blit) {
        const char *v = reinterpret_cast<const char *>(glGetString(GL_VERSION));
        if (v && !strncmp(v, "OpenGL ES 3", 11)) blit = reinterpret_cast<Blit>(eglGetProcAddress("glBlitFramebuffer"));
        if (!blit) { LOG("not without OpenGL ES 3 (%s)", v ? v : "?"); return false; }
    }
    EGLint id = 0, n = 0;
    EGLConfig c;
    eglQueryContext(d, eglGetCurrentContext(), EGL_CONFIG_ID, &id);
    const EGLint want[] = {EGL_CONFIG_ID, id, EGL_NONE};
    if (eglChooseConfig(d, want, &c, 1, &n) && n) surface = eglCreateWindowSurface(d, c, window, nullptr);
    width = ANativeWindow_getWidth(window);
    height = ANativeWindow_getHeight(window);
    LOG("%dx%d, %s, %x", width, height, surface == EGL_NO_SURFACE ? "failed" : "ready", eglGetError());
    return surface != EGL_NO_SURFACE && width > 0 && height > 0;
}

void present(unsigned fbo, int w, int h) {
    EGLDisplay d = eglGetCurrentDisplay();
    EGLContext c = eglGetCurrentContext();
    EGLSurface draw = eglGetCurrentSurface(EGL_DRAW), read = eglGetCurrentSurface(EGL_READ);
    const GLenum READ = 0x8CA8, DRAW = 0x8CA9, READ_NOW = 0x8CAA, DRAW_NOW = 0x8CA6;
    GLint od = 0, or_ = 0;
    glGetIntegerv(DRAW_NOW, &od);
    glGetIntegerv(READ_NOW, &or_);
    GLboolean cut = glIsEnabled(GL_SCISSOR_TEST);
    if (!eglMakeCurrent(d, surface, surface, c)) {
        LOG("lost, %x", eglGetError());
        eglMakeCurrent(d, draw, read, c);
        std::lock_guard<std::mutex> g(lock);
        eglDestroySurface(d, surface);
        surface = EGL_NO_SURFACE;
        return;
    }
    eglSwapInterval(d, 0);                               // the game never waits for this screen
    glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(READ, fbo);
    glBindFramebuffer(DRAW, 0);
    blit(0, 0, w, h, 0, height, width, 0, GL_COLOR_BUFFER_BIT, GL_LINEAR);
    eglSwapBuffers(d, surface);
    eglMakeCurrent(d, draw, read, c);
    glBindFramebuffer(DRAW, od);
    glBindFramebuffer(READ, or_);
    if (cut) glEnable(GL_SCISSOR_TEST);
}

// ---- pictures ----
const double WHITE = 0xFFFFFF, SAND = 0xB5E3FF, GREY = 0x9A8C80, BACK = 0x1E140C, BAR = 0x2E2014;   // BGR, as the game has colours
const int HEAD = 84, TABS = 116, CELL = 48, SIDE = 1440;            // the map's pictures are 30 by 30 cells
double ms() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1e3 + t.tv_nsec / 1e6; }

struct Art {                                             // a picture of the game's, placed by its middle
    const char *name; int id = -2; double w = 1, h = 1, ox = 0, oy = 0;
    explicit Art(const char *n) : name(n) {}
    bool find() {
        if (id == -2) {
            id = static_cast<int>(asset_get_index(V(name)).number(-1));
            if (id >= 0) {
                w = sprite_get_width(V(id)).number(1); h = sprite_get_height(V(id)).number(1);
                ox = sprite_get_xoffset(V(id)).number(); oy = sprite_get_yoffset(V(id)).number();
            } else LOG("no picture %s", name);
        }
        return id >= 0;
    }
    void draw(double x, double y, double k, double alpha = 1, double turn = 0) {
        if (!find()) return;
        if (turn == 0) { x += (ox - w / 2) * k; y += (oy - h / 2) * k; }   // turning ones have their origin in the middle
        draw_sprite_ext(V(id), V(0), V(x), V(y), V(k), V(k), V(turn), V(WHITE), V(alpha));
    }
};
Art a_player("s_player_icon_mapl"), a_ring("s_player_icon_mapl2"), a_gate("s_tel_icon"), a_map("s_map_icon"), a_logo("s_logo"), a_up("s_up_icon_big"),
    a_coin("s_currency_icon"), a_gear("s_gearicon_outline"), a_found("s_optup"), a_clock("s_clock_icon");

struct Surface {
    Val id; int w = 0, h = 0;
    bool alive() { return w && surface_exists(id).number() > 0.5; }
    bool want(int nw, int nh) {                          // true: it is new and empty
        if (alive() && w == nw && h == nh) return false;
        if (alive()) surface_free(id);
        id = surface_create(V(nw), V(nh)); w = nw; h = nh;
        return true;
    }
} page, chart;

int target_depth;
void begin(Surface &s) { surface_set_target(s.id); target_depth++; }
void end() { surface_reset_target(); target_depth--; }

struct State {                                           // the game's drawing settings, put back at the end
    Val font = draw_get_font(), colour = draw_get_colour(), alpha = draw_get_alpha(), h = draw_get_halign(), v = draw_get_valign(),
        filter = gpu_get_texfilter(), src = gpu_get_blendmode_src(), dst = gpu_get_blendmode_dest();
    State() { gpu_set_texfilter(V(1)); gpu_set_blendmode_ext(V(5), V(6)); draw_set_alpha(V(1)); draw_set_colour(V(WHITE)); }
    ~State() {
        try {
            while (target_depth > 0) end();              // after an error in the middle
            draw_set_font(font); draw_set_colour(colour); draw_set_alpha(alpha); draw_set_halign(h); draw_set_valign(v);
            gpu_set_texfilter(filter); gpu_set_blendmode_ext(src, dst);
        } catch (...) { target_depth = 0; }
    }
};

// ---- texts ----
std::string plain(const char *s) {                       // without the marks of the game's text effects, [like this]
    std::string r;
    for (; *s; s++) {
        if (*s == '[') { const char *e = strchr(s, ']'); if (e) { s = e; continue; } }
        r += *s;
    }
    size_t a = r.find_first_not_of(" \n\r"), b = r.find_last_not_of(" \n\r");
    return a == std::string::npos ? "" : r.substr(a, b - a + 1);
}
void pick_font() {                                       // the one the game writes this language with
    static std::string known; static int font = -1;
    Val l = global("language");
    if (font < 0 || known != l.text()) {
        known = l.text();
        font = static_cast<int>(asset_get_index(V(known == "russian" ? "Font1_cyrilic" : known == "chinese" ? "Font1_chinese2" : known == "japanese" ? "Font1_japanese" : "Font1")).number(-1));
    }
    if (font >= 0) draw_set_font(V(font));
}
void write(const std::string &s, double x, double y, double k, double most, double colour, int side = 0) {   // one line; side 1: x is the middle
    Val t(s.c_str());
    double w = string_width(t).number() * k;
    if (w > most) k *= most / w;
    draw_set_halign(V(side)); draw_set_valign(V(1)); draw_set_colour(V(colour));
    draw_text_transformed(V(x), V(y), t, V(k), V(k), V(0));
}
int script(const char *n) { return static_cast<int>(asset_get_index(V(n)).number(-1)); }
std::string words(int number) {                          // from the game's own translation
    static int f = script("translate");
    return f < 0 ? "" : plain(script_execute(V(f), V(number)).text());
}

// ---- the map ----
std::string island, seen;                                // the last island drawn and its cells, '0' or '1' each
bool here;                                               // the player is on it
double at_x, at_y;                                       // the player's feet, in cells and parts of a cell
struct { double x0, y0, x1, y1; } part;                  // what has been explored, in the picture's pixels
unsigned drawn;                                          // what the chart was drawn from
double drawn_at;
struct Mark { std::string picture; double x, y; };
std::vector<Mark> marks;

// The game keeps the middle of a portal's room (o_Teleporter_Alarm_2). This is how far from it the portal stands, in cells, from data.win.
const struct { const char *room; double x, y; } portals[] = {{"Area7_19", 0.52, -0.05}, {"Area2_39", -0.55, -0.55}, {"Area1_26", 0.40, 0.29}, {"Area3_21", -1.03, 0.42}, {"Area7_36", -1.58, 0.30}, {"Area6_22", -0.07, -0.17}, {"Area2_16b", -0.82, -0.46}, {"Area5_27", 0.85, -0.20}, {"Area1_13", -0.02, 0.42}, {"Area2_16", -0.50, 1.08}, {"Area5_1Trailer", 1.58, 0.07}, {"Area1_15", 0.52, -0.29}, {"Area3_30", 0.38, 0.42}, {"Area3_40b", -0.05, 0.19}, {"Area9_1", -0.52, -0.64}, {"Area5_1", 1.58, 0.07}, {"Area3_19", -0.08, 0.42}, {"Area5_16", -0.32, -0.29}, {"Area2_27b", -0.38, 0.07}, {"Area5_49", 0.18, -0.29}, {"Area8_20", -0.65, 0.42}, {"Area9_62", 0.47, -0.29}, {"Area9_87", 0.72, -0.29}, {"Area3_1", -1.25, -0.17}, {"Area8_3b", 0.10, -0.31}, {"Area4_Teleport", -0.05, 0.06}, {"Area6_2", -0.08, 0.51}};

void read_marks(const char *where, const char *fixed) {
    Val m = global(where);
    if (m.nothing() || m.is_text() || m.is_array() || ds_exists(m, V(1)).number() < 0.5) return;
    Val k = ds_map_find_first(m);
    for (int n = 0; n < 300 && !k.nothing(); n++) {
        Val v = ds_map_find_value(m, k);
        if (v.type() == 6) {
            Val on = variable_struct_get(v, V("_map"));
            if (island == on.text()) {
                Mark a{fixed, variable_struct_get(v, V("_xpos")).number(-1), variable_struct_get(v, V("_ypos")).number(-1)};
                if (*fixed && a.x >= 0) {
                    Val room = variable_struct_get(v, V("_room"));
                    for (auto &p : portals) if (!strcmp(p.room, room.text())) { a.x += p.x; a.y += p.y; break; }
                    a.x -= 0.5; a.y -= 0.5;              // a place, while the other marks are whole cells
                }
                if (!*fixed) a.picture = variable_struct_get(v, V("sprite")).text();
                if (a.x > -1 && a.y > -1 && a.x < 30 && a.y < 30 && !a.picture.empty()) marks.push_back(a);
            }
        }
        k = ds_map_find_next(m, k);
    }
}

void look() {                                            // a few times a second
    Val name = global("current_map"), all = global("map_system");
    here = false;
    if (!name.is_text() || all.nothing() || ds_exists(all, V(1)).number() < 0.5) return;
    Val cells = ds_map_find_value(all, name);
    if (!cells.is_text() || strlen(cells.text()) != 900) return;       // the sky, a boss: keep the last island
    if (island != name.text()) { island = name.text(); LOG("%s", island.c_str()); }
    here = true;
    seen = cells.text();
    marks.clear();
    read_marks("teleporters_map", "s_tel_icon");
    read_marks("map_marks", "");
}

void draw_chart() {
    unsigned h = 5381;
    auto add = [&](const std::string &s) { for (char c : s) h = h * 33 + static_cast<unsigned char>(c); };
    add(island); add(seen);
    for (auto &m : marks) { add(m.picture); h = h * 33 + static_cast<unsigned>(m.x * 60 + m.y * 1801); }
    bool fresh = chart.want(SIDE, SIDE);
    if (!fresh && h == drawn && ms() - drawn_at < 10000) return;   // now and then anyway: a surface can lose its picture
    int pic = static_cast<int>(asset_get_index(V(("s_mapzoom_" + island).c_str())).number(-1));
    begin(chart);
    draw_clear_alpha(V(0), V(0));
    part = {SIDE, SIDE, 0, 0};
    if (pic >= 0) for (int y = 0; y < 30; y++) for (int x = 0; x < 30; x++) {
        if (seen[y * 30 + x] == '0') continue;
        int n = 1;
        while (x + n < 30 && seen[y * 30 + x + n] != '0') n++;         // neighbours at once
        draw_sprite_part_ext(V(pic), V(0), V(x * CELL), V(y * CELL), V(n * CELL), V(CELL), V(x * CELL), V(y * CELL), V(1), V(1), V(WHITE), V(1));
        part.x0 = fmin(part.x0, x * CELL); part.y0 = fmin(part.y0, y * CELL);
        part.x1 = fmax(part.x1, (x + n) * CELL); part.y1 = fmax(part.y1, (y + 1) * CELL);
        x += n;
    }
    for (auto &m : marks) {
        double x = (m.x + 0.5) * CELL, y = (m.y + 0.5) * CELL;
        if (m.picture == "s_tel_icon") a_gate.draw(x, y, 0.62);
        else if (m.picture == "s_up_icon") a_up.draw(x, y, 0.9);
        else { Art a(m.picture.c_str()); if (a.find()) a.draw(x, y, 48 / fmax(a.w, a.h)); }
    }
    end();
    drawn = h; drawn_at = ms();
}

// A cell is one screen of the room, 1920 by 1080; oMapPlayerTracker rounds the player's place down to it.
void place(double cx, double cy) {
    static Val o = asset_get_index(V("oPlayer"));
    double fx = 0.5, fy = 0.5;
    Val p = instance_find(o, V(0));
    if (p.number(-1) >= 0) {
        Val x = variable_instance_get(p, V("x")), y = variable_instance_get(p, V("bbox_bottom"));
        if (y.nothing()) y = variable_instance_get(p, V("y"));
        fx = x.number() / 1920; fy = y.number() / 1080;
        fx -= floor(fx); fy -= floor(fy);
    }
    at_x = cx + fx; at_y = cy + fy;
}

struct View { double x, y, k; };                         // the point of the map in the middle, and the size
View view{SIDE / 2, SIDE / 2, 1}, goal = view;
bool close_, moved, first = true;                        // near the player; moved by hand
void aim(int w, int h) {
    if (moved) return;
    if (close_ && here) goal = {at_x * CELL, at_y * CELL, 2.4};
    else if (part.x1 > part.x0) {
        double bw = part.x1 - part.x0 + 90, bh = part.y1 - part.y0 + 90;
        goal = {(part.x0 + part.x1) / 2, (part.y0 + part.y1) / 2, fmin(2.2, fmin(w / bw, h / bh))};
    }
    if (first) { view = goal; first = false; return; }
    view.x += (goal.x - view.x) * 0.18; view.y += (goal.y - view.y) * 0.18; view.k += (goal.k - view.k) * 0.18;
}
void draw_map(int w, int h) {                            // h: what is left between the head and the tabs
    aim(w, h);
    double x0 = w / 2.0 - view.x * view.k, y0 = HEAD + h / 2.0 - view.y * view.k;
    draw_surface_ext(chart.id, V(x0), V(y0), V(view.k), V(view.k), V(0), V(WHITE), V(1));
    if (!here) return;
    double x = x0 + at_x * CELL * view.k, y = y0 + at_y * CELL * view.k, t = ms() / 1000;
    if (a_player.find()) y -= a_player.h * 0.95 / 2;     // it stands on the floor
    a_ring.draw(x, y, 1.0 + 0.1 * sin(t * 3), 1, fmod(t * 40, 360) + 0.01);
    a_player.draw(x, y, 0.95);
}

int tab;                                                 // 0 the map, 1 the stats

// ---- the page "Stats" ----
struct Lines { std::string head; std::vector<std::string> rows; } general, abilities, upgrades;
double roll, longest;                                    // scrolled by; the page's height
double read_at = -1e9;
int control();
void take(Lines &l, const char *from, bool holes) {
    l.rows.clear();
    Val a = variable_instance_get(V(control()), V(from));
    if (!a.is_array()) return;
    int n = static_cast<int>(array_length(a).number());
    for (int i = 0; i < n && i < 100; i++) {
        Val v = array_get(a, V(i));
        std::string s = plain(v.text());
        if (!s.empty()) l.rows.push_back(s);
        else if (holes) l.rows.push_back("??????");
    }
}
void take_upgrades() {                                   // the game fills its own list (stat_ups) only when it is paused
    upgrades.rows.clear();
    Val on = global("upgrade_list_binary"), names = global("upgrade_list_text_noenter");
    if (!on.is_array() || !names.is_array()) return;
    int n = static_cast<int>(fmin(64, fmin(array_length(on).number(), array_length(names).number())));
    for (int i = 0; i < n; i++) {
        if (array_get(on, V(i)).number() != 1) continue;
        Val v = array_get(names, V(i));
        std::string s = plain(v.text());
        if (!s.empty()) upgrades.rows.push_back(s);
    }
}
int control() { static int o = static_cast<int>(asset_get_index(V("o_Persistent_Game_Control")).number(-1)); return o < 0 ? -1 : static_cast<int>(instance_find(V(o), V(0)).number(-1)); }
void read_stats() {                                      // the page itself every two seconds, else only the percent, more seldom
    if (ms() - read_at < (tab ? 2000 : 10000)) return;
    read_at = ms();
    static int f = script("update_abilities");
    Val refresh = variable_instance_get(V(control()), V("stat_refresh"));
    if (refresh.type() == 6 && refresh.ptr) {            // a method, which script_execute would take for function number 0
        Val r;
        YYGML_CallMethod(self_, self_, static_cast<YYRValue &>(static_cast<RValue &>(r)), 0, static_cast<const YYRValue &>(static_cast<const RValue &>(refresh)), nullptr);
    }
    if (!tab) return;
    if (f >= 0) script_execute(V(f));
    general.head = words(573); abilities.head = words(574); upgrades.head = words(575);
    take(general, "stat_desc", false); take(abilities, "ds_abilities", true); take_upgrades();
}

// What the pause menu shows on its right side, with the same pictures: money, ship parts, upgrades found, time, percent.
void draw_head(int w) {
    static std::string s[5]; static double at = -1e9;
    if (ms() - at > 500) {
        at = ms();
        char b[40];
        snprintf(b, sizeof b, "%.0f", global("currency").number()); s[0] = b;
        snprintf(b, sizeof b, "%.0f", global("ship_parts").number()); s[1] = b;
        double n = 0;                                    // as the game counts them, island by island
        Val all = global("map_system");
        if (!all.nothing() && ds_exists(all, V(1)).number() > 0.5) for (int i = 1; i < 6; i++) {
            snprintf(b, sizeof b, "island%d_opt", i);
            n += ds_map_find_value(all, V(b)).number();
        }
        snprintf(b, sizeof b, "%.0f", n); s[2] = b;
        Val now; GV_CurrentTime(self_, 0x80000000, &now);
        long long m = static_cast<long long>(global("gametimer").number() + now.number() - global("time_startpoint").number()) / 60000;
        snprintf(b, sizeof b, "%lld:%02lld", m / 60, m % 60); s[3] = b;
        Val p = variable_instance_get(V(control()), V("per"));
        s[4] = p.is_text() ? plain(p.text()) : "";
        if (!p.is_text() && !p.nothing()) { snprintf(b, sizeof b, "%.0f%%", p.number()); s[4] = b; }
    }
    draw_set_colour(V(BAR)); draw_rectangle(V(0), V(0), V(w), V(HEAD), V(0));
    Art *art[4] = {&a_coin, &a_gear, &a_found, &a_clock};
    const double size[4] = {0.95, 0.7, 0.55, 0.75}, x[5] = {54, 254, 414, 578, w - 44.0}, y = HEAD / 2.0;
    for (int i = 0; i < 4; i++) { art[i]->draw(x[i], y, size[i]); write(s[i], x[i] + 42, y + 2, 1.15, 115, WHITE); }
    double wide = fmin(400, string_width(V(s[4].c_str())).number());
    write(s[4], x[4] - wide, y + 2, 1.0, 400, WHITE);
}
void draw_stats(int w, int h) {
    const double LEFT = 48, HALF = w / 2.0, MOST = HALF - 72, STEP = 58, K = 1.0;
    roll = fmax(0, fmin(roll, longest - h));         // h: the page ends there, at the tabs
    double top = HEAD + 52 - roll, y[2] = {top, top};
    Lines *two[2] = {&general, &abilities};
    for (int c = 0; c < 2; c++) {
        double x = LEFT + c * HALF;
        write(two[c]->head, x, y[c], 1.2, MOST, SAND);
        y[c] += 72;
        for (auto &s : two[c]->rows) { write(s, x, y[c], K, MOST, s == "??????" ? GREY : WHITE); y[c] += STEP; }
    }
    double at = fmax(y[0], y[1]) + 26;
    char n[24]; snprintf(n, sizeof n, ": %d", static_cast<int>(upgrades.rows.size()));
    write(upgrades.head + n, LEFT, at, 1.2, w - 2 * LEFT, SAND);
    at += 46;
    y[0] = y[1] = at;
    for (auto &s : upgrades.rows) {                      // sentences, so in lines; into the shorter column
        int c = y[1] < y[0];
        Val t(s.c_str());
        double lines = MOST / 0.85, high = string_height_ext(t, V(-1), V(lines)).number() * 0.85;
        draw_set_halign(V(0)); draw_set_valign(V(0)); draw_set_colour(V(WHITE));
        if (y[c] < h && y[c] + high > 0) draw_text_ext_transformed(V(LEFT + c * HALF), V(y[c]), t, V(-1), V(lines), V(0.85), V(0.85), V(0));
        y[c] += high + 20;
    }
    longest = fmax(y[0], y[1]) + roll + 24;
}

// ---- both together ----
void draw_tabs(int w, int h) {
    static std::string names[2]; static double named = -1e9;
    if (ms() - named > 5000) { named = ms(); names[0] = words(570); names[1] = words(551); }
    draw_set_colour(V(BAR)); draw_rectangle(V(0), V(h - TABS), V(w), V(h), V(0));
    draw_set_colour(V(SAND)); draw_rectangle(V(tab * w / 2 + 40), V(h - TABS), V((tab + 1) * w / 2 - 40), V(h - TABS + 5), V(0));
    for (int i = 0; i < 2; i++) {
        double x = i * w / 2.0 + 70, y = h - TABS / 2 + 3;
        (i ? a_player : a_map).draw(x, y, i ? 1.1 : 0.95, i == tab ? 1 : 0.5);
        write(names[i], x + 56, y, 1.0, w / 2.0 - 160, i == tab ? WHITE : GREY);
    }
}

struct Finger { bool on; float x, y, x0, y0; } finger[2];
double apart;                                            // between two fingers
void touches(int w, int h) {
    Touch q[128]; int n;
    { std::lock_guard<std::mutex> g(lock); n = queued; memcpy(q, queue_, n * sizeof *q); queued = 0; }
    double mid = HEAD + (h - TABS - HEAD) / 2.0;
    for (int i = 0; i < n; i++) {
        Touch &t = q[i];
        if (t.action == 3) { finger[0].on = finger[1].on = false; continue; }
        if (t.id < 0 || t.id > 1) continue;
        Finger &f = finger[t.id];
        if (t.action == 0) {
            if (t.y >= h - TABS) { tab = t.x > w / 2; roll = 0; read_at = -1e9; continue; }
            f = {true, t.x, t.y, t.x, t.y};
            apart = 0;
        } else if (t.action == 1 && f.on) {
            double dx = t.x - f.x, dy = t.y - f.y;
            f.x = t.x; f.y = t.y;
            bool far = hypot(f.x - f.x0, f.y - f.y0) > 14;
            if (tab) { if (far) roll -= dy; continue; }
            if (finger[0].on && finger[1].on) {
                double d = hypot(finger[0].x - finger[1].x, finger[0].y - finger[1].y);
                double mx = (finger[0].x + finger[1].x) / 2 - w / 2.0, my = (finger[0].y + finger[1].y) / 2 - mid;
                if (apart > 20 && d > 20) {              // the point between the fingers stays where it is
                    double k = fmin(5, fmax(0.5, view.k * d / apart));
                    view.x += mx / view.k - mx / k; view.y += my / view.k - my / k; view.k = k;
                }
                apart = d; moved = true;
                dx /= 2; dy /= 2;
            }
            if (far || moved) { moved = true; view.x = fmin(SIDE, fmax(0, view.x - dx / view.k)); view.y = fmin(SIDE, fmax(0, view.y - dy / view.k)); }
        } else if (t.action == 2 && f.on) {
            f.on = false; apart = 0;
            static double last;                          // two quick taps: near the player, or everything
            if (tab || hypot(f.x - f.x0, f.y - f.y0) > 14) continue;
            if (ms() - last < 350) { if (!moved) close_ = !close_; moved = false; last = 0; }
            else last = ms();
        }
    }
}

void show(int w, int h) {                                // the page's surface is being drawn into
    Graphics::Flush();
    GLint fbo = 0;
    glGetIntegerv(0x8CA6, &fbo);
    end();
    Graphics::Flush();
    present(fbo, w, h);
}

void step() {
    static int tick, wrong, wait_;
    static double cost; static int pictures;
    if (++tick % 2) return;                              // half as often as the game
    if (wait_ > 0) { wait_--; return; }
    if (!ready()) return;
    int w = width, h = height;
    double t0 = ms();
    try {
        static int menu = static_cast<int>(asset_get_index(V("oMenuControl")).number(-1));
        int it = control();
        bool play = it >= 0 && (menu < 0 || instance_exists(V(menu)).number() < 0.5);
        static bool started;                             // no save is loaded before the player, the plane or the ship appears
        if (!play) started = false;
        for (const char *n : {"oPlayer", "o_player_plane", "o_player_ship_cs"}) if (play && !started) {
            Val o = asset_get_index(V(n));
            started = o.number(-1) >= 0 && instance_exists(o).number() > 0.5;
        }
        play = play && started;
        self_ = play ? YYGML_FindInstance(it) : nullptr;
        if (!self_) {                                    // sprites are drawn on behalf of somebody
            Val any = instance_find(V(-3), V(0));
            if (any.number(-1) >= 0) self_ = YYGML_FindInstance(static_cast<int>(any.number()));
            play = false;
        }
        if (!self_) return;
        if (play) {
            if (tick % 16 == 0 || island.empty()) look();
            Val x = global("player_map_x"), y = global("player_map_y");
            if (x.nothing() || y.nothing()) here = false; else place(x.number(), y.number());
            touches(w, h);
        } else {
            { std::lock_guard<std::mutex> g(lock); queued = 0; }
            finger[0].on = finger[1].on = false;
            first = true; island.clear(); seen.clear(); moved = false;
            if (tick % 30) return;                       // a still picture; again now and then, the window may be new
        }
        State keep;
        if (play && !island.empty()) draw_chart();
        page.want(w, h);
        begin(page);
        draw_clear_alpha(V(BACK), V(1));
        if (play) {
            pick_font();
            read_stats();
            if (tab == 0) { if (!island.empty()) draw_map(w, h - TABS - HEAD); }
            else draw_stats(w, h - TABS);
            draw_head(w);
            draw_tabs(w, h);
        } else a_logo.draw(w / 2.0, h / 2.0, w * 0.6 / 662);
        show(w, h);
        wrong = 0;
    } catch (...) {
        if (wrong++ < 5) LOG("an error in the engine while drawing");
        if (wrong > 2) wait_ = 300;                      // try again after ten seconds
    }
    cost += ms() - t0;
    if (++pictures == 900) { LOG("%.2f ms a picture", cost / pictures); cost = pictures = 0; }
}
}

extern "C" {
JNIEXPORT void JNICALL Java_gmport_BottomScreen_nativeSurface(JNIEnv *env, jclass, jobject s) {
    std::lock_guard<std::mutex> g(lock);
    if (window) ANativeWindow_release(window);
    window = s ? ANativeWindow_fromSurface(env, s) : nullptr;
    serial++;
}
JNIEXPORT void JNICALL Java_gmport_BottomScreen_nativeTouch(JNIEnv *, jclass, jint action, jint id, jfloat x, jfloat y) {
    std::lock_guard<std::mutex> g(lock);
    if (queued && action == 1 && queue_[queued - 1].action == 1 && queue_[queued - 1].id == id) queued--;
    if (queued < 128) queue_[queued++] = {action, id, x, y};
}

void __real__Z13IO_Start_Stepv();
void __wrap__Z13IO_Start_Stepv() {                       // linked with --wrap: link32.ps1 and Builder.java
    __real__Z13IO_Start_Stepv();
    step();
}
}
