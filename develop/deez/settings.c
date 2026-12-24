#include "settings.h"
#include "config.h"
#include "gui.h"          /* WIN_W, WIN_H */

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <pwd.h>

Settings g_settings;

static const int def_debug        = 0;
static const int def_window_w     = WIN_W;
static const int def_window_h     = WIN_H;
static const int def_sample_rate  = 44100;
static const int def_buffer_size  = 2048;
static const int def_mini_mode    = 0;
static const int def_start_mini   = 0;
static const int def_show_fps     = 0;
static const int def_sort_mode    = 0;

static const char *const sort_names[]  = { "manual", "az", "za", "type" };
static const int         sort_values[] = { 0, 1, 2, 3 };

static ConfigItem g_items[] = {
    { "debug_mode",   CFG_BOOL,   &g_settings.debug_mode,   &def_debug,       0, 0, 0,    0,      NULL, NULL, 0 },
    { "window_w",     CFG_INT,    &g_settings.window_w,     &def_window_w,    0, 1, 320,  7680,   NULL, NULL, 0 },
    { "window_h",     CFG_INT,    &g_settings.window_h,     &def_window_h,    0, 1, 240,  4320,   NULL, NULL, 0 },
    { "sample_rate",  CFG_INT,    &g_settings.sample_rate,  &def_sample_rate, 0, 1, 8000, 192000, NULL, NULL, 0 },
    { "buffer_size",  CFG_INT,    &g_settings.buffer_size,  &def_buffer_size, 0, 1, 256,  8192,   NULL, NULL, 0 },
    { "mini_mode",    CFG_BOOL,   &g_settings.mini_mode,    &def_mini_mode,   0, 0, 0,    0,      NULL, NULL, 0 },
    { "start_mini",   CFG_BOOL,   &g_settings.start_mini,   &def_start_mini,  0, 0, 0,    0,      NULL, NULL, 0 },
    { "show_fps",     CFG_BOOL,   &g_settings.show_fps,     &def_show_fps,    0, 0, 0,    0,      NULL, NULL, 0 },
    { "playlist_sort_mode", CFG_ENUM,
                                  &g_settings.playlist_sort_mode,
                                                         &def_sort_mode,   0, 0, 0,    0,
                                  sort_names, sort_values, 4 },
    { "icon_path",    CFG_STRING,  g_settings.icon_path,    "icon.png",
                                  sizeof(g_settings.icon_path), 0, 0, 0,    NULL, NULL, 0 },
    { "last_played",  CFG_STRING,  g_settings.last_played,  "",
                                  sizeof(g_settings.last_played), 0, 0, 0, NULL, NULL, 0 },
};

static ConfigTable g_table = { g_items, (int)(sizeof(g_items) / sizeof(g_items[0])) };

void settings_register(void) {
    snprintf(g_settings.icon_path,   sizeof(g_settings.icon_path),   "%s", "icon.png");
    snprintf(g_settings.config_path, sizeof(g_settings.config_path), "%s", "");
    snprintf(g_settings.last_played, sizeof(g_settings.last_played), "%s", "");
    config_register(&g_table);
}

int settings_default_config_path(char *out, size_t outsz) {
    if (!out || outsz == 0) return -1;
    const char *home = getenv("HOME");
    if (!home || !home[0]) {
        struct passwd *pw = getpwuid(getuid());
        if (pw) home = pw->pw_dir;
    }
    if (!home || !home[0]) home = ".";
    snprintf(out, outsz, "%s/.config/deez/config.ini", home);
    return 0;
}
