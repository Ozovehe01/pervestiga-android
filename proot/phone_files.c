/* -*- c-set-style: "K&R"; c-basic-offset: 8 -*-
 *
 * Added to PRoot for Pervestiga, under PRoot's own licence:
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation; either version 2 of the
 * License, or (at your option) any later version.
 *
 * What a phone keeps the user's own files on isn't a Linux disk: Android
 * gives it to applications as one owner and one mode for everything, with
 * no links, no locks, and nothing that can be run.  Programs expect all of
 * that of the folder they work in, so this extension provides it for the
 * folders named by $PROOT_PHONE_FILES (host paths, separated by ":"):
 *
 * - a symbolic link is a small file that says where it goes, and which any
 *   application of the phone can read; it is a link for the tracees;
 * - everything belongs to root, who may read, write and run it;
 * - what is mapped to be executed is copied in memory, as the kernel
 *   refuses to map it from there;
 * - flock(2) is made with the locks that do work there;
 * - link(2) says it isn't supported, as on any such disk, instead of being
 *   faked with files moved around: programs then rename or copy.
 */

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/mman.h>
#include <sys/sysmacros.h>
#include <time.h>
#include <unistd.h>

#include "extension/extension.h"
#include "extension/phone_files/phone_files.h"
#include "path/path.h"
#include "syscall/chain.h"
#include "syscall/syscall.h"
#include "syscall/sysnum.h"
#include "tracee/abi.h"
#include "tracee/mem.h"
#include "tracee/reg.h"
#include "tracee/statx.h"
#include "tracee/tracee.h"

#define MAX_FOLDERS 8

static struct {
	char path[PATH_MAX];
	size_t length;
	dev_t device;
	bool known;
} folders[MAX_FOLDERS];
static size_t nb_folders;

/* A link has one of these two sizes, hence nearly no other file has to be
 * opened to know that it isn't one.  */
#define LINK_HEADER "This is a link made in a Linux terminal. It leads to:\n"
#define LINK_HEADER_LENGTH (sizeof(LINK_HEADER) - 1)
#define SHORT_LINK 509
#define LONG_LINK (LINK_HEADER_LENGTH + PATH_MAX + 1)

#ifndef F_OFD_SETLK
#define F_OFD_SETLK 37
#define F_OFD_SETLKW 38
#endif

typedef struct {
	/* The syscall was answered at the enter stage.  */
	bool answered;
	int answer;
} PhoneFilesConfig;

static void read_folders(void)
{
	const char *cursor = getenv("PROOT_PHONE_FILES");

	while (cursor != NULL && *cursor != '\0' && nb_folders < MAX_FOLDERS) {
		size_t length = strcspn(cursor, ":");
		const char *next = cursor + length + (cursor[length] == ':');

		while (length > 1 && cursor[length - 1] == '/')
			length--;
		if (cursor[0] == '/' && length > 1 && length < PATH_MAX) {
			memcpy(folders[nb_folders].path, cursor, length);
			folders[nb_folders].path[length] = '\0';
			folders[nb_folders].length = length;
			nb_folders++;
		}
		cursor = next;
	}
}

bool phone_files_enabled(void)
{
	return nb_folders != 0;
}

/**
 * Remember on which device each folder is: that's how files are known to
 * be there when there's no path.  It may change, a card can be put in the
 * phone while tracees run.
 */
static void find_devices(void)
{
	static time_t last;
	struct timespec now;
	struct stat statl;
	size_t i;

	if (clock_gettime(CLOCK_MONOTONIC, &now) == 0) {
		if (last == now.tv_sec)
			return;
		last = now.tv_sec;
	}

	for (i = 0; i < nb_folders; i++) {
		folders[i].known = (stat(folders[i].path, &statl) == 0);
		if (folders[i].known)
			folders[i].device = statl.st_dev;
	}
}

static bool is_phone_device(dev_t device)
{
	size_t i;

	for (i = 0; i < nb_folders; i++) {
		if (folders[i].known && folders[i].device == device)
			return true;
	}
	return false;
}

static bool is_in_folder(const char *path)
{
	size_t i;

	for (i = 0; i < nb_folders; i++) {
		if (   strncmp(path, folders[i].path, folders[i].length) == 0
		    && (path[folders[i].length] == '/' || path[folders[i].length] == '\0')) {
			if (!folders[i].known)
				find_devices();
			return true;
		}
	}
	return false;
}

