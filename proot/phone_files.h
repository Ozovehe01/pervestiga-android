#ifndef PHONE_FILES_H
#define PHONE_FILES_H

#include <stdbool.h>
#include <sys/stat.h>

/* See phone_files.c.  Every path is a host path.  */
extern bool phone_files_enabled(void);
extern bool is_phone_path(const char *path);
extern int read_phone_link(const char *path, const struct stat *statl, char *target);
extern int refuse_phone_hard_link(const char *old_path, const char *new_path);

#endif /* PHONE_FILES_H */
