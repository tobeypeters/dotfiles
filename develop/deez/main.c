#include <SDL2/SDL.h>
#include <xmp.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <dirent.h>
#include <sys/stat.h>
#include <sys/inotify.h>
#include <strings.h>
#include <limits.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <pwd.h>
#include <poll.h>
#include <getopt.h>
#include <signal.h>

#define STB_IMAGE_IMPLEMENTATION
#include "stb_image.h"

#include "gui.h"
#include "native_dialog.h"
#include "ffmpeg_player.h"
#include "settings.h"
#include "config.h"

#define SAMPLE_RATE 44100
#define BUFFER_SIZE 2048
#define CONFIG_DIR_NAME "deez"
#define LEGACY_CONFIG_DIR_NAME "ModPlayer"
#define WATCH_MAX 4096

PlaylistItem playlist[PLAYLIST_MAX];
int playlist_count = 0;
int playlist_view[PLAYLIST_MAX];
int playlist_view_count = 0;
int playlist_selected[PLAYLIST_MAX];
int playlist_anchor = -1;
int playlist_focus = -1;
int playlist_scroll = 0;
int playlist_sort_mode = 0;

int playlist_editor_open = 0;
int info_dialog_open = 0;
int menu_open = 0;
int mouse_x = 0, mouse_y = 0;

static char playlist_config_dir[PATH_MAX - 16] = "";
static char playlist_config_file[PATH_MAX] = "";
static char legacy_playlist_file[PATH_MAX] = "";
static char legacy_sort_file[PATH_MAX] = "";
static char legacy_last_file[PATH_MAX] = "";

static char g_config_path[PATH_MAX] = "";
static volatile int g_config_ignore_next_write = 0;

xmp_context ctx = NULL;
static int16_t audio_buffer[BUFFER_SIZE * 2];
int16_t vis_buffer[BUFFER_SIZE * 2];
float channel_peak[4] = {0,0,0,0};
int16_t vis_render_buffer[BUFFER_SIZE * 2];
float channel_peak_render[4] = {0,0,0,0};
int is_playing = 0;
SDL_AudioDeviceID dev = 0;

static Backend current_backend = BACKEND_NONE;

int dragging_list = 0;
int mini_mode = 0;

int list_scroll_offset = 0;

char current_file[PATH_MAX] = "";

static int current_view_pos = -1;

static int paused = 0;

static SDL_Window *g_window = NULL;
static SDL_Renderer *g_main_rend = NULL;

static SDL_Window   *g_editor_win = NULL;
static SDL_Renderer *g_editor_rend = NULL;

static SDL_Texture *g_icon_tex = NULL;
static int g_icon_w = 0, g_icon_h = 0;

static int logged_null_ctx = 0;

/* Position trackbar drag state */
static int dragging_pos = 0;
static float drag_pos_value = 0.0f;

enum PendingDialog {
    PENDING_NONE = 0,
    PENDING_LOAD_FILE,
    PENDING_LOAD_FILES,
    PENDING_ADD_FOLDER,
};
static enum PendingDialog pending_dialog = PENDING_NONE;
static int left_mouse_down = 0;

typedef enum { WATCH_FILE, WATCH_PLAYLIST, WATCH_CONFIG } WatchKind;

typedef struct {
    int        wd;
    char       path[PATH_MAX];
    int        used;
    WatchKind  kind;
} WatchEntry;

static int inotify_fd = -1;
static WatchEntry watch_table[WATCH_MAX];
static int watch_table_count = 0;

static void playlist_rebuild_view(void);
static void playlist_save_to_disk(void);
static void playlist_load_from_disk(void);
static void watch_resync_playlist(void);
static int  load_module(const char *filepath);
static void stop_and_unload(void);
static void playlist_editor_handle_click(int mx, int my, int clicks, int mod);
static void playlist_editor_scroll_to_focus(void);
static void playlist_resolve_config_paths(void);
static int  playlist_index_of_path(const char *p);
static int  playlist_insert(const char *path);
static void playlist_update_current_view_pos(void);
static int  playlist_prev_index(void);
static int  playlist_next_index(void);
static void playlist_play_prev(void);
static void playlist_play_next(void);
static void transport_action(int btn);
static void playlist_save_sort_mode(void);
static void playlist_set_sort_mode(int mode);
static void create_editor_window(void);
static void destroy_editor_window(void);
static void config_reload_and_apply(void);
static void config_watch_init(void);
static void handle_main_click(int mx, int my, int clicks, int mod);
static void save_last_played(const char *path);
static void apply_seek_fraction(float frac);
static int  hit_full_trackbar(int mx, int my);
static int  hit_mini_trackbar(int mx, int my);

#define LOG(...) do { if (g_settings.debug_mode) fprintf(stderr, __VA_ARGS__); } while (0)

static void expand_tilde(const char *in, char *out, size_t outsz) {
    if (in[0] == '~' && (in[1] == '/' || in[1] == '\0')) {
        const char *home = getenv("HOME");
        if (!home) home = "";
        snprintf(out, outsz, "%s%s", home, in + 1);
    } else {
        snprintf(out, outsz, "%s", in);
    }
}

static void update_peak(int c, float t) {
    if (t > channel_peak[c]) channel_peak[c] = t;
    else channel_peak[c] *= 0.92f;
}

static void apply_verbose_level(void) {
    ffp_set_log_level(g_settings.debug_mode ? 1 : 0);
}

static void dialog_begin(void) {
    LOG("dialog_begin\n");
    SDL_CaptureMouse(SDL_FALSE);
    SDL_PauseAudioDevice(dev, 1);
}

static void dialog_end(void) {
    LOG("dialog_end\n");
    if (dev && is_playing && !paused) SDL_PauseAudioDevice(dev, 0);
}

static void load_app_icon(SDL_Renderer *rend) {
    const char *base = g_settings.icon_path[0] ? g_settings.icon_path : "icon.png";
    const char *paths[4] = { base, "icon.png", "./icon.png", NULL };
    unsigned char *pixels = NULL;
    int w = 0, h = 0, comp = 0;

    for (int i = 0; paths[i] && !pixels; i++)
        pixels = stbi_load(paths[i], &w, &h, &comp, 4);

    if (!pixels) {
        LOG("icon.png not found or unloadable: %s\n", stbi_failure_reason());
        return;
    }

    Uint32 rmask, gmask, bmask, amask;
#if SDL_BYTEORDER == SDL_BIG_ENDIAN
    rmask = 0xff000000u; gmask = 0x00ff0000u;
    bmask = 0x0000ff00u; amask = 0x000000ffu;
#else
    rmask = 0x000000ffu; gmask = 0x0000ff00u;
    bmask = 0x00ff0000u; amask = 0xff000000u;
#endif

    SDL_Surface *surf = SDL_CreateRGBSurfaceFrom(pixels, w, h,
                                                 32, w * 4,
                                                 rmask, gmask, bmask, amask);
    if (!surf) {
        LOG("SDL_CreateRGBSurfaceFrom failed: %s\n", SDL_GetError());
        stbi_image_free(pixels);
        return;
    }

    SDL_SetWindowIcon(g_window, surf);

    if (g_icon_tex) SDL_DestroyTexture(g_icon_tex);
    g_icon_tex = SDL_CreateTextureFromSurface(rend, surf);
    if (g_icon_tex) {
        g_icon_w = w;
        g_icon_h = h;
    }

    SDL_FreeSurface(surf);
    stbi_image_free(pixels);
}

