/* Runs a program under the rules Android has for apps: some system calls end in SIGSYS, and a second name for a file is refused. likeandroid PROGRAM ARGS */
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <unistd.h>
#define NO(n) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, n, 0, 1), BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP)
int main(int c, char **v) {
  int old = !!getenv("OLD");
  struct sock_filter f[] = { BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
    BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_linkat, 0, 1), BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | 13),
    NO(SYS_chroot), NO(SYS_set_robust_list), NO(SYS_rseq), NO(SYS_vhangup), NO(SYS_lookup_dcookie), NO(SYS_nfsservctl), NO(SYS_accept), 
    /* With OLD set: a call from after Linux 4.9 (statx, and all from 424 on) ends the program too. */
    NO(old ? SYS_statx : 0xffff), BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, old ? 424 : 0xffff, 0, 1), BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP),
    BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW) };
  struct sock_fprog p = { sizeof f / sizeof *f, f };
  if (c < 2 || prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) || prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &p)) return 126;
  execv(v[1], v + 1); perror(v[1]); return 127;
}
