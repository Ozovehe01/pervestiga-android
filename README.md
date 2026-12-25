<img src="docs/icon.svg" width="72" alt="The Pervestiga mark">

# Pervestiga for Android

The Android app for [Pervestiga](https://pervestiga.vercel.app), a lab notebook on your own device. The name is Latin for "investigate thoroughly", from *vestigium*, a footprint or trace. It's a native app (Kotlin and Jetpack Compose, no WebView). The Windows app is in [its own repository](https://github.com/Ozovehe01/pervestiga-desktop).

## Install

Download [pervestiga.apk](https://github.com/Ozovehe01/pervestiga-android/releases/latest/download/pervestiga.apk) on your phone (about 115 MB) and open it. Android will ask you to allow installs from your browser or Files app, because the app isn't on the Play Store. Each new version installs over the last one. A version installed before 13 December 2026 has a different app ID, so this one installs beside it: sign in here, then uninstall the old one.

That file is for 64-bit phones, which is nearly every phone from the last several years. For an older 32-bit phone, use [pervestiga-32bit.apk](https://github.com/Ozovehe01/pervestiga-android/releases/latest/download/pervestiga-32bit.apk): there the terminal runs only in the cloud. Android 8.0 or newer.

## What it does

A note holds what you planned, your code, what it printed and drew, and whether it worked. Notes can sit in projects, nest under other notes and link to each other with `[[links]]`, and each note's Assistant can draw on the others.

- Notes, cells and the terminal work without an account, and notes stay on the phone. **Save to cloud**, under a note's title, keeps its text, cells and results in Pervestiga cloud too, in the same project, and the same on every device you sign in on. Settings can save them all. It is free for now. The files in a note's data folder stay on the phone.
- An account is for Pervestiga cloud: keeping notes there, runs, the Assistant, sharing by link, and your datasets and models.
- The notes outlive the app. Each has its folder in `Documents/Pervestiga/<project>/<note>`, kept up to date by itself from the app's own copy; a sub-note's folder is inside its note's. Uninstall Pervestiga and install it again, and it finds the notes, projects, runs, figures and files; Android asks once to let it open them. Other apps you allow to see all your files can read that folder.
- Python runs on the phone, offline: Python 3.13 with numpy, pandas, matplotlib, seaborn, scipy, scikit-learn, Pillow, Plotly, Altair and Bokeh. Code written for a GPU (PyTorch `.cuda()`, CuPy) is moved to the CPU. A run goes on when you leave the note or the app, with a notification that can stop it.
- Anything heavier runs in the cloud: Python with PyTorch and TensorFlow, R, Julia, Octave, C, C++ and Fortran, with a GPU when the code needs one (20 GPU runs a day). **Where it runs**, in a cell's menu, picks the machine and the time limit and says what it costs first. Before a cell you run goes there, the app asks **Run this cell in the cloud?**, with the machine, the time limit and what the run counts as; **Don’t ask again** turns the question off, and **Run in cloud…** in the cell's menu always asks.
- What you install in the phone's terminal works in cells: after `pip install einops` there, a cell can `import einops` and still runs on the phone, with the terminal's Python (3.12), or the one in the note's own `.venv`. The first such cell that also uses pandas or matplotlib installs them there once. A library the phone doesn't have goes to the server, except for a cell that uses the note's other files, which are only on the phone.
- A Python cell takes terminal lines the way Jupyter does: `!git clone …`, `%pip install …`, a whole `%%bash` cell. They run in the phone's Linux, in the note's folder, or on the server when you choose it or have set the Assistant to work in the cloud only. A plain command isn't code: the cell says so and runs it in the terminal with one tap.
- Python cells can run on your own Hugging Face account, paid to Hugging Face, once you allow it. You agree to the most a run can cost before it starts, and the Assistant can't start one.
- A server run is watched: one whose loss stays NaN or infinite is stopped, and the cell warns about a climbing loss, an idle GPU or no output.
- What a run prints is laid out: tables as tables, each value beside its name, long logs and library messages folded. "As printed" shows the exact text.
- Phone files: choose a folder and the Assistant can read, create and change the files in it, and cells can open them. Undo puts back what it changed there. In the phone's terminal all of them are in `/sdcard`, once you allow it: Android asks the first time. They work as a folder on a computer does, for commands, git, npm, Python environments and the Assistant. Changes there can't be undone. You can also share a file to Pervestiga from any app.
- One folder for each note, shared by its cells and its terminal: `note.md` is the text, `cells/` has a file for each code cell, `data/` holds its data, and `results/` what each cell's last run printed and made (figures, tables and charts as PNG, CSV and JSON). A cell can import another cell or open a file the terminal made, and a file changed in the terminal (by you, git or any program) changes the note. A sub-note is a folder in it, with the same layout: a note's folder made or moved there becomes a sub-note, and one deleted there goes to Recently deleted. Deleting a note in the app keeps its sub-notes. If the app and a program change the same thing at once, the app's version stays, the other is put in `kept/`, and the note says so.
- Results keep up with the note: once you have run a cell in it, a cell runs again by itself when its code changes, and so do the cells that import it or name a file that changed, whether you changed it or a program in the note's terminal did. It waits until you leave the cell, and only on the phone: nothing goes to the cloud by itself. **Auto run**, beside **Run all**, turns it off for a note.
- A Linux computer inside the phone, without root: Debian, with a shell, git, Python and anything `apt` or `pip` installs. The Assistant works in it on the folders you connect, and **Terminal**, under a note's cells, opens it in that folder to type in yourself: any command, in as many tabs as you like, with whole-screen programs, colours, Tab and history. The rows above the keyboard have the keys a phone's lacks (Esc, Ctrl, Alt, Shift, Home, End, F1 to F12). A server you start on the phone gets a line with its address, and its page opens over the app. The same terminal switches to the note's machine in the cloud. A program there that signs in through the browser is signed in from the phone: its page opens by itself, and the app catches the address the browser ends on and passes it on. What it changes in a folder is saved to that folder, and Undo puts it back. Heavy work goes to a second machine in the cloud (up to 16 CPUs and 64 GB, with no daily limit on CPU work); Settings has **Where the Assistant works** for both or the cloud only.
- In the cloud terminal, `gpu A100 2h python train.py` runs a command on a machine with a GPU, counted against the day's GPU runs, and `on test1 npm test` runs it on a separate clean machine. The Assistant can use both, a GPU only with your yes.
- GitHub: connect it once in Settings, with a code you enter on GitHub's own page, and every note, terminal and the Assistant can read and write your repositories. A command that needs it before then says so and opens the way to connect. Then save a connected folder or a note's files to your GitHub, or open a repository and work on it. Your key never goes inside the Linux, and the Assistant pushes only to repositories you said yes to. What you type in the terminal is not guarded: `git push` goes wherever your account may, and `gh auth login` there uses that sign-in instead. Each note keeps its own terminal sign-ins.
- Figures, tables and charts each open on their own screen. Charts are interactive, and everything can be downloaded as PNG, JPG, WebP, SVG, PDF, CSV or JSON, to the phone's Download folder.
- Export a whole note as a Jupyter notebook, a web page or Markdown.
- Experiment tracking: a cell that ends with `log(accuracy=acc, lr=lr)` adds its run to the note's Runs table and chart.
- Attempts: New attempt copies a note to try one change, and the note shows the family as a tree, each with its score against its parent. Every run keeps the exact code it ran, to compare or put back.
- The Data library: search Hugging Face, Zenodo, OpenML, Harvard Dataverse and figshare, or add a file by its address. A cell opens a library file by name, on the phone and on the server, and `save_data("file.h5")` keeps a file a cell downloaded or made.
- Hugging Face can be connected (Data → Sources) for gated and private models and datasets; it opens in your browser to sign in.
- Models: the models your server runs keep in your lab, a Hugging Face search to get one there, Try it with a prompt, the code that loads one, a private download link, and push to your Hugging Face. A server cell that trains shows its loss curve, progress and GPU use as it runs.
- Figures gathers every figure from your notes, and a note's Contents lists its headings and cells to jump to.
- Fix suggests a corrected program after a failed run, as a diff you accept or reject.
- The Assistant answers questions about a note and can do the work in it: add, change and run cells, find and fetch real datasets, find, get, try, download and push models, and write in the note. Type or speak. It shows each step; write to it while it works to change its course, and Undo puts everything back. Close the app and it keeps going on the server for up to about an hour.
- It finds papers in OpenAlex, arXiv and Europe PMC, and cites them with links. The Referee, a second AI, reviews serious work before the Assistant can finish.
- It reads the note's context graph (a card for the note and each cell), sees what figures and animations show, and reaches your other notes: it finds them by words or by meaning, reads them, asks their own agents, and proposes changes you apply with one tap.
- Share a note with people by username, or with a link anyone can open. When someone shares a note with you, the app notifies you (it checks about every 15 minutes, even when closed; Android picks the exact times).
- Delete shows Undo for a few seconds, and deleted notes wait in Recently deleted for 30 days. Deleting one for good removes its saved figures and tables too. Notes can be pinned, and the list is grouped by date.
- The Research Map shows how notes, sub-notes, links and attempts connect.
- Notes, Figures, Data, Models and Map are tabs along the bottom; Settings is your initial at the top right.

Fix and the Assistant run on Claude (Sonnet by default, or Haiku, chosen under the chat box or in Settings), included, with no key of your own: 100 AI requests a day and 1,000 credits (US$10 of Claude usage) a month per person.

## How it's built

- Python is CPython 3.13 through Chaquopy, run in its own process so Stop always works. Chaquopy only ships 3.13 for 64-bit phones, so `scripts/build-python-armv7.sh` builds it for 32-bit ones. NumPy, SciPy, pandas, matplotlib and scikit-learn are cross-compiled from source for both (`scripts/build-python-sci.sh`).
- Ruff (Autofix) is built from source for Android and run as a native binary.
- The phone's Linux is Debian, run from the app's own files (`engine/`: `LinuxBox.kt`, `PhoneMachine.kt`) by pvroot (`pvroot/`, based on [fastroot](https://github.com/spizganed/fastroot) by spizganed). It needs a 64-bit phone; on a 32-bit one the terminal is the cloud's. The emulator and the tests on a computer use PRoot. Android lets an app start programs only from its native library folder, so pvroot ships there and starts the rest. On the phone's shared storage Android also refuses links, programs, file locks and permissions; pvroot makes up for that (as `proot/phone_files.c` does for PRoot), so a project works there (`scripts/test-phone-files.sh` tries it). What stays impossible there: hard links, sockets, and names with `: * ? " < > |`. git reaches GitHub through a gate in the app (`GitGate.kt`), which adds the key outside the Linux.
- Charts and the Research Map are drawn natively with Compose Canvas, and math with JLaTeXMath.
- Data goes to Supabase directly. Server runs, Fix, the Assistant and the seer go through the web app's API; search by meaning calls the `note-search` Edge Function.
- The rules both apps share (links, search, dates, the map, error messages and more) are copied from the web repo as test fixtures. CI regenerates them from the web's main branch and fails if the two apps disagree.

## Build from source

You need JDK 17, the Android SDK (compileSdk 36) and NDK, Python 3.13, Node.js 22, rustup, cmake 3.22+ and git. The CI workflow (`.github/workflows/android.yml`) is the reference build.

```bash
scripts/build-python-armv7.sh            # Python 3.13 for 32-bit ARM
scripts/build-python-sci.sh arm64-v8a    # the NumPy stack, one chip type per call
scripts/build-python-sci.sh armeabi-v7a
mkdir -p build/python-sci/wheels && cp build/python-sci/arm64-v8a/*.whl build/python-sci/armeabi-v7a/*.whl build/python-sci/wheels/
scripts/build-ruff-android.sh            # Ruff
./gradlew -Pabi=arm64-v8a :app:assembleRelease   # pervestiga.apk (-Pabi=armeabi-v7a for the 32-bit one)
```

The pure Kotlin modules build and test without the Android SDK: `./gradlew :core:test -PcoreOnly`.

The code is in three modules: `core/` (the rules, plain Kotlin), `engine/` (Ruff and the phone's Linux, tested on the build machine) and `app/` (the Compose app). `ui/` holds the parts of the look that have nothing of Android in them; the desktop app draws with the same ones, and with `core/`. The Supabase URL and anon key in `app/pervestiga.properties` are public client values; data is protected by Row Level Security.

On every push to main, CI runs the tests, builds both APKs, checks them on emulators and publishes a release. APKs are signed with a key committed to the repo on purpose, so updates install over each other.

## Credits

Built with AI coding assistance from Claude Code, Anthropic's coding agent. The author designed the product, directed the work, reviewed it, and tested it.

In the app: Claude (Anthropic), through the web's API, for Fix and the Assistant, and the phone's own speech recognition for dictation.

Fonts: Archivo and JetBrains Mono, under the SIL Open Font License. Libraries are listed in `gradle/libs.versions.toml`: Jetpack Compose, Kotlin coroutines and serialization, supabase-kt, Ktor, Chaquopy, AndroidX Credentials, JLaTeXMath, AndroidSVG and multiplatform-markdown-renderer. Built into the APK from source: CPython, Ruff, OpenBLAS, numpy, pandas, matplotlib, scipy, scikit-learn and Pillow; Plotly, Bokeh, seaborn and Altair come from PyPI. PRoot (GPL-2.0) is Termux's, built from source with the changes in `proot/` (GPL-2.0 too); Debian's base files are included unmodified. `scripts/linux.lock` has their versions and sources. The map layout is a port of d3-force. Each is under its own license.

## Limits

- Not on the Play Store; you install the APK yourself.
- The download is large because Python and its science packages are built in, so everything works offline.
- Android ends a command on the phone that needs too much memory or starts many programs at once (32 across all apps, from Android 12). The terminal says so. From Android 14, **Disable child process restrictions** in Developer options lifts the limit on programs. The cloud machine has neither limit.
- AI is limited per account to 100 requests a day (each Assistant step, Fix or look at a figure is one) and 1,000 credits a month (a credit is one US cent of what Claude charged).

## License

All rights reserved. See [LICENSE](LICENSE). The code is published for viewing only; using or copying it needs written permission.