static void playlist_resolve_config_paths(void) {
    if (playlist_config_file[0]) return;
    const char *home = getenv("HOME");
    if (!home || !home[0]) {
        struct passwd *pw = getpwuid(getuid());
        if (pw) home = pw->pw_dir;
    }
    if (!home || !home[0]) home = ".";

    snprintf(playlist_config_dir, sizeof(playlist_config_dir),
             "%s/.config/%s", home, CONFIG_DIR_NAME);
    snprintf(playlist_config_file, sizeof(playlist_config_file),
             "%s/playlist.txt", playlist_config_dir);

    snprintf(legacy_playlist_file, sizeof(legacy_playlist_file),
             "%s/.config/%s/playlist.txt", home, LEGACY_CONFIG_DIR_NAME);
    snprintf(legacy_sort_file, sizeof(legacy_sort_file),
             "%s/.config/%s/sort.txt", home, LEGACY_CONFIG_DIR_NAME);
    snprintf(legacy_last_file, sizeof(legacy_last_file),
             "%s/.config/%s/last.txt", home, LEGACY_CONFIG_DIR_NAME);

    struct stat st;
    char cfg_root[PATH_MAX];
    snprintf(cfg_root, sizeof(cfg_root), "%s/.config", home);
    if (stat(cfg_root, &st) != 0) mkdir(cfg_root, 0755);
    if (stat(playlist_config_dir, &st) != 0) mkdir(playlist_config_dir, 0755);
}

static void playlist_migrate_legacy(void) {
    playlist_resolve_config_paths();

    struct stat st;
    if (stat(playlist_config_file, &st) != 0 &&
        stat(legacy_playlist_file, &st) == 0) {
        FILE *in = fopen(legacy_playlist_file, "r");
        if (in) {
            FILE *out = fopen(playlist_config_file, "w");
            if (out) {
                char buf[4096];
                size_t n;
                while ((n = fread(buf, 1, sizeof(buf), in)) > 0)
                    fwrite(buf, 1, n, out);
                fclose(out);
                LOG("migrated playlist: %s -> %s\n",
                    legacy_playlist_file, playlist_config_file);
            }
            fclose(in);
        }
    }
}

static void playlist_load_sort_mode(void) {
    playlist_sort_mode = g_settings.playlist_sort_mode;
}

static void playlist_save_sort_mode(void) {
    g_settings.playlist_sort_mode = playlist_sort_mode;
    if (g_config_path[0]) config_save(g_config_path);
}

static void playlist_set_sort_mode(int mode) {
    playlist_sort_mode = mode;
    playlist_rebuild_view();
    playlist_save_sort_mode();
}

static void migrate_legacy_sort_and_last(void) {
    playlist_resolve_config_paths();
    struct stat st;

    if (g_settings.playlist_sort_mode == 0 &&
        stat(legacy_sort_file, &st) == 0) {
        FILE *f = fopen(legacy_sort_file, "r");
        if (f) {
            int v = 0;
            if (fscanf(f, "%d", &v) == 1 && v >= 0 && v <= 3) {
                g_settings.playlist_sort_mode = v;
                playlist_sort_mode = v;
            }
            fclose(f);
            LOG("migrated sort mode from %s\n", legacy_sort_file);
        }
    }

    if (g_settings.last_played[0] == '\0' &&
        stat(legacy_last_file, &st) == 0) {
        FILE *f = fopen(legacy_last_file, "r");
        if (f) {
            char raw[PATH_MAX];
            if (fgets(raw, sizeof(raw), f)) {
                size_t n = strlen(raw);
                while (n > 0 && (raw[n-1] == '\n' || raw[n-1] == '\r'))
                    raw[--n] = '\0';
                char expanded[PATH_MAX];
                expand_tilde(raw, expanded, sizeof(expanded));
                snprintf(g_settings.last_played, sizeof(g_settings.last_played),
                         "%s", expanded);
                LOG("migrated last-played from %s\n", legacy_last_file);
            }
            fclose(f);
        }
    }

    if (g_config_path[0]) config_save(g_config_path);
}

static void save_last_played(const char *path) {
    if (!path || !path[0]) return;
    snprintf(g_settings.last_played, sizeof(g_settings.last_played), "%s", path);
    if (g_config_path[0]) config_save(g_config_path);
}

static Backend backend_for_path(const char *path) {
    const char *e = strrchr(path, '.');
    if (!e) return BACKEND_FFMPEG;
    if (strcasecmp(e, ".mod") == 0 || strcasecmp(e, ".xm") == 0 ||
        strcasecmp(e, ".s3m") == 0 || strcasecmp(e, ".it") == 0 ||
        strcasecmp(e, ".mptm") == 0 || strcasecmp(e, ".umx") == 0 ||
        strcasecmp(e, ".mtm") == 0 || strcasecmp(e, ".669") == 0 ||
        strcasecmp(e, ".med") == 0 || strcasecmp(e, ".stm") == 0 ||
        strcasecmp(e, ".okt") == 0 || strcasecmp(e, ".far") == 0 ||
        strcasecmp(e, ".mdl") == 0 || strcasecmp(e, ".ult") == 0)
        return BACKEND_XMP;
    return BACKEND_FFMPEG;
}

static void stop_and_unload(void) {
    LOG("stop_and_unload: ctx=%p backend=%d playing=%d\n",
        (void*)ctx, current_backend, is_playing);

    SDL_PauseAudioDevice(dev, 1);
    SDL_LockAudioDevice(dev);
    if (ctx) {
        if (is_playing) xmp_end_player(ctx);
        xmp_release_module(ctx);
        xmp_free_context(ctx);
        ctx = NULL;
    }
    if (current_backend == BACKEND_FFMPEG) ffp_stop();
    current_backend = BACKEND_NONE;
    is_playing = 0;

    memset(vis_buffer, 0, sizeof(vis_buffer));
    memset(channel_peak, 0, sizeof(channel_peak));

    SDL_UnlockAudioDevice(dev);
    current_file[0] = '\0';
    current_view_pos = -1;
}

static int load_module(const char *filepath) {
    if (!filepath || !filepath[0]) { LOG("load_module: empty path\n"); return 0; }
    LOG("load_module: \"%s\"\n", filepath);

    stop_and_unload();

    Backend b = backend_for_path(filepath);

    if (b == BACKEND_FFMPEG) {
        if (!ffp_load(filepath)) {
            LOG("  ffp_load FAILED\n");
            return 0;
        }
        SDL_LockAudioDevice(dev);
        current_backend = BACKEND_FFMPEG;
        is_playing = 1;
        SDL_UnlockAudioDevice(dev);
    } else {
        SDL_LockAudioDevice(dev);

        xmp_context new_ctx = xmp_create_context();
        if (!new_ctx) {
            SDL_UnlockAudioDevice(dev);
            return 0;
        }
        if (xmp_load_module(new_ctx, filepath) != 0) {
            xmp_free_context(new_ctx);
            SDL_UnlockAudioDevice(dev);
            return 0;
        }
        if (xmp_start_player(new_ctx, g_settings.sample_rate, 0) != 0) {
            xmp_release_module(new_ctx);
            xmp_free_context(new_ctx);
            SDL_UnlockAudioDevice(dev);
            return 0;
        }
        ctx = new_ctx;
        current_backend = BACKEND_XMP;
        is_playing = 1;

        SDL_UnlockAudioDevice(dev);
    }

    list_scroll_offset = 0;
    paused = 0;
    snprintf(current_file, sizeof(current_file), "%s", filepath);
    save_last_played(filepath);
    playlist_update_current_view_pos();
    logged_null_ctx = 0;

    SDL_PauseAudioDevice(dev, 0);
    return 1;
}

