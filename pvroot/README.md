pvroot runs the workspace's Linux on 64-bit ARM phones: it answers a program's system calls inside the program, where PRoot stops the program for each one.
It is based on [fastroot](https://github.com/spizganed/fastroot) by spizganed (Apache-2.0, `LICENSE` and `NOTICE`), at the commit in `scripts/linux.lock`, with `pvroot.patch`:

- a note's own folders (`/work`, `/root`) are walked like the rest of the system: links in them stay in it, and a file with several names is kept in the one store, by its whole path;
- the phone's own storage behaves as a computer's disk, as in the app's PRoot (`proot/phone_files.c`): links, programs, locks, owners;
- files that PRoot gave several names stay whole when both have used them;
- folders with any name can be bound: `\` before `;`, `=`, `!` or `\` in `FR_BINDS`;
- the launcher starts when built with GCC 13.

`scripts/build-pvroot.sh` builds it, `scripts/test-pvroot.sh` tries it as the app uses it, and the engine's tests run on it on an ARM computer. It changes a program's 64-bit ARM instructions, so 32-bit phones don't have it.
