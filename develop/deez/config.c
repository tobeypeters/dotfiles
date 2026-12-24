#include "config.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <ctype.h>
#include <math.h>
#include <errno.h>
#include <sys/stat.h>
#include <sys/types.h>

#define CFG_MAX_TABLES 8

static ConfigTable *g_tables[CFG_MAX_TABLES];
static int          g_table_count = 0;

/* ---------- helpers ---------- */

static char *trim(char *s) {
    while (*s && isspace((unsigned char)*s)) s++;
    if (!*s) return s;
    char *e = s + strlen(s) - 1;
    while (e > s && isspace((unsigned char)*e)) *e-- = '\0';
    return s;
}

static int parse_bool(const char *v, int *out) {
    if (!strcasecmp(v, "1") || !strcasecmp(v, "true") ||
        !strcasecmp(v, "yes") || !strcasecmp(v, "on"))  { *out = 1; return 1; }
    if (!strcasecmp(v, "0") || !strcasecmp(v, "false") ||
        !strcasecmp(v, "no")  || !strcasecmp(v, "off")) { *out = 0; return 1; }
    return 0;
}

static int mkdir_p(const char *path) {
    char tmp[1024];
    size_t n = strlen(path);
    if (n == 0 || n >= sizeof(tmp)) return -1;
    memcpy(tmp, path, n + 1);

    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            if (mkdir(tmp, 0755) != 0 && errno != EEXIST) return -1;
            *p = '/';
        }
    }
    if (mkdir(tmp, 0755) != 0 && errno != EEXIST) return -1;
    return 0;
}

static int mkdir_parent(const char *file_path) {
    char dir[1024];
    size_t n = strlen(file_path);
    if (n == 0 || n >= sizeof(dir)) return -1;
    memcpy(dir, file_path, n + 1);
    char *slash = strrchr(dir, '/');
    if (!slash) return 0;               /* no directory component */
    *slash = '\0';
    if (!dir[0]) return 0;              /* e.g. "/foo" -> "/" already exists */
    return mkdir_p(dir);
}

/* ---------- item lookups ---------- */

static ConfigItem *find_item(const char *name) {
    for (int t = 0; t < g_table_count; t++) {
        ConfigTable *tab = g_tables[t];
        for (int i = 0; i < tab->count; i++)
            if (strcmp(tab->items[i].name, name) == 0)
                return &tab->items[i];
    }
    return NULL;
}

int config_has(const char *name) { return find_item(name) != NULL; }

/* ---------- value application ---------- */

static int apply_bool(ConfigItem *it, const char *v) {
    int b;
    if (!parse_bool(v, &b)) return 0;
    *(int *)it->value = b;
    return 1;
}

static int apply_int(ConfigItem *it, const char *v) {
    char *end = NULL;
    errno = 0;
    long n = strtol(v, &end, 0);
    if (errno || end == v) return 0;
    while (*end && isspace((unsigned char)*end)) end++;
    if (*end) return 0;
    if (it->has_range) {
        if (n < (long)it->min) n = (long)it->min;
        if (n > (long)it->max) n = (long)it->max;
    }
    *(int *)it->value = (int)n;
    return 1;
}

static int apply_float(ConfigItem *it, const char *v) {
    char *end = NULL;
    errno = 0;
    double d = strtod(v, &end);
    if (errno || end == v) return 0;
    while (*end && isspace((unsigned char)*end)) end++;
    if (*end) return 0;
    if (it->has_range) {
        if (d < it->min) d = it->min;
        if (d > it->max) d = it->max;
    }
    *(float *)it->value = (float)d;
    return 1;
}

static int apply_string(ConfigItem *it, const char *v) {
    size_t n = strlen(v);
    if (n >= it->max_len) return 0;
    memcpy(it->value, v, n + 1);
    return 1;
}

static int apply_enum(ConfigItem *it, const char *v) {
    for (int i = 0; i < it->enum_count; i++)
        if (!strcasecmp(v, it->enum_names[i])) {
            *(int *)it->value = it->enum_values[i];
            return 1;
        }
    return 0;
}

static int apply_value(ConfigItem *it, const char *v) {
    switch (it->type) {
    case CFG_BOOL:   return apply_bool(it, v);
    case CFG_INT:    return apply_int(it, v);
    case CFG_FLOAT:  return apply_float(it, v);
    case CFG_STRING: return apply_string(it, v);
    case CFG_ENUM:   return apply_enum(it, v);
    }
    return 0;
}

/* ---------- reset / register ---------- */

static void reset_one(ConfigItem *it) {
    switch (it->type) {
    case CFG_BOOL:
    case CFG_INT:
    case CFG_ENUM:
        *(int *)it->value = *(const int *)it->def_value;
        break;
    case CFG_FLOAT:
        *(float *)it->value = *(const float *)it->def_value;
        break;
    case CFG_STRING: {
        const char *def = (const char *)it->def_value;
        snprintf((char *)it->value, it->max_len, "%s", def ? def : "");
        break;
    }
    }
}

void config_reset_all(void) {
    for (int t = 0; t < g_table_count; t++) {
        ConfigTable *tab = g_tables[t];
        for (int i = 0; i < tab->count; i++)
            reset_one(&tab->items[i]);
    }
}