static int load_first_playlist_item(void) {
    for (int i = 0; i < playlist_view_count; i++) {
        int p_idx = playlist_view[i];
        if (load_module(playlist[p_idx].path)) {
            playlist_focus = p_idx;
            playlist_anchor = p_idx;
            for (int k = 0; k < playlist_count; k++) playlist_selected[k] = 0;
            playlist_selected[p_idx] = 1;
            return 1;
        }
    }
    return 0;
}

static int load_last_played_if_in_playlist(void) {
    if (!g_settings.last_played[0]) return 0;
    int idx = playlist_index_of_path(g_settings.last_played);
    if (idx < 0) return 0;
    if (!load_module(playlist[idx].path)) return 0;
    playlist_focus = idx;
    playlist_anchor = idx;
    for (int k = 0; k < playlist_count; k++) playlist_selected[k] = 0;
    playlist_selected[idx] = 1;
    return 1;
}

static void playlist_update_current_view_pos(void) {
    current_view_pos = -1;
    if (!current_file[0]) return;
    int idx = playlist_index_of_path(current_file);
    if (idx < 0) return;
    for (int v = 0; v < playlist_view_count; v++)
        if (playlist_view[v] == idx) { current_view_pos = v; return; }
}

static int playlist_prev_index(void) {
    if (current_view_pos <= 0) return -1;
    return playlist_view[current_view_pos - 1];
}

static int playlist_next_index(void) {
    if (current_view_pos < 0 || current_view_pos + 1 >= playlist_view_count) return -1;
    return playlist_view[current_view_pos + 1];
}

static void playlist_play_prev(void) {
    int idx = playlist_prev_index();
    if (idx < 0) return;
    if (load_module(playlist[idx].path)) {
        playlist_focus = idx;
        playlist_anchor = idx;
    }
}

static void playlist_play_next(void) {
    int idx = playlist_next_index();
    if (idx < 0) return;
    if (load_module(playlist[idx].path)) {
        playlist_focus = idx;
        playlist_anchor = idx;
    }
}

static void transport_action(int btn) {
    switch (btn) {
    case 0: playlist_play_prev(); break;
    case 1:
        if (is_playing) { paused = 0; SDL_PauseAudioDevice(dev, 0); }
        break;
    case 2:
        if (is_playing) { paused = 1; SDL_PauseAudioDevice(dev, 1); }
        break;
    case 3: playlist_play_next(); break;
    }
}

/* Translate a normalized fraction into a seek on the current backend. */
static void apply_seek_fraction(float frac) {
    if (frac < 0.0f) frac = 0.0f;
    if (frac > 1.0f) frac = 1.0f;
    if (!is_playing) return;

    double total = 0.0;
    if (current_backend == BACKEND_FFMPEG) {
        total = ffp_duration();
    } else if (current_backend == BACKEND_XMP && ctx) {
        struct xmp_frame_info fi;
        memset(&fi, 0, sizeof(fi));
        xmp_get_frame_info(ctx, &fi);
        if (fi.total_time > 0) total = fi.total_time / 1000.0;
    }
    if (total <= 0.0) return;

    double target = (double)frac * total;
    if (current_backend == BACKEND_FFMPEG) {
        ffp_seek(target);
    } else if (current_backend == BACKEND_XMP && ctx) {
        xmp_seek_time(ctx, (int)(target * 1000.0));
    }
}

static void build_player_state(PlayerState *ps,
                               struct xmp_module_info *mi,
                               struct xmp_frame_info *fi) {
    memset(ps, 0, sizeof(*ps));
    ps->backend = current_backend;
    ps->is_playing = is_playing;
    ps->paused = paused;

    if (current_backend == BACKEND_FFMPEG) {
        ps->time_sec = ffp_position();
        ps->total_sec = ffp_duration();
        ps->title = ffp_title();
        ps->format = ffp_format();
        ps->channels = 2;
        ps->samplerate = g_settings.sample_rate;
    } else if (current_backend == BACKEND_XMP) {
        ps->mi = mi;
        ps->fi = fi;
        if (is_playing && fi->total_time > 0) {
            ps->time_sec = fi->time / 1000.0;
            ps->total_sec = fi->total_time / 1000.0;
        }
    }

    ps->can_play  = is_playing;
    ps->can_pause = is_playing;
    ps->can_prev  = (playlist_prev_index() >= 0);
    ps->can_next  = (playlist_next_index() >= 0);

    ps->icon_tex = g_icon_tex;
    ps->icon_w   = g_icon_w;
    ps->icon_h   = g_icon_h;
}

void audio_callback(void *ud, Uint8 *stream, int len) {
    (void)ud;
    if (!is_playing) { memset(stream, 0, len); return; }

    if (current_backend == BACKEND_FFMPEG) {
        int frames = len / 4;
        int got = ffp_read((int16_t *)stream, frames);
        if (got < 0) got = 0;
        if (got > frames) got = frames;
        if (got < frames)
            memset((int16_t *)stream + got * 2, 0, (size_t)(frames - got) * 4);
        int total_samples = got * 2;
        if (total_samples > BUFFER_SIZE * 2) total_samples = BUFFER_SIZE * 2;
        for (int i = 0; i < total_samples; i++)
            vis_buffer[i] = ((int16_t *)stream)[i];
        for (int i = total_samples; i < BUFFER_SIZE * 2; i++)
            vis_buffer[i] = 0;

        float pl = 0, pr = 0;
        for (int i = 0; i < got; i++) {
            float l = fabsf(((int16_t *)stream)[i*2] / 32768.0f);
            float r = fabsf(((int16_t *)stream)[i*2+1] / 32768.0f);
            if (l > pl) pl = l;
            if (r > pr) pr = r;
        }
        update_peak(0, pl);
        update_peak(1, pr);
        update_peak(2, 0.0f);
        update_peak(3, 0.0f);
        if (channel_peak[2] < 0.01f) channel_peak[2] = 0.0f;
        if (channel_peak[3] < 0.01f) channel_peak[3] = 0.0f;
        return;
    }

    if (ctx == NULL) {
        if (!logged_null_ctx) {
            LOG("audio: ctx NULL but is_playing=%d backend=%d\n",
                is_playing, current_backend);
            logged_null_ctx = 1;
        }
        memset(stream, 0, len);
        return;
    }
    int16_t *out = (int16_t *)stream;
    int need = len / 4;
    int samples_written = 0;
    while (need > 0) {
        int to = (need > BUFFER_SIZE) ? BUFFER_SIZE : need;
        xmp_play_buffer(ctx, audio_buffer, to * 4, 0);
        memcpy(out, audio_buffer, to * 4);

        float pl = 0, pr = 0;
        for (int i = 0; i < to; i++) {
            int16_t l = audio_buffer[i*2];
            int16_t r = audio_buffer[i*2+1];
            if (samples_written + i*2 < BUFFER_SIZE * 2) {
                vis_buffer[samples_written + i*2]     = l;
                vis_buffer[samples_written + i*2 + 1] = r;
            }
            float al = fabsf(l / 32768.0f);
            float ar = fabsf(r / 32768.0f);
            if (al > pl) pl = al;
            if (ar > pr) pr = ar;
        }
        samples_written += to * 2;
        update_peak(0, pl);
        update_peak(1, pr);
        update_peak(2, pl * 0.8f);
        update_peak(3, pr * 0.8f);
        out += to * 2; need -= to;
    }
    if (samples_written < BUFFER_SIZE * 2)
        memset(vis_buffer + samples_written, 0,
               (BUFFER_SIZE * 2 - samples_written) * sizeof(int16_t));
}

