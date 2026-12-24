#ifndef NATIVE_DIALOG_H
#define NATIVE_DIALOG_H

#include <stddef.h>

/* Prompt the user for a single file. Returns 1 on success (path written
   into out), 0 on cancel/error. */
int native_dialog_open_file(const char *title, char *out, size_t outsz);

/* Prompt the user for one or more files. Returns the number written into
   out (0 on cancel/error). Each returned path must be freed by the caller
   with free(). out must have room for max_paths pointers. */
int native_dialog_open_files(const char *title, char **out, int max_paths);

/* Prompt the user for a directory. Returns 1 on success (path written
   into out), 0 on cancel/error. */
int native_dialog_open_folder(const char *title, char *out, size_t outsz);

#endif
