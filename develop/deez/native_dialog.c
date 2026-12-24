#include "native_dialog.h"

#include <gtk/gtk.h>
#include <stdlib.h>
#include <string.h>

/* GTK requires gtk_init() before any dialog. We call it lazily on first use
   so the program doesn't pay the GTK startup cost if the user never opens
   a dialog. */
static int gtk_ready = 0;

static void ensure_gtk(void) {
    if (gtk_ready) return;
    /* gtk_init_check lets us proceed without a display; dialogs will just
       fail. gtk_init() would abort the process. */
    if (gtk_init_check(NULL, NULL)) gtk_ready = 1;
}

int native_dialog_open_file(const char *title, char *out, size_t outsz) {
    ensure_gtk();
    if (!gtk_ready || !out || outsz == 0) return 0;

    GtkWidget *dlg = gtk_file_chooser_dialog_new(
        title ? title : "Open File",
        NULL,
        GTK_FILE_CHOOSER_ACTION_OPEN,
        "_Cancel", GTK_RESPONSE_CANCEL,
        "_Open",   GTK_RESPONSE_ACCEPT,
        NULL);

    GtkFileFilter *filter = gtk_file_filter_new();
    gtk_file_filter_set_name(filter, "Audio & modules");
    gtk_file_filter_add_pattern(filter, "*.mp3");
    gtk_file_filter_add_pattern(filter, "*.flac");
    gtk_file_filter_add_pattern(filter, "*.ogg");
    gtk_file_filter_add_pattern(filter, "*.opus");
    gtk_file_filter_add_pattern(filter, "*.wav");
    gtk_file_filter_add_pattern(filter, "*.m4a");
    gtk_file_filter_add_pattern(filter, "*.aac");
    gtk_file_filter_add_pattern(filter, "*.mod");
    gtk_file_filter_add_pattern(filter, "*.xm");
    gtk_file_filter_add_pattern(filter, "*.s3m");
    gtk_file_filter_add_pattern(filter, "*.it");
    gtk_file_chooser_add_filter(GTK_FILE_CHOOSER(dlg), filter);

    GtkFileFilter *all = gtk_file_filter_new();
    gtk_file_filter_set_name(all, "All files");
    gtk_file_filter_add_pattern(all, "*");
    gtk_file_chooser_add_filter(GTK_FILE_CHOOSER(dlg), all);

    int ok = 0;
    if (gtk_dialog_run(GTK_DIALOG(dlg)) == GTK_RESPONSE_ACCEPT) {
        char *path = gtk_file_chooser_get_filename(GTK_FILE_CHOOSER(dlg));
        if (path) {
            snprintf(out, outsz, "%s", path);
            g_free(path);
            ok = 1;
        }
    }
    gtk_widget_destroy(dlg);
    while (gtk_events_pending()) gtk_main_iteration_do(FALSE);
    return ok;
}

int native_dialog_open_files(const char *title, char **out, int max_paths) {
    ensure_gtk();
    if (!gtk_ready || !out || max_paths <= 0) return 0;

    GtkWidget *dlg = gtk_file_chooser_dialog_new(
        title ? title : "Add Files",
        NULL,
        GTK_FILE_CHOOSER_ACTION_OPEN,
        "_Cancel", GTK_RESPONSE_CANCEL,
        "_Add",    GTK_RESPONSE_ACCEPT,
        NULL);
    gtk_file_chooser_set_select_multiple(GTK_FILE_CHOOSER(dlg), TRUE);

    GtkFileFilter *filter = gtk_file_filter_new();
    gtk_file_filter_set_name(filter, "Audio & modules");
    gtk_file_filter_add_pattern(filter, "*.mp3");
    gtk_file_filter_add_pattern(filter, "*.flac");
    gtk_file_filter_add_pattern(filter, "*.ogg");
    gtk_file_filter_add_pattern(filter, "*.opus");
    gtk_file_filter_add_pattern(filter, "*.wav");
    gtk_file_filter_add_pattern(filter, "*.m4a");
    gtk_file_filter_add_pattern(filter, "*.aac");
    gtk_file_filter_add_pattern(filter, "*.mod");
    gtk_file_filter_add_pattern(filter, "*.xm");
    gtk_file_filter_add_pattern(filter, "*.s3m");
    gtk_file_filter_add_pattern(filter, "*.it");
    gtk_file_chooser_add_filter(GTK_FILE_CHOOSER(dlg), filter);

    GtkFileFilter *all = gtk_file_filter_new();
    gtk_file_filter_set_name(all, "All files");
    gtk_file_filter_add_pattern(all, "*");
    gtk_file_chooser_add_filter(GTK_FILE_CHOOSER(dlg), all);

    int count = 0;
    if (gtk_dialog_run(GTK_DIALOG(dlg)) == GTK_RESPONSE_ACCEPT) {
        GSList *list = gtk_file_chooser_get_filenames(GTK_FILE_CHOOSER(dlg));
        for (GSList *it = list; it && count < max_paths; it = it->next) {
            out[count++] = strdup((char *)it->data);
        }
        g_slist_free_full(list, g_free);
    }
    gtk_widget_destroy(dlg);
    while (gtk_events_pending()) gtk_main_iteration_do(FALSE);
    return count;
}

int native_dialog_open_folder(const char *title, char *out, size_t outsz) {
    ensure_gtk();
    if (!gtk_ready || !out || outsz == 0) return 0;

    GtkWidget *dlg = gtk_file_chooser_dialog_new(
        title ? title : "Add Folder",
        NULL,
        GTK_FILE_CHOOSER_ACTION_SELECT_FOLDER,
        "_Cancel", GTK_RESPONSE_CANCEL,
        "_Add",    GTK_RESPONSE_ACCEPT,
        NULL);

    int ok = 0;
    if (gtk_dialog_run(GTK_DIALOG(dlg)) == GTK_RESPONSE_ACCEPT) {
        char *path = gtk_file_chooser_get_filename(GTK_FILE_CHOOSER(dlg));
        if (path) {
            snprintf(out, outsz, "%s", path);
            g_free(path);
            ok = 1;
        }
    }
    gtk_widget_destroy(dlg);
    while (gtk_events_pending()) gtk_main_iteration_do(FALSE);
    return ok;
}