ListGeom current_list_geom(struct xmp_module_info *mi) {
    ListGeom g = {0,0,0,0,0,0};
    if (!is_playing || current_backend != BACKEND_XMP ||
        !mi || !mi->mod || !mi->mod->xxi || !mi->mod->xxs) return g;
    int combined = (mi->mod->ins == mi->mod->smp && mi->mod->smp > 0);
    if (combined) for (int i = 0; i < mi->mod->smp; i++)
        if (strcasecmp(mi->mod->xxi[i].name, mi->mod->xxs[i].name) != 0) { combined = 0; break; }
    if (combined) {
        g.has_list = 1;
        g.box_top = BOX_Y + LIST_TOP_PAD;
        g.box_h = PANEL_H - LIST_TOP_PAD - LIST_BOT_PAD;
        g.rows_visible = g.box_h / LIST_ITEM_H;
        g.total_items = mi->mod->smp;
        g.max_scroll = g.total_items - g.rows_visible;
        if (g.max_scroll < 0) g.max_scroll = 0;
    } else {
        int ins_h = (PANEL_H - GAP) / 2;
        int ins_rows = (ins_h - LIST_TOP_PAD - LIST_BOT_PAD) / LIST_ITEM_H;
        int smp_h = (PANEL_H - GAP) / 2;
        int smp_rows = (smp_h - LIST_TOP_PAD - LIST_BOT_PAD) / LIST_ITEM_H;
        if (mi->mod->ins >= mi->mod->smp) {
            g.has_list = 1;
            g.box_top = BOX_Y + LIST_TOP_PAD;
            g.box_h = ins_rows * LIST_ITEM_H;
            g.rows_visible = ins_rows;
            g.total_items = mi->mod->ins;
        } else {
            g.has_list = 1;
            g.box_top = BOX_Y + ins_h + GAP + LIST_TOP_PAD;
            g.box_h = smp_rows * LIST_ITEM_H;
            g.rows_visible = smp_rows;
            g.total_items = mi->mod->smp;
        }
        g.max_scroll = g.total_items - g.rows_visible;
        if (g.max_scroll < 0) g.max_scroll = 0;
    }
    return g;
}

static int playlist_path_has_supported_ext(const char *p) {
    if (!p || !p[0]) return 0;
    const char *e = strrchr(p, '.');
    if (!e) return 0;
    static const char *exts[] = {
        ".mod", ".xm", ".s3m", ".it", ".mptm", ".umx", ".mtm",
        ".669", ".med", ".stm", ".okt", ".far", ".mdl", ".ult",
        ".mp3", ".mp2", ".mp1", ".aac", ".ac3", ".eac3", ".dts",
        ".m4a", ".ogg", ".oga", ".opus", ".wma", ".mpc", ".au",
        ".thd", ".flac", ".wav", ".aiff", ".ape", ".wv", ".tta",
        ".tak", ".dsf", ".dff", ".mka", NULL
    };
    for (int i = 0; exts[i]; ++i)
        if (strcasecmp(e, exts[i]) == 0) return 1;
    return 0;
}

static int playlist_index_of_path(const char *p) {
    for (int i = 0; i < playlist_count; i++)
        if (strcmp(playlist[i].path, p) == 0) return i;
    return -1;
}

static int playlist_insert(const char *path) {
    if (!path || !path[0] || playlist_count >= PLAYLIST_MAX) return 0;
    if (strlen(path) >= PLAYLIST_PATH_MAX) return 0;
    if (!playlist_path_has_supported_ext(path)) return 0;
    if (playlist_index_of_path(path) >= 0) return 0;

    memcpy(playlist[playlist_count].path, path, strlen(path) + 1);

    const char *base = strrchr(path, '/');
    const char *disp = base ? base + 1 : path;
    size_t dl = strlen(disp);
    if (dl >= sizeof(playlist[playlist_count].display))
        dl = sizeof(playlist[playlist_count].display) - 1;
    memcpy(playlist[playlist_count].display, disp, dl);
    playlist[playlist_count].display[dl] = '\0';

    playlist_selected[playlist_count] = 0;
    playlist_count++;
    return 1;
}

static void playlist_add_path(const char *path) {
    if (!playlist_insert(path)) return;
    playlist_rebuild_view();
    playlist_save_to_disk();
    watch_resync_playlist();
}

static void playlist_rebuild_view(void) {
    playlist_view_count = playlist_count;
    for (int i = 0; i < playlist_count; i++) playlist_view[i] = i;
    if (playlist_sort_mode != 0) {
        for (int i = 1; i < playlist_view_count; i++) {
            int key = playlist_view[i];
            int j = i - 1;
            while (j >= 0) {
                int a = playlist_view[j], b = key, cmp = 0;
                if (playlist_sort_mode == 1) cmp = strcasecmp(playlist[a].display, playlist[b].display);
                else if (playlist_sort_mode == 2) cmp = -strcasecmp(playlist[a].display, playlist[b].display);
                else {
                    const char *ea = strrchr(playlist[a].display, '.');
                    const char *eb = strrchr(playlist[b].display, '.');
                    int c = strcasecmp(ea ? ea : "", eb ? eb : "");
                    if (c == 0) c = strcasecmp(playlist[a].display, playlist[b].display);
                    cmp = c;
                }
                if (cmp <= 0) break;
                playlist_view[j+1] = playlist_view[j]; j--;
            }
            playlist_view[j+1] = key;
        }
    }
    playlist_update_current_view_pos();
}

static int watch_find(const char *path) {
    for (int i = 0; i < watch_table_count; i++)
        if (watch_table[i].used && strcmp(watch_table[i].path, path) == 0) return i;
    return -1;
}

static int watch_add(const char *path, int is_dir, WatchKind kind) {
    if (inotify_fd < 0) return -1;
    if (watch_find(path) >= 0) return 0;
    if (watch_table_count >= WATCH_MAX) return -1;
    uint32_t mask = is_dir
        ? (IN_CREATE | IN_DELETE | IN_MOVED_FROM | IN_MOVED_TO | IN_ATTRIB)
        : (IN_DELETE_SELF | IN_MOVE_SELF | IN_MODIFY | IN_CLOSE_WRITE | IN_ATTRIB);
    int wd = inotify_add_watch(inotify_fd, path, mask);
    if (wd < 0) return -1;
    watch_table[watch_table_count].wd = wd;
    snprintf(watch_table[watch_table_count].path, PATH_MAX, "%s", path);
    watch_table[watch_table_count].used = 1;
    watch_table[watch_table_count].kind = kind;
    watch_table_count++;
    return 0;
}

static void watch_remove_index(int idx) {
    if (idx < 0 || idx >= watch_table_count) return;
    if (inotify_fd >= 0 && watch_table[idx].used)
        inotify_rm_watch(inotify_fd, watch_table[idx].wd);
    for (int i = idx; i < watch_table_count - 1; i++) watch_table[i] = watch_table[i + 1];
    watch_table_count--;
}

