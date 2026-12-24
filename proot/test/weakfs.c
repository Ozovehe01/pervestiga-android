// weakfs FOLDER MOUNTPOINT: shows a folder the way Android shows its shared storage to an app: no links, no permissions to set,
// nothing in it runs, no locks. For scripts/test-phone-files.sh, which runs where there is no Android.
#define FUSE_USE_VERSION 31
#define _GNU_SOURCE
#include <fuse.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <dirent.h>
#include <sys/stat.h>
#include <sys/file.h>
#include <sys/statvfs.h>
#include <stdio.h>
static char base[1024];
#define P char p[4096]; snprintf(p, sizeof p, "%s%s", base, path)
#define R(x) return (x) < 0 ? -errno : 0
static void look(struct stat *s) { s->st_uid = 10200; s->st_gid = 1023; s->st_mode = S_ISDIR(s->st_mode) ? S_IFDIR | 02770 : S_IFREG | 0660; }
static int w_getattr(const char *path, struct stat *s, struct fuse_file_info *f) { P; int r = f ? fstat(f->fh, s) : lstat(p, s); if (r < 0) return -errno; look(s); return 0; }
static int w_mkdir(const char *path, mode_t m) { P; R(mkdir(p, 0777)); }
static int w_unlink(const char *path) { P; R(unlink(p)); }
static int w_rmdir(const char *path) { P; R(rmdir(p)); }
static int w_rename(const char *path, const char *to, unsigned fl) { P; char q[4096]; snprintf(q, sizeof q, "%s%s", base, to); if (fl) return -EINVAL; R(rename(p, q)); }
static int w_truncate(const char *path, off_t n, struct fuse_file_info *f) { P; R(f ? ftruncate(f->fh, n) : truncate(p, n)); }
static int w_chmod(const char *path, mode_t m, struct fuse_file_info *f) { return 0; }
static int w_utimens(const char *path, const struct timespec t[2], struct fuse_file_info *f) { P; R(utimensat(AT_FDCWD, p, t, 0)); }
static int w_open(const char *path, struct fuse_file_info *f) { P; int d = open(p, f->flags & ~O_NOFOLLOW); if (d < 0) return -errno; f->fh = d; return 0; }
static int w_create(const char *path, mode_t m, struct fuse_file_info *f) { P; int d = open(p, f->flags | O_CREAT, 0666); if (d < 0) return -errno; f->fh = d; return 0; }
static int w_read(const char *path, char *b, size_t n, off_t o, struct fuse_file_info *f) { ssize_t r = pread(f->fh, b, n, o); return r < 0 ? -errno : r; }
static int w_write(const char *path, const char *b, size_t n, off_t o, struct fuse_file_info *f) { ssize_t r = pwrite(f->fh, b, n, o); return r < 0 ? -errno : r; }
static int w_release(const char *path, struct fuse_file_info *f) { close(f->fh); return 0; }
static int w_fsync(const char *path, int d, struct fuse_file_info *f) { R(fsync(f->fh)); }
static int w_statfs(const char *path, struct statvfs *s) { P; R(statvfs(p, s)); }
static int w_readdir(const char *path, void *b, fuse_fill_dir_t fill, off_t o, struct fuse_file_info *f, enum fuse_readdir_flags fl) {
  P; DIR *d = opendir(p); if (!d) return -errno; struct dirent *e;
  while ((e = readdir(d))) { struct stat s = {0}; s.st_ino = e->d_ino; s.st_mode = e->d_type << 12; if (fill(b, e->d_name, &s, 0, 0)) break; }
  closedir(d); return 0; }
static int w_no(const char *a, const char *b) { return -EACCES; }
static int w_link(const char *a, const char *b) { return -EPERM; }
static int w_mknod(const char *path, mode_t m, dev_t d) { return -EACCES; }
static int w_flock(const char *path, struct fuse_file_info *f, int op) { return -ENOSYS; }
static const struct fuse_operations ops = { .getattr = w_getattr, .symlink = w_no, .link = w_link, .mknod = w_mknod, .flock = w_flock, .mkdir = w_mkdir, .unlink = w_unlink, .rmdir = w_rmdir, .rename = w_rename, .truncate = w_truncate, .chmod = w_chmod, .utimens = w_utimens, .open = w_open, .create = w_create, .read = w_read, .write = w_write, .release = w_release, .fsync = w_fsync, .statfs = w_statfs, .readdir = w_readdir };
int main(int c, char **v) { snprintf(base, sizeof base, "%s", v[1]); v[1] = v[0]; return fuse_main(c - 1, v + 1, &ops, 0); }