/**
 * Tell whether @path, or the directory where it would be created, is on
 * the storage of the phone.
 */
bool is_phone_path(const char *path)
{
	char parent[PATH_MAX];
	struct stat statl;
	char *slash;

	if (nb_folders == 0 || !is_in_folder(path))
		return false;

	if (lstat(path, &statl) < 0) {
		if (strlen(path) >= PATH_MAX)
			return false;
		strcpy(parent, path);
		slash = strrchr(parent, '/');
		if (slash == NULL || slash == parent)
			return false;
		*slash = '\0';
		if (stat(parent, &statl) < 0)
			return false;
	}

	if (is_phone_device(statl.st_dev))
		return true;

	find_devices();
	return is_phone_device(statl.st_dev);
}

/**
 * Copy in @target (PATH_MAX bytes) where the link opened as @fd leads.
 * This function returns the length of @target, or -EINVAL if it's a file
 * like any other.
 */
static int read_link_fd(int fd, char target[PATH_MAX])
{
	char content[LONG_LINK + 1];
	char *end;
	ssize_t size;

	size = pread(fd, content, sizeof(content), 0);
	if (   (size != SHORT_LINK && size != LONG_LINK)
	    || memcmp(content, LINK_HEADER, LINK_HEADER_LENGTH) != 0)
		return -EINVAL;

	/* The target ends at the last visible character: a name can hold
	 * spaces or new lines, hence the mark.  */
	end = memrchr(content, '|', size);
	if (end == NULL)
		return -EINVAL;

	size = end - content - LINK_HEADER_LENGTH;
	if (size <= 0 || size >= PATH_MAX)
		return -EINVAL;

	memcpy(target, content + LINK_HEADER_LENGTH, size);
	target[size] = '\0';
	return size;
}

/**
 * Same as above for the file at @path; @statl is what lstat(2) says of it,
 * or NULL if it isn't known.  @target can be NULL.
 */
int read_phone_link(const char *path, const struct stat *statl, char *target)
{
	char buffer[PATH_MAX];
	struct stat statl2;
	int status;
	int fd;

	if (nb_folders == 0)
		return -EINVAL;

	if (statl == NULL) {
		if (!is_in_folder(path))
			return -EINVAL;
		if (lstat(path, &statl2) < 0)
			return -errno;
		statl = &statl2;
	}

	if (   !S_ISREG(statl->st_mode)
	    || (statl->st_size != SHORT_LINK && statl->st_size != LONG_LINK)
	    || !is_phone_device(statl->st_dev))
		return -EINVAL;

	fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return -EINVAL;
	status = read_link_fd(fd, target != NULL ? target : buffer);
	close(fd);
	return status;
}