static void watch_resync_playlist(void) {
    if (inotify_fd < 0) return;
    for (int i = watch_table_count - 1; i >= 0; i--) {
        if (watch_table[i].kind == WATCH_PLAYLIST) watch_remove_index(i);
    }
    for (int i = 0; i < playlist_count; i++) watch_add(playlist[i].path, 0, WATCH_PLAYLIST);
    enum { MAX_SEEN_DIRS = 1024 };
    char *seen = calloc((size_t)MAX_SEEN_DIRS, PATH_MAX);
    int seen_count = 0;
    for (int i = 0; i < playlist_count; i++) {
        char tmp[PATH_MAX];
        size_t pl = strlen(playlist[i].path);
        if (pl >= sizeof(tmp)) pl = sizeof(tmp) - 1;
        memcpy(tmp, playlist[i].path, pl);
        tmp[pl] = '\0';
        char *slash = strrchr(tmp, '/');
        if (!slash) continue;
        *slash = '\0';
        if (tmp[0] == '\0') snprintf(tmp, sizeof(tmp), "/");
        int dup = 0;
        if (seen) {
            for (int k = 0; k < seen_count; k++)
                if (strcmp(seen + (size_t)k * PATH_MAX, tmp) == 0) { dup = 1; break; }
            if (!dup && seen_count < MAX_SEEN_DIRS) {
                snprintf(seen + (size_t)seen_count * PATH_MAX, PATH_MAX, "%s", tmp);
                seen_count++;
                watch_add(tmp, 1, WATCH_PLAYLIST);
            }
        } else {
            break;
        }
    }
    free(seen);
}

static void watch_init(void) {
    if (inotify_fd >= 0) return;
    inotify_fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    if (inotify_fd < 0) LOG("inotify_init1 failed: %s\n", strerror(errno));
}

static void watch_shutdown(void) {
    if (inotify_fd >= 0) {
        for (int i = watch_table_count - 1; i >= 0; i--) watch_remove_index(i);
        close(inotify_fd);
        inotify_fd = -1;
    }
}

static void playlist_load_from_disk(void) {
    playlist_resolve_config_paths();
    playlist_count = 0;
    FILE *f = fopen(playlist_config_file, "r");
    if (!f) { playlist_rebuild_view(); return; }
    char line[PLAYLIST_PATH_MAX + 2];
    while (fgets(line, sizeof(line), f) && playlist_count < PLAYLIST_MAX) {
        size_t n = strlen(line);
        int had_newline = (n > 0 && line[n - 1] == '\n');
        while (n > 0 && (line[n-1] == '\n' || line[n-1] == '\r')) line[--n] = '\0';
        if (!had_newline && !feof(f)) {
            int ch;
            while ((ch = fgetc(f)) != '\n' && ch != EOF) { }
            continue;
        }
        if (n >= PLAYLIST_PATH_MAX) continue;
        if (n == 0 || line[0] == '#') continue;

        char expanded[PLAYLIST_PATH_MAX];
        expand_tilde(line, expanded, sizeof(expanded));
        if (strlen(expanded) >= sizeof(playlist[playlist_count].path)) continue;

        memcpy(playlist[playlist_count].path, expanded, strlen(expanded) + 1);

        const char *base = strrchr(expanded, '/');
        const char *disp = base ? base + 1 : expanded;
        size_t dl = strlen(disp);
        if (dl >= sizeof(playlist[playlist_count].display))
            dl = sizeof(playlist[playlist_count].display) - 1;
        memcpy(playlist[playlist_count].display, disp, dl);
        playlist[playlist_count].display[dl] = '\0';

        playlist_selected[playlist_count] = 0;
        playlist_count++;
    }
    fclose(f);
    playlist_rebuild_view();
    watch_resync_playlist();
}

static void playlist_save_to_disk(void) {
    playlist_resolve_config_paths();
    FILE *f = fopen(playlist_config_file, "w");
    if (!f) return;
    fprintf(f, "# deez playlist (one path per line)\n");
    for (int i = 0; i < playlist_count; i++) fprintf(f, "%s\n", playlist[i].path);
    fclose(f);
}

static void playlist_add_folder_recursive_depth(const char *dir, unsigned depth) {
    if (!dir || depth > 64 || playlist_count >= PLAYLIST_MAX) return;
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL && playlist_count < PLAYLIST_MAX) {
        if (ent->d_name[0] == '.') continue;
        char full[PATH_MAX];
        int n = snprintf(full, sizeof(full), "%s/%s", dir, ent->d_name);
        if (n < 0 || (size_t)n >= sizeof(full)) continue;
        struct stat st;
        if (lstat(full, &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) {
            playlist_add_folder_recursive_depth(full, depth + 1);
        } else if (S_ISREG(st.st_mode)) {
            playlist_insert(full);
        }
    }
    closedir(d);
}

static void playlist_add_folder_recursive(const char *dir) {
    playlist_add_folder_recursive_depth(dir, 0);
}

static void playlist_remove_selected(void) {
    int any = 0;
    for (int i = 0; i < playlist_count; i++) if (playlist_selected[i]) { any = 1; break; }
    if (!any) return;

    char focus_path[PLAYLIST_PATH_MAX] = "";
    if (playlist_focus >= 0 && playlist_focus < playlist_count)
        snprintf(focus_path, sizeof(focus_path), "%s", playlist[playlist_focus].path);

    int keep = 0;
    for (int i = 0; i < playlist_count; i++) {
        if (playlist_selected[i]) continue;
        if (keep != i) {
            playlist[keep] = playlist[i];
            playlist_selected[keep] = playlist_selected[i];
        }
        keep++;
    }
    playlist_count = keep;

    playlist_rebuild_view();
    playlist_save_to_disk();
    watch_resync_playlist();

    playlist_focus = -1;
    playlist_anchor = -1;
    if (focus_path[0]) {
        int idx = playlist_index_of_path(focus_path);
        if (idx >= 0) playlist_focus = idx;
    }
    if (playlist_focus < 0 && playlist_count > 0) playlist_focus = 0;
    playlist_editor_scroll_to_focus();
}

static void playlist_clear_all(void) {
    if (playlist_count <= 0) return;
    playlist_count = 0;
    playlist_view_count = 0;
    playlist_focus = -1;
    playlist_anchor = -1;
    playlist_scroll = 0;
    memset(playlist_selected, 0, sizeof(playlist_selected));
    playlist_save_to_disk();
    watch_resync_playlist();
}

static void playlist_editor_scroll_to_focus(void) {
    if (playlist_focus < 0) return;
    int view = -1;
    for (int v = 0; v < playlist_view_count; v++)
        if (playlist_view[v] == playlist_focus) { view = v; break; }
    if (view < 0) return;
    int rows = (EDITOR_H - (PL_TITLE_H + PL_PAD + PL_BTN_H + PL_PAD) - PL_PAD) / PL_ROW_H;
    if (rows < 1) rows = 1;
    if (view < playlist_scroll) playlist_scroll = view;
    if (view >= playlist_scroll + rows) playlist_scroll = view - rows + 1;
    if (playlist_scroll < 0) playlist_scroll = 0;
}

