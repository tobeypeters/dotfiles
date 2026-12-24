#ifndef CONFIG_H
#define CONFIG_H

#include <stddef.h>

typedef enum {
    CFG_BOOL,
    CFG_INT,
    CFG_FLOAT,
    CFG_STRING,   /* fixed char buffer, sized by max_len */
    CFG_ENUM,     /* int with a fixed set of allowed string names */
} ConfigType;

typedef struct ConfigItem {
    const char *name;
    ConfigType  type;
    void       *value;       /* pointer into the live settings struct */
    const void *def_value;   /* pointer to the default */
    size_t      max_len;     /* for CFG_STRING */

    /* CFG_INT / CFG_FLOAT range (inclusive). has_range = 0 disables. */
    int         has_range;
    double      min;
    double      max;

    /* CFG_ENUM: parallel arrays of names and int values */
    const char *const *enum_names;
    const int         *enum_values;
    int               enum_count;
} ConfigItem;

typedef struct ConfigTable {
    ConfigItem *items;
    int         count;
} ConfigTable;

int  config_register(ConfigTable *table);
void config_reset_all(void);

/* Parse `path`. If the file does not exist it is created with defaults.
   Returns: 1 = file created with defaults, 0 = existing file parsed,
   -1 = hard error (couldn't write defaults). */
int  config_load(const char *path);

/* Write current values to `path` with comments. 0 on success. */
int  config_save(const char *path);

/* Set one item by name. 0 = ok, -1 = unknown name, -2 = bad value. */
int  config_set(const char *name, const char *value);

/* Read current value of one item as text. 0 = ok, -1 = unknown. */
int  config_get_string(const char *name, char *out, size_t outsz);

/* True if any registered table contains this name. */
int  config_has(const char *name);

#endif
