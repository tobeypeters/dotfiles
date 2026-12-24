#ifndef SETTINGS_H
#define SETTINGS_H

#include <stddef.h>
#include <limits.h>

#ifndef PATH_MAX
#define PATH_MAX 4096
#endif

typedef struct {
    int  debug_mode;
    int  window_w;
    int  window_h;
    int  sample_rate;
    int  buffer_size;
    int  mini_mode;
    int  start_mini;
    int  show_fps;
    int  playlist_sort_mode;
    char icon_path[PATH_MAX];
    char config_path[PATH_MAX];
    char last_played[PATH_MAX];
} Settings;

extern Settings g_settings;

void settings_register(void);
int  settings_default_config_path(char *out, size_t outsz);

#endif