static void playlist_editor_handle_click(int mx, int my, int clicks, int mod) {
    int xs[PL_BTN_COUNT], ws[PL_BTN_COUNT];
    int tb_y = gui_playlist_toolbar_layout(xs, ws);
    (void)xs; (void)ws;

    if (mx >= EDITOR_W - 30 && mx <= EDITOR_W - 10 &&
        my >= 5 && my <= 25) {
        playlist_editor_open = 0;
        return;
    }

    int btn = gui_playlist_button_hit(mx, my);
    if (btn >= 0 && gui_playlist_button_enabled(btn)) {
        switch (btn) {
        case PL_BTN_ADD_FOLDER: pending_dialog = PENDING_ADD_FOLDER; break;
        case PL_BTN_ADD_FILES:  pending_dialog = PENDING_LOAD_FILES; break;
        case PL_BTN_SORT_AZ:    playlist_set_sort_mode(1); break;
        case PL_BTN_SORT_ZA:    playlist_set_sort_mode(2); break;
        case PL_BTN_SORT_TYPE:  playlist_set_sort_mode(3); break;
        case PL_BTN_DELETE:     playlist_remove_selected(); break;
        case PL_BTN_CLEAR:      playlist_clear_all(); break;
        }
        return;
    }

    int list_y = tb_y + PL_BTN_H + PL_PAD;
    int list_h = EDITOR_H - list_y - PL_PAD;
    if (my < list_y || my > list_y + list_h) return;
    if (mx < PL_PAD || mx > EDITOR_W - PL_PAD) return;

    int row = (my - (list_y + 2)) / PL_ROW_H;
    if (row < 0) return;
    int view_idx = playlist_scroll + row;
    if (view_idx >= playlist_view_count) return;
    int p_idx = playlist_view[view_idx];

    if (mod & KMOD_CTRL) {
        playlist_selected[p_idx] = !playlist_selected[p_idx];
        playlist_anchor = p_idx;
    } else if ((mod & KMOD_SHIFT) && playlist_anchor >= 0) {
        int a_v = -1, b_v = view_idx;
        for (int v = 0; v < playlist_view_count; v++)
            if (playlist_view[v] == playlist_anchor) { a_v = v; break; }
        if (a_v >= 0) {
            int lo = a_v < b_v ? a_v : b_v;
            int hi = a_v < b_v ? b_v : a_v;
            for (int k = 0; k < playlist_count; k++) playlist_selected[k] = 0;
            for (int v = lo; v <= hi; v++) playlist_selected[playlist_view[v]] = 1;
        }
    } else {
        for (int k = 0; k < playlist_count; k++) playlist_selected[k] = 0;
        playlist_selected[p_idx] = 1;
        playlist_anchor = p_idx;
    }
    playlist_focus = p_idx;
    if (clicks >= 2) {
        if (load_module(playlist[p_idx].path)) {
            playlist_focus = p_idx;
            playlist_anchor = p_idx;
        }
    }
}

/* ---------------- Trackbar hit tests ---------------- */

/* The full-window trackbar's y-position is centered on STAT_Y + PROG_Y_OFFSET,
   with height PROG_GRIP_H. The x-range is computed by gui_pos_track_bounds. */
static int hit_full_trackbar(int mx, int my) {
    int stat_x = 340;
    int stat_w = PANEL_X + PANEL_W - stat_x;
    if (stat_w < 1) stat_w = 1;
    int tx, tw;
    gui_pos_track_bounds(stat_x, stat_w, &tx, &tw);
    int ty = gui_pos_origin_y(STAT_Y);
    if (my < ty || my > ty + PROG_GRIP_H) return 0;
    if (mx < tx - 2 || mx > tx + tw + 2) return 0;
    return 1;
}

static int hit_mini_trackbar(int mx, int my) {
    if (my < MINI_TRACKBAR_Y || my > MINI_TRACKBAR_Y + PROG_GRIP_H) return 0;
    if (mx < MINI_TRACKBAR_X - 2 ||
        mx > MINI_TRACKBAR_X + MINI_TRACKBAR_W + 2) return 0;
    return 1;
}

/* ---------------- Main window click dispatch ---------------- */
static void handle_file_menu_popup_click(int mx, int my) {
    int x0 = MENU_FILE_X;
    int y0 = MENU_BAR_H;                 /* was MENU_H */
    int w  = 150;
    int h  = 90;
    if (mx < x0 || mx > x0 + w || my < y0 || my > y0 + h) return;

    int item_h = 28;
    int idx = (my - y0 - 4) / item_h;
    if (idx < 0 || idx > 2) return;

    switch (idx) {
    case 0: pending_dialog = PENDING_LOAD_FILE; break;
    case 1: playlist_editor_open = 1; break;
    case 2: SDL_Event q; q.type = SDL_QUIT; SDL_PushEvent(&q); break;
    }
    menu_open = 0;
}

static void handle_main_click(int mx, int my, int clicks, int mod) {
    (void)clicks; (void)mod;

    /* Popup first: it overlaps everything else. */
    if (menu_open == 1) {
        int x0 = MENU_FILE_X, y0 = MENU_BAR_H, w = 150, h = 90;
        if (mx >= x0 && mx <= x0 + w && my >= y0 && my <= y0 + h) {
            handle_file_menu_popup_click(mx, my);
            return;
        }
        menu_open = 0;
    }

    /* Menu items: they live in the menu box, which is vertically centered
       against the taller icon box. */
    /* Menu items: menu box is now flush with the top of the strip. */
    int mbox_y = 0;
    if (my >= mbox_y && my < mbox_y + MENU_H) {
        if (mx >= MENU_FILE_X && mx <= MENU_FILE_X + MENU_FILE_W) {
            menu_open = (menu_open == 1) ? 0 : 1;
            return;
        }
        if (mx >= MENU_INFO_X && mx <= MENU_INFO_X + MENU_INFO_W) {
            info_dialog_open = !info_dialog_open;
            return;
        }
        if (mx >= MENU_MINI_X && mx <= MENU_MINI_X + MENU_MINI_W) {
            mini_mode = !mini_mode;
            SDL_SetWindowSize(g_window,
                              mini_mode ? MINI_W : g_settings.window_w,
                              mini_mode ? MINI_H : g_settings.window_h);
            return;
        }
    }

    if (info_dialog_open) { info_dialog_open = 0; return; }

    if (mini_mode) {
        if (hit_mini_trackbar(mx, my)) {
            dragging_pos = 1;
            drag_pos_value = gui_mini_pos_from_mouse(mx);
            apply_seek_fraction(drag_pos_value);
            return;
        }
        int b = gui_mini_hit_btn_idx(mx, my);
        if (b >= 0) { transport_action(b); return; }
    } else {
        if (hit_full_trackbar(mx, my)) {
            int stat_x = 340;
            int stat_w = PANEL_X + PANEL_W - stat_x;
            if (stat_w < 1) stat_w = 1;
            dragging_pos = 1;
            drag_pos_value = gui_full_pos_from_mouse(stat_x, stat_w, mx);
            apply_seek_fraction(drag_pos_value);
            return;
        }
        int b = gui_full_hit_btn_idx(mx, my);
        if (b >= 0) { transport_action(b); return; }
    }
}

/* ---------------- Config plumbing ---------------- */

static void config_reload_and_apply(void) {
    int old_sort = g_settings.playlist_sort_mode;
    int old_w    = g_settings.window_w;
    int old_h    = g_settings.window_h;

    config_load(g_config_path);
    apply_verbose_level();

    if (g_settings.playlist_sort_mode != old_sort) {
        playlist_sort_mode = g_settings.playlist_sort_mode;
        playlist_rebuild_view();
    }

    if (g_main_rend && (g_settings.window_w != old_w ||
                        g_settings.window_h != old_h)) {
        SDL_SetWindowSize(g_window, g_settings.window_w, g_settings.window_h);
    }
}