static int make_phone_link(const char *target, const char *path)
{
	char content[LONG_LINK];
	size_t length = strlen(target);
	size_t size;
	ssize_t written;
	int status = 0;
	int fd;

	if (length == 0)
		return -ENOENT;
	if (length >= PATH_MAX)
		return -ENAMETOOLONG;

	size = (LINK_HEADER_LENGTH + length + 1 <= SHORT_LINK ? SHORT_LINK : LONG_LINK);
	memset(content, '\n', size);
	memcpy(content, LINK_HEADER, LINK_HEADER_LENGTH);
	memcpy(content + LINK_HEADER_LENGTH, target, length);
	content[LINK_HEADER_LENGTH + length] = '|';

	fd = open(path, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
	if (fd < 0)
		return -errno;
	written = write(fd, content, size);
	if (written != (ssize_t) size)
		status = (written < 0 ? -errno : -ENOSPC);
	if (close(fd) < 0 && status == 0)
		status = -errno;
	if (status < 0)
		unlink(path);
	return status;
}

/**
 * Tell what link(2) returns if @old_path or @new_path is on the storage of
 * the phone, otherwise 0.
 */
int refuse_phone_hard_link(const char *old_path, const char *new_path)
{
	bool old_there = is_phone_path(old_path);
	bool new_there = is_phone_path(new_path);

	if (!old_there && !new_there)
		return 0;
	return (old_there && new_there ? -EPERM : -EXDEV);
}

static void answer(Extension *extension, int result)
{
	Tracee *tracee = TRACEE(extension);
	PhoneFilesConfig *config = talloc_get_type_abort(extension->config, PhoneFilesConfig);

	config->answered = true;
	config->answer = result;
	set_sysnum(tracee, PR_void);
	poke_reg(tracee, SYSARG_RESULT, (word_t) result);
}

/* "/proc/<pid>/fd/<fd>" leads to what the tracee has open, wherever it is.  */
static void get_fd_path(const Tracee *tracee, int fd, char path[64])
{
	snprintf(path, 64, "/proc/%d/fd/%d", tracee->pid, fd);
}

/**
 * Same as read_phone_link() for the file a syscall was given: by its host
 * path in the argument @path_reg, or by the descriptor @fd if there's no
 * path.
 */
static int read_syscall_link(Tracee *tracee, RegVersion version, Reg path_reg, int fd,
			const struct stat *statl, char *target)
{
	char path[PATH_MAX];
	struct stat statl2;
	int status;

	if (path_reg != 0 || fd < 0) {
		status = read_path(tracee, path, peek_reg(tracee, version, path_reg));
		if (status < 0)
			return status;
		if (path[0] != '\0')
			return read_phone_link(path, statl, target);
	}
	if (fd < 0)
		return -EINVAL;

	get_fd_path(tracee, fd, path);
	if (statl == NULL) {
		if (stat(path, &statl2) < 0)
			return -errno;
		statl = &statl2;
	}
	return read_phone_link(path, statl, target);
}

/**
 * Whether these arguments of mmap(2) are for code that is on the storage of
 * the phone.
 */
static bool maps_phone_code(Tracee *tracee, RegVersion version)
{
	char path[64];
	struct stat statl;
	int fd = (int) peek_reg(tracee, version, SYSARG_5);

	if (   (peek_reg(tracee, version, SYSARG_3) & PROT_EXEC) == 0
	    || (peek_reg(tracee, version, SYSARG_4) & MAP_ANONYMOUS) != 0
	    || fd < 0)
		return false;

	/* The arguments of the older mmap(2) are in memory.  */
	if (get_sysnum(tracee, version) == PR_mmap && sizeof_word(tracee) == 4)
		return false;

	get_fd_path(tracee, fd, path);
	return stat(path, &statl) == 0 && S_ISREG(statl.st_mode) && is_phone_device(statl.st_dev);
}

/**
 * Put in the memory just mapped, at @address, what the file has there, then
 * give it the protection that was asked for.
 */
static int fill_phone_code(Tracee *tracee, word_t address)
{
	word_t length = peek_reg(tracee, ORIGINAL, SYSARG_2);
	uint64_t offset = peek_reg(tracee, ORIGINAL, SYSARG_6);
	const size_t size = 1024 * 1024;
	char path[64];
	char *buffer;
	word_t done = 0;
	int status = 0;
	int fd;

	if (get_sysnum(tracee, ORIGINAL) == PR_mmap2)
		offset *= 4096;

	get_fd_path(tracee, (int) peek_reg(tracee, ORIGINAL, SYSARG_5), path);
	fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return -EACCES;

	buffer = malloc(size);
	if (buffer == NULL) {
		close(fd);
		return -ENOMEM;
	}

	while (done < length) {
		size_t wanted = (length - done < size ? length - done : size);
		ssize_t got = pread64(fd, buffer, wanted, offset + done);

		if (got < 0 && errno == EINTR)
			continue;
		if (got < 0)
			status = -errno;
		if (got <= 0)
			break;
		status = write_data(tracee, address + done, buffer, got);
		if (status < 0)
			break;
		done += got;
	}

	free(buffer);
	close(fd);
	if (status < 0)
		return status;

	status = register_chained_syscall(tracee, PR_mprotect, address, length,
					peek_reg(tracee, ORIGINAL, SYSARG_3), 0, 0, 0);
	if (status < 0)
		return status;
	force_chain_final_result(tracee, address);
	return 0;
}

/**
 * The storage of the phone answers flock(2) with ENOSYS, but fcntl(2) has
 * locks that belong to the open file as well.
 */
static int lock_with_fcntl(Tracee *tracee)
{
	word_t operation = peek_reg(tracee, ORIGINAL, SYSARG_2);
	bool wide = (detranslate_sysnum(get_abi(tracee), PR_fcntl64) != SYSCALL_AVOIDER);
	struct flock64 lock;
	word_t address;
	int status;

	memset(&lock, 0, sizeof(lock));
	lock.l_whence = SEEK_SET;
	switch (operation & ~LOCK_NB) {
	case LOCK_SH:
		lock.l_type = F_RDLCK;
		break;
	case LOCK_EX:
		lock.l_type = F_WRLCK;
		break;
	case LOCK_UN:
		lock.l_type = F_UNLCK;
		break;
	default:
		return -EINVAL;
	}

	address = (peek_reg(tracee, CURRENT, STACK_POINTER) - 2048) & ~(word_t) 15;
	status = write_data(tracee, address, &lock, sizeof(lock));
	if (status < 0)
		return status;

	return register_chained_syscall(tracee, wide ? PR_fcntl64 : PR_fcntl,
					peek_reg(tracee, ORIGINAL, SYSARG_1),
					(operation & LOCK_NB) != 0 ? F_OFD_SETLK : F_OFD_SETLKW,
					address, 0, 0, 0);
}

static int handle_enter(Extension *extension)
{
	Tracee *tracee = TRACEE(extension);
	Sysnum sysnum = get_sysnum(tracee, ORIGINAL);
	char target[PATH_MAX];
	char path[PATH_MAX];
	word_t mode;
	word_t flags;
	Reg reg;
	int status;
	int fd = -1;

	switch (sysnum) {
	case PR_symlink:
	case PR_symlinkat:
		reg = (sysnum == PR_symlink ? SYSARG_2 : SYSARG_3);
		status = read_path(tracee, path, peek_reg(tracee, CURRENT, reg));
		if (status < 0 || !is_phone_path(path))
			return 0;
		status = read_string(tracee, target, peek_reg(tracee, CURRENT, SYSARG_1), PATH_MAX);
		if (status < 0)
			return status;
		if (status >= PATH_MAX)
			return -ENAMETOOLONG;
		answer(extension, make_phone_link(target, path));
		return 0;

	case PR_readlink:
	case PR_readlinkat:
		reg = (sysnum == PR_readlink ? SYSARG_1 : SYSARG_2);
		if (sysnum == PR_readlinkat)
			fd = (int) peek_reg(tracee, ORIGINAL, SYSARG_1);
		status = read_syscall_link(tracee, CURRENT, reg, fd, NULL, target);
		if (status < 0)
			return 0;
		mode = peek_reg(tracee, ORIGINAL, sysnum == PR_readlink ? SYSARG_3 : SYSARG_4);
		if ((int) mode <= 0)
			return -EINVAL;
		if (mode < (word_t) status)
			status = mode;
		if (write_data(tracee, peek_reg(tracee, ORIGINAL, sysnum == PR_readlink ? SYSARG_2 : SYSARG_3),
				target, status) < 0)
			return -EFAULT;
		answer(extension, status);
		return 0;

	case PR_open:
	case PR_openat:
	case PR_openat2:
		/* openat2(2) was turned into openat(2) already.  */
		reg = (sysnum == PR_open ? SYSARG_1 : SYSARG_2);
		flags = peek_reg(tracee, CURRENT, sysnum == PR_open ? SYSARG_2 : SYSARG_3);
		if ((flags & O_NOFOLLOW) == 0 || (flags & O_PATH) != 0)
			return 0;
		return read_syscall_link(tracee, CURRENT, reg, -1, NULL, NULL) < 0 ? 0 : -ELOOP;

	case PR_access:
	case PR_faccessat:
	case PR_faccessat2:
		reg = (sysnum == PR_access ? SYSARG_1 : SYSARG_2);
		mode = peek_reg(tracee, CURRENT, reg + 1);
		if ((mode & X_OK) == 0)
			return 0;
		status = read_path(tracee, path, peek_reg(tracee, CURRENT, reg));
		if (status >= 0 && is_phone_path(path))
			poke_reg(tracee, reg + 1, mode & ~(word_t) X_OK);
		return 0;

	case PR_mmap:
	case PR_mmap2:
		if (!maps_phone_code(tracee, CURRENT))
			return 0;
		flags = peek_reg(tracee, CURRENT, SYSARG_4) & ~(word_t) (MAP_SHARED | MAP_PRIVATE);
		poke_reg(tracee, SYSARG_3, PROT_READ | PROT_WRITE);
		poke_reg(tracee, SYSARG_4, flags | MAP_PRIVATE | MAP_ANONYMOUS);
		poke_reg(tracee, SYSARG_5, (word_t) -1);
		poke_reg(tracee, SYSARG_6, 0);
		return 0;

	default:
		return 0;
	}
}

/**
 * Entries that are links for the tracees are files for the kernel.
 */
static void handle_getdents_exit(Tracee *tracee)
{
	word_t address = peek_reg(tracee, ORIGINAL, SYSARG_2);
	int length = (int) peek_reg(tracee, CURRENT, SYSARG_RESULT);
	unsigned char link_type = DT_LNK;
	struct stat statl;
	char path[64];
	char *buffer;
	int offset;
	int directory;

	if (length <= 0)
		return;

	get_fd_path(tracee, (int) peek_reg(tracee, ORIGINAL, SYSARG_1), path);
	if (stat(path, &statl) < 0 || !is_phone_device(statl.st_dev))
		return;

	buffer = talloc_size(tracee->ctx, length);
	if (buffer == NULL || read_data(tracee, buffer, address, length) < 0)
		return;

	directory = open(path, O_PATH | O_DIRECTORY | O_CLOEXEC);
	if (directory < 0)
		return;

	/* struct linux_dirent64: d_ino, d_off, d_reclen, d_type, d_name.  */
	for (offset = 0; offset + 19 < length; ) {
		const char *name = buffer + offset + 19;
		char target[PATH_MAX];
		unsigned short size;

		memcpy(&size, buffer + offset + 16, sizeof(size));
		if (size < 20 || size > length - offset || memchr(name, '\0', size - 19) == NULL)
			break;

		if (   buffer[offset + 18] == DT_REG
		    && fstatat(directory, name, &statl, AT_SYMLINK_NOFOLLOW) == 0
		    && (statl.st_size == SHORT_LINK || statl.st_size == LONG_LINK)) {
			int fd = openat(directory, name, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);

			if (fd >= 0) {
				if (read_link_fd(fd, target) >= 0)
					(void) write_data(tracee, address + offset + 18, &link_type, 1);
				close(fd);
			}
		}
		offset += size;
	}
	close(directory);
}

static void handle_stat_exit(Tracee *tracee, Reg path_reg, Reg stat_reg, int fd)
{
	word_t address = peek_reg(tracee, ORIGINAL, stat_reg);
	char target[PATH_MAX];
	struct stat statl;
	int status;

	if (   (int) peek_reg(tracee, CURRENT, SYSARG_RESULT) != 0
	    || sizeof_word(tracee) != sizeof(word_t)
	    || read_data(tracee, &statl, address, sizeof(statl)) < 0
	    || !is_phone_device(statl.st_dev))
		return;

	status = read_syscall_link(tracee, MODIFIED, path_reg, fd, &statl, target);
	if (status >= 0) {
		statl.st_mode = S_IFLNK | 0777;
		statl.st_size = status;
	}
	else
		statl.st_mode = (statl.st_mode & S_IFMT) | S_IRWXU;
	statl.st_uid = 0;
	statl.st_gid = 0;
	(void) write_data(tracee, address, &statl, sizeof(statl));
}

static void handle_statx(struct statx_syscall_state *state)
{
	char target[PATH_MAX];
	struct stat statl;
	int status;

	memset(&statl, 0, sizeof(statl));
	statl.st_dev = makedev(state->statx_buf.stx_dev_major, state->statx_buf.stx_dev_minor);
	if (!is_phone_device(statl.st_dev) && !is_phone_path(state->host_path))
		return;

	/* Not every kernel is asked for the type and the size.  */
	status = read_phone_link(state->host_path, NULL, target);
	if (status >= 0) {
		state->statx_buf.stx_mode = S_IFLNK | 0777;
		state->statx_buf.stx_size = status;
	}
	else
		state->statx_buf.stx_mode = (state->statx_buf.stx_mode & S_IFMT) | S_IRWXU;
	state->statx_buf.stx_uid = 0;
	state->statx_buf.stx_gid = 0;
	state->updated_stats = true;
}

static int handle_exit(Extension *extension)
{
	Tracee *tracee = TRACEE(extension);
	Sysnum sysnum = get_sysnum(tracee, ORIGINAL);
	word_t result;

	switch (sysnum) {
	case PR_fstat:
	case PR_fstat64:
		handle_stat_exit(tracee, 0, SYSARG_2, (int) peek_reg(tracee, ORIGINAL, SYSARG_1));
		return 0;

	case PR_stat:
	case PR_stat64:
	case PR_lstat:
	case PR_lstat64:
		handle_stat_exit(tracee, SYSARG_1, SYSARG_2, -1);
		return 0;

	case PR_newfstatat:
	case PR_fstatat64:
		handle_stat_exit(tracee, SYSARG_2, SYSARG_3, (int) peek_reg(tracee, ORIGINAL, SYSARG_1));
		return 0;

	case PR_getdents64:
		handle_getdents_exit(tracee);
		return 0;

	case PR_mmap:
	case PR_mmap2:
		result = peek_reg(tracee, CURRENT, SYSARG_RESULT);
		if (   (peek_reg(tracee, MODIFIED, SYSARG_4) & MAP_ANONYMOUS) == 0
		    || (peek_reg(tracee, ORIGINAL, SYSARG_4) & MAP_ANONYMOUS) != 0
		    || result >= (word_t) -4095)
			return 0;
		return fill_phone_code(tracee, result);

	case PR_flock:
		if ((int) peek_reg(tracee, CURRENT, SYSARG_RESULT) == -ENOSYS)
			return lock_with_fcntl(tracee);
		return 0;

	default:
		return 0;
	}
}

int phone_files_callback(Extension *extension, ExtensionEvent event,
			intptr_t data1, intptr_t data2 UNUSED)
{
	PhoneFilesConfig *config = extension->config;

	switch (event) {
	case INITIALIZATION: {
		static FilteredSysnum filtered_sysnums[] = {
			{ PR_access,		0 },
			{ PR_faccessat,		0 },
			{ PR_faccessat2,	FILTER_SYSEXIT },
			{ PR_flock,		FILTER_SYSEXIT },
			{ PR_fstat,		FILTER_SYSEXIT },
			{ PR_fstat64,		FILTER_SYSEXIT },
			{ PR_fstatat64,		FILTER_SYSEXIT },
			{ PR_getdents64,	FILTER_SYSEXIT },
			{ PR_lstat,		FILTER_SYSEXIT },
			{ PR_lstat64,		FILTER_SYSEXIT },
			{ PR_mmap,		FILTER_SYSEXIT },
			{ PR_mmap2,		FILTER_SYSEXIT },
			{ PR_newfstatat,	FILTER_SYSEXIT },
			{ PR_open,		0 },
			{ PR_openat,		0 },
			{ PR_openat2,		0 },
			{ PR_readlink,		FILTER_SYSEXIT },
			{ PR_readlinkat,	FILTER_SYSEXIT },
			{ PR_stat,		FILTER_SYSEXIT },
			{ PR_stat64,		FILTER_SYSEXIT },
			{ PR_statx,		FILTER_SYSEXIT },
			{ PR_symlink,		FILTER_SYSEXIT },
			{ PR_symlinkat,		FILTER_SYSEXIT },
			FILTERED_SYSNUM_END,
		};

		read_folders();
		if (nb_folders == 0)
			return -1;
		find_devices();

		extension->filtered_sysnums = filtered_sysnums;
		extension->config = talloc_zero(extension, PhoneFilesConfig);
		return extension->config == NULL ? -1 : 0;
	}

	case INHERIT_PARENT:
		return 1;

	case INHERIT_CHILD:
		extension->config = talloc_zero(extension, PhoneFilesConfig);
		return 0;

	case SYSCALL_ENTER_START:
		if (config != NULL)
			config->answered = false;
		return 0;

	case SYSCALL_ENTER_END:
		/* Its paths aren't all translated if it failed.  */
		if ((int) data1 < 0 || config == NULL)
			return 0;
		return handle_enter(extension);

	case SYSCALL_EXIT_START:
		if (config == NULL || !config->answered)
			return 0;
		config->answered = false;
		poke_reg(TRACEE(extension), SYSARG_RESULT, (word_t) config->answer);
		return 1;

	case SYSCALL_EXIT_END:
		return handle_exit(extension);

	case SYSCALL_CHAINED_EXIT: {
		Tracee *tracee = TRACEE(extension);
		int result = (int) peek_reg(tracee, CURRENT, SYSARG_RESULT);

		/* flock(2) takes an exclusive lock on a file that is only
		 * open for reading, fcntl(2) doesn't.  */
		if (get_sysnum(tracee, ORIGINAL) == PR_flock && result == -EBADF)
			poke_reg(tracee, SYSARG_RESULT, 0);
		return 0;
	}

	case STATX_SYSCALL:
		handle_statx((struct statx_syscall_state *) data1);
		return 0;

	default:
		return 0;
	}
}
