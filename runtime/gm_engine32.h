// The engine's own functions, called by name from our code (gm_bottom32.cpp, gm_aspect32.cpp).
#pragma once
#include <android/log.h>
#include <string.h>
#include <initializer_list>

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
FN(variable_global_set) FN(surface_resize) FN(surface_get_width) FN(surface_get_height) FN(display_set_gui_maximise) FN(matrix_set) FN(matrix_build)
FN(sprite_get_width) FN(sprite_get_height) FN(sprite_get_xoffset) FN(sprite_get_yoffset)
#undef FN
typedef Val V;
Val global(const char *n) { return variable_global_get(V(n)); }
}