static void config_watch_init(void) {
    if (g_config_path[0] == '\0') return;
    watch_add(g_config_path, 0, WATCH_CONFIG);
}

static void handle_inotify(void) {
    if (inotify_fd < 0) return;
    char buf[4096] __attribute__((aligned(__alignof__(struct inotify_event))));
    for (;;) {
        ssize_t n = read(inotify_fd, buf, sizeof(buf));
        if (n <= 0) break;
        for (char *p = buf; p < buf + n; ) {
            struct inotify_event *ev = (struct inotify_event *)p;
            int idx = -1;
            for (int i = 0; i < watch_table_count; i++)
                if (watch_table[i].used && watch_table[i].wd == ev->wd) { idx = i; break; }
            if (idx >= 0 && watch_table[idx].kind == WATCH_CONFIG) {
                uint32_t m = ev->mask;
                if (m & (IN_DELETE_SELF | IN_MOVE_SELF)) {
                    g_config_ignore_next_write = 1;
                    config_save(g_config_path);
                    watch_remove_index(idx);
                    config_watch_init();
                } else if (m & (IN_CLOSE_WRITE | IN_MOVED_TO | IN_MODIFY)) {
                    if (g_config_ignore_next_write) g_config_ignore_next_write = 0;
                    else config_reload_and_apply();
                }
            }
            p += sizeof(struct inotify_event) + ev->len;
        }
    }
}

static void create_editor_window(void) {
    if (g_editor_win) return;
    g_editor_win = SDL_CreateWindow("Playlist",
                                    SDL_WINDOWPOS_CENTERED, SDL_WINDOWPOS_CENTERED,
                                    EDITOR_W, EDITOR_H, SDL_WINDOW_SHOWN);
    if (!g_editor_win) return;
    g_editor_rend = SDL_CreateRenderer(g_editor_win, -1,
                                       SDL_RENDERER_ACCELERATED | SDL_RENDERER_PRESENTVSYNC);
    if (!g_editor_rend)
        g_editor_rend = SDL_CreateRenderer(g_editor_win, -1, SDL_RENDERER_SOFTWARE);
}

static void destroy_editor_window(void) {
    if (g_editor_rend) { SDL_DestroyRenderer(g_editor_rend); g_editor_rend = NULL; }
    if (g_editor_win)  { SDL_DestroyWindow(g_editor_win);  g_editor_win = NULL; }
}

static void print_usage(const char *argv0) {
    printf("Usage: %s [options] [file]\n"
           "Options:\n"
           "  -h, --help          Show this help and exit\n"
           "  -c, --config PATH   Use PATH as the config file\n"
           "  -d, --debug         Enable debug logging (overrides config)\n"
           "  -s, --set NAME=VAL  Override a config item (repeatable)\n"
           "  -v, --version       Print version and exit\n"
           "  file                Audio file or module to play on startup\n",
           argv0);
}