int config_register(ConfigTable *table) {
    if (!table || !table->items || table->count <= 0) return -1;
    if (g_table_count >= CFG_MAX_TABLES) return -1;

    /* Reject duplicate names across all tables so lookups stay unambiguous. */
    for (int i = 0; i < table->count; i++) {
        for (int j = i + 1; j < table->count; j++)
            if (strcmp(table->items[i].name, table->items[j].name) == 0)
                return -1;
        if (find_item(table->items[i].name)) return -1;
    }

    g_tables[g_table_count++] = table;

    /* Seed live values from defaults immediately, so a failed load leaves
       a sane state. */
    for (int i = 0; i < table->count; i++)
        reset_one(&table->items[i]);
    return 0;
}

/* ---------- load / save ---------- */

static int write_defaults(const char *path);

int config_load(const char *path) {
    FILE *f = fopen(path, "r");
    if (!f) {
        if (errno == ENOENT) {
            /* Missing file: seed defaults and create it. */
            config_reset_all();
            if (write_defaults(path) != 0) return -1;
            return 1;
        }
        return -1;
    }

    /* Apply directly onto live values; unknown / malformed lines leave the
       current value intact. This makes hot-reload safe. */
    char line[4096];
    while (fgets(line, sizeof(line), f)) {
        size_t n = strlen(line);
        while (n > 0 && (line[n-1] == '\n' || line[n-1] == '\r'))
            line[--n] = '\0';

        char *s = trim(line);
        if (!*s || *s == '#' || *s == ';') continue;

        char *eq = strchr(s, '=');
        if (!eq) continue;
        *eq = '\0';
        char *name = trim(s);
        char *val  = trim(eq + 1);
        if (!*name) continue;

        ConfigItem *it = find_item(name);
        if (!it) continue;                 /* unknown: ignore, keeps state */
        apply_value(it, val);              /* bad value: keeps state */
    }
    fclose(f);
    return 0;
}

/* ---------- enum name for save ---------- */

static const char *enum_name_for(const ConfigItem *it, int v) {
    for (int i = 0; i < it->enum_count; i++)
        if (it->enum_values[i] == v) return it->enum_names[i];
    return it->enum_count ? it->enum_names[0] : "";
}

static int write_defaults(const char *path) {
    /* Defaults were just seeded into live values; write those. */
    if (mkdir_parent(path) != 0) return -1;
    FILE *f = fopen(path, "w");
    if (!f) return -1;

    fprintf(f, "# deez configuration\n");
    fprintf(f, "# Booleans: 0/1 or true/false/yes/no/on/off\n");
    fprintf(f, "# Lines starting with '#' or ';' are comments.\n\n");

    for (int t = 0; t < g_table_count; t++) {
        ConfigTable *tab = g_tables[t];
        for (int i = 0; i < tab->count; i++) {
            ConfigItem *it = &tab->items[i];
            fprintf(f, "%s = ", it->name);
            switch (it->type) {
            case CFG_BOOL:
                fprintf(f, "%d\n", *(int *)it->value ? 1 : 0);
                break;
            case CFG_INT:
                fprintf(f, "%d\n", *(int *)it->value);
                break;
            case CFG_FLOAT:
                fprintf(f, "%g\n", (double)*(float *)it->value);
                break;
            case CFG_STRING:
                fprintf(f, "%s\n", (char *)it->value);
                break;
            case CFG_ENUM:
                fprintf(f, "%s\n", enum_name_for(it, *(int *)it->value));
                break;
            }
        }
    }
    fclose(f);
    return 0;
}

int config_save(const char *path) {
    if (mkdir_parent(path) != 0) return -1;
    FILE *f = fopen(path, "w");
    if (!f) return -1;

    fprintf(f, "# deez configuration\n");
    fprintf(f, "# Booleans: 0/1 or true/false/yes/no/on/off\n");
    fprintf(f, "# Lines starting with '#' or ';' are comments.\n\n");

    for (int t = 0; t < g_table_count; t++) {
        ConfigTable *tab = g_tables[t];
        for (int i = 0; i < tab->count; i++) {
            ConfigItem *it = &tab->items[i];
            fprintf(f, "%s = ", it->name);
            switch (it->type) {
            case CFG_BOOL:   fprintf(f, "%d\n", *(int *)it->value ? 1 : 0); break;
            case CFG_INT:    fprintf(f, "%d\n", *(int *)it->value); break;
            case CFG_FLOAT:  fprintf(f, "%g\n", (double)*(float *)it->value); break;
            case CFG_STRING: fprintf(f, "%s\n", (char *)it->value); break;
            case CFG_ENUM:   fprintf(f, "%s\n", enum_name_for(it, *(int *)it->value)); break;
            }
        }
    }
    fclose(f);
    return 0;
}

/* ---------- single-item access ---------- */

int config_set(const char *name, const char *value) {
    ConfigItem *it = find_item(name);
    if (!it) return -1;
    return apply_value(it, value) ? 0 : -2;
}

int config_get_string(const char *name, char *out, size_t outsz) {
    ConfigItem *it = find_item(name);
    if (!it || !out || outsz == 0) return -1;
    switch (it->type) {
    case CFG_BOOL:
        snprintf(out, outsz, "%d", *(int *)it->value ? 1 : 0);
        break;
    case CFG_INT:
        snprintf(out, outsz, "%d", *(int *)it->value);
        break;
    case CFG_FLOAT:
        snprintf(out, outsz, "%g", (double)*(float *)it->value);
        break;
    case CFG_STRING:
        snprintf(out, outsz, "%s", (char *)it->value);
        break;
    case CFG_ENUM:
        snprintf(out, outsz, "%s", enum_name_for(it, *(int *)it->value));
        break;
    }
    return 0;
}