int main(int argc, char **argv) {
    const char *cli_config = NULL;
    const char *cli_file   = NULL;
    int  cli_debug = 0;
    struct { char *name; char *value; } overrides[32];
    int  override_count = 0;

    static const struct option long_opts[] = {
        {"help",    no_argument,       0, 'h'},
        {"config",  required_argument, 0, 'c'},
        {"debug",   no_argument,       0, 'd'},
        {"set",     required_argument, 0, 's'},
        {"version", no_argument,       0, 'v'},
        {0, 0, 0, 0}
    };

    int opt;
    while ((opt = getopt_long(argc, argv, "hc:ds:v", long_opts, NULL)) != -1) {
        switch (opt) {
        case 'h': print_usage(argv[0]); return 0;
        case 'v': printf("deez\n"); return 0;
        case 'c': cli_config = optarg; break;
        case 'd': cli_debug = 1; break;
        case 's': {
            char *eq = strchr(optarg, '=');
            if (!eq) { fprintf(stderr, "--set requires NAME=VALUE\n"); return 2; }
            if (override_count >= (int)(sizeof(overrides)/sizeof(overrides[0]))) {
                fprintf(stderr, "--set: too many overrides\n"); return 2;
            }
            char *nbuf = strndup(optarg, (size_t)(eq - optarg));
            char *vbuf = strdup(eq + 1);
            if (!nbuf || !vbuf) { free(nbuf); free(vbuf); return 2; }
            overrides[override_count].name  = nbuf;
            overrides[override_count].value = vbuf;
            override_count++;
            break;
        }
        default: print_usage(argv[0]); return 2;
        }
    }
    if (optind < argc) cli_file = argv[optind];

    settings_register();

    if (cli_config) {
        snprintf(g_config_path, sizeof(g_config_path), "%s", cli_config);
    } else {
        settings_default_config_path(g_config_path, sizeof(g_config_path));
    }
    snprintf(g_settings.config_path, sizeof(g_settings.config_path), "%s", g_config_path);

    int load_rc = config_load(g_config_path);
    if (load_rc < 0) {
        fprintf(stderr, "warning: could not load config %s\n", g_config_path);
    } else if (load_rc > 0 && g_settings.debug_mode) {
        fprintf(stderr, "created default config at %s\n", g_config_path);
    }

    if (cli_debug) g_settings.debug_mode = 1;
    for (int i = 0; i < override_count; i++) {
        int rc = config_set(overrides[i].name, overrides[i].value);
        if (rc == -1)
            fprintf(stderr, "unknown config item: %s\n", overrides[i].name);
        else if (rc == -2)
            fprintf(stderr, "bad value for %s: %s\n",
                    overrides[i].name, overrides[i].value);
    }
    apply_verbose_level();

    for (int i = 0; i < override_count; i++) {
        free(overrides[i].name);
        free(overrides[i].value);
    }

    playlist_sort_mode = g_settings.playlist_sort_mode;

    mini_mode = g_settings.start_mini ? 1 : 0;

    ffp_init(g_settings.sample_rate, 2);

    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO | SDL_INIT_TIMER) != 0) {
        fprintf(stderr, "SDL_Init: %s\n", SDL_GetError());
        return 1;
    }

    int win_w = mini_mode ? MINI_W : g_settings.window_w;
    int win_h = mini_mode ? MINI_H : g_settings.window_h;

    g_window = SDL_CreateWindow(" deez ",
                                SDL_WINDOWPOS_CENTERED, SDL_WINDOWPOS_CENTERED,
                                win_w, win_h, SDL_WINDOW_SHOWN);
    if (!g_window) {
        fprintf(stderr, "SDL_CreateWindow: %s\n", SDL_GetError());
        SDL_Quit();
        return 1;
    }

    g_main_rend = SDL_CreateRenderer(g_window, -1,
                                     SDL_RENDERER_ACCELERATED | SDL_RENDERER_PRESENTVSYNC);
    if (!g_main_rend)
        g_main_rend = SDL_CreateRenderer(g_window, -1, SDL_RENDERER_SOFTWARE);
    if (!g_main_rend) {
        fprintf(stderr, "SDL_CreateRenderer: %s\n", SDL_GetError());
        SDL_DestroyWindow(g_window);
        SDL_Quit();
        return 1;
    }

    load_app_icon(g_main_rend);

    SDL_AudioSpec want = {0}, have = {0};
    want.freq     = g_settings.sample_rate;
    want.format   = AUDIO_S16SYS;
    want.channels = 2;
    want.samples  = (Uint16)g_settings.buffer_size;
    want.callback = audio_callback;

    dev = SDL_OpenAudioDevice(NULL, 0, &want, &have, 0);
    if (dev == 0) {
        fprintf(stderr, "SDL_OpenAudioDevice: %s\n", SDL_GetError());
        SDL_DestroyRenderer(g_main_rend);
        SDL_DestroyWindow(g_window);
        SDL_Quit();
        return 1;
    }

    watch_init();
    playlist_migrate_legacy();
    migrate_legacy_sort_and_last();
    playlist_load_sort_mode();
    playlist_load_from_disk();

    if (cli_file) {
        if (!load_module(cli_file))
            LOG("failed to load %s from command line\n", cli_file);
    } else {
        if (!load_last_played_if_in_playlist())
            load_first_playlist_item();
    }

    config_watch_init();

    Uint32 fps_last_ms = SDL_GetTicks();
    int    fps_frames  = 0;
    int    fps_value   = 0;

    int running = 1;
    while (running) {
        handle_inotify();

        SDL_Event e;
        while (SDL_PollEvent(&e)) {
            if (e.type == SDL_QUIT) { running = 0; break; }
            if (e.type == SDL_WINDOWEVENT &&
                e.window.event == SDL_WINDOWEVENT_CLOSE) {
                if (g_editor_win && e.window.windowID == SDL_GetWindowID(g_editor_win)) {
                    playlist_editor_open = 0;
                } else {
                    running = 0;
                }
                continue;
            }
            if (e.type == SDL_MOUSEMOTION) {
                mouse_x = e.motion.x;
                mouse_y = e.motion.y;
                /* Live-update seek while dragging a trackbar. */
                if (dragging_pos && left_mouse_down) {
                    if (mini_mode) {
                        drag_pos_value = gui_mini_pos_from_mouse(mouse_x);
                    } else {
                        int stat_x = 340;
                        int stat_w = PANEL_X + PANEL_W - stat_x;
                        if (stat_w < 1) stat_w = 1;
                        drag_pos_value = gui_full_pos_from_mouse(stat_x, stat_w, mouse_x);
                    }
                    apply_seek_fraction(drag_pos_value);
                }
            }
            if (e.type == SDL_MOUSEBUTTONDOWN && e.button.button == SDL_BUTTON_LEFT) {
                left_mouse_down = 1;
                mouse_x = e.button.x;
                mouse_y = e.button.y;
                if (playlist_editor_open && g_editor_win &&
                    e.button.windowID == SDL_GetWindowID(g_editor_win)) {
                    playlist_editor_handle_click(e.button.x, e.button.y,
                                                 e.button.clicks, 0);
                } else if (!g_editor_win ||
                           e.button.windowID != SDL_GetWindowID(g_editor_win)) {
                    handle_main_click(e.button.x, e.button.y,
                                      e.button.clicks, 0);
                }
            }
            if (e.type == SDL_MOUSEBUTTONUP && e.button.button == SDL_BUTTON_LEFT) {
                left_mouse_down = 0;
                dragging_pos = 0;
            }
            if (e.type == SDL_KEYDOWN) {
                switch (e.key.keysym.sym) {
                case SDLK_ESCAPE:
                    if (info_dialog_open) { info_dialog_open = 0; break; }
                    if (menu_open) { menu_open = 0; break; }
                    running = 0;
                    break;
                case SDLK_SPACE:
                    transport_action(is_playing && !paused ? 2 : 1);
                    break;
                case SDLK_s:
                    transport_action(2);
                    break;
                case SDLK_TAB:
                    mini_mode = !mini_mode;
                    SDL_SetWindowSize(g_window,
                                      mini_mode ? MINI_W : g_settings.window_w,
                                      mini_mode ? MINI_H : g_settings.window_h);
                    break;
                case SDLK_m: menu_open = !menu_open; break;
                case SDLK_p: playlist_editor_open = !playlist_editor_open; break;
                case SDLK_i: info_dialog_open = !info_dialog_open; break;
                default: break;
                }
            }
        }

        if (!left_mouse_down && pending_dialog != PENDING_NONE) {
            enum PendingDialog which = pending_dialog;
            pending_dialog = PENDING_NONE;
            dialog_begin();
            if (which == PENDING_LOAD_FILE) {
                char picked[PATH_MAX];
                if (native_dialog_open_file("Open audio file", picked, sizeof(picked))) {
                    load_module(picked);
                }
            } else if (which == PENDING_LOAD_FILES) {
                char *paths[256];
                int n = native_dialog_open_files("Add files", paths, 256);
                for (int i = 0; i < n; i++) { playlist_add_path(paths[i]); free(paths[i]); }
            } else if (which == PENDING_ADD_FOLDER) {
                char folder[PATH_MAX];
                if (native_dialog_open_folder("Add folder", folder, sizeof(folder))) {
                    playlist_add_folder_recursive(folder);
                    playlist_rebuild_view();
                    playlist_save_to_disk();
                    watch_resync_playlist();
                }
            }
            dialog_end();
        }

        if (playlist_editor_open && !g_editor_win) create_editor_window();

        struct xmp_module_info mi;
        struct xmp_frame_info  fi;
        memset(&mi, 0, sizeof(mi));
        memset(&fi, 0, sizeof(fi));
        if (current_backend == BACKEND_XMP && ctx && is_playing) {
            xmp_get_module_info(ctx, &mi);
            xmp_get_frame_info(ctx, &fi);
        }

        for (int i = 0; i < 4; i++) channel_peak_render[i] = channel_peak[i];
        memcpy(vis_render_buffer, vis_buffer, sizeof(vis_render_buffer));

        PlayerState ps;
        build_player_state(&ps, &mi, &fi);

        SDL_SetRenderDrawColor(g_main_rend, 70, 85, 110, 255);
        SDL_RenderClear(g_main_rend);

        if (mini_mode) gui_draw_mini_player(g_main_rend, &ps);
        else           gui_draw_full_tracker(g_main_rend, &ps);

        if (info_dialog_open) gui_draw_info_dialog(g_main_rend);

        if (g_settings.show_fps) {
            Uint32 now = SDL_GetTicks();
            fps_frames++;
            if (now - fps_last_ms >= 500) {
                fps_value = (int)(fps_frames * 1000.0 / (now - fps_last_ms) + 0.5);
                fps_frames = 0;
                fps_last_ms = now;
            }
            gui_draw_fps_overlay(g_main_rend, fps_value);
        }

        SDL_RenderPresent(g_main_rend);

        if (playlist_editor_open && g_editor_rend) {
            gui_draw_playlist_editor_window(g_editor_rend);
            SDL_RenderPresent(g_editor_rend);
        }
        if (!playlist_editor_open && g_editor_win) destroy_editor_window();

        SDL_Delay(1);
    }

    stop_and_unload();
    watch_shutdown();
    destroy_editor_window();
    if (g_icon_tex) SDL_DestroyTexture(g_icon_tex);
    SDL_CloseAudioDevice(dev);
    SDL_DestroyRenderer(g_main_rend);
    SDL_DestroyWindow(g_window);
    ffp_shutdown();
    SDL_Quit();
    return 0;
}
