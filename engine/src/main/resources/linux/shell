# One command in a shell that lasts: what the last one left (its folder, variables, functions and aliases) is
# there first, and kept again at the end. The phone's Linux and the cloud machine both use it.
# $PV_HOME/{cwd,env}: what is kept. $PV_RUN/{command,size}: the command, and the terminal's size when it has one.
shopt -s expand_aliases
pv_py=${VIRTUAL_ENV:-}/bin pv_npm=${NPM_CONFIG_PREFIX:-}/bin
[ -f "$PV_HOME/env" ] && . "$PV_HOME/env" 2>/dev/null
# A shell from before npm's programs came first keeps the old order.
PATH=${PATH/"$pv_py:$pv_npm"/"$pv_npm:$pv_py"}
# The user's own settings, read again when they change (an installer that adds itself there, say).
pv_rc=$(stat -c %Y ~/.bashrc 2>/dev/null)
if [ -n "$pv_rc" ] && [ "${PERVESTIGA_RC:-}" != "$pv_rc" ]; then PERVESTIGA_RC=$pv_rc; PS1='$ '; . ~/.bashrc >/dev/null 2>&1; fi
# Debian puts some programs apart.
case ":$PATH:" in *:/usr/games:*) ;; *) PATH=$PATH:/usr/games ;; esac
[ -n "${PV_OPEN:-}" ] && PATH=$PV_OPEN:${PATH//"$PV_OPEN:"/}
pv_at=$(cat "$PV_HOME/cwd" 2>/dev/null)
# An empty name would leave it where it is, which must never be anywhere but the workspace.
{ [ -n "$pv_at" ] && cd "$pv_at" 2>/dev/null; } || cd "$PV_WORKDIR" || exit 1
[ -t 0 ] && [ -f "$PV_RUN/size" ] && { stty $(cat "$PV_RUN/size"); tty > "$PV_RUN/tty"; } 2>/dev/null
# What the user runs themselves ($PV_OWN) may do on GitHub whatever they may: with git's settings for it
# ($PV_RUN/own), or the sign-in they made here (gh auth login). The Assistant's commands keep the machine's
# settings, whose way to GitHub asks the user before anything is saved there.
if [ -n "${PV_OWN:-}" ] && [ -s "$PV_RUN/own" ]; then
  export GIT_CONFIG_SYSTEM="$PV_RUN/own"
  if [ -s "${GH_CONFIG_DIR:-$HOME/.config/gh}/hosts.yml" ]; then
    {
      awk '/^\[/ { gate = /^\[(url|http|credential) / } !gate' "$PV_RUN/own"
      printf '[credential "https://github.com"]\n\thelper =\n\thelper = !gh auth git-credential\n'
    } > "$PV_RUN/gitconfig" 2>/dev/null && GIT_CONFIG_SYSTEM="$PV_RUN/gitconfig"
  fi
fi
# What another agent working in this terminal can't know by looking: where it is, and ($PV_ABOUT) what else is
# within reach. Each is told where it reads such things for the whole machine, beside the user's own settings.
pv_about="This terminal belongs to a note in Pervestiga, and the user is often on a phone. The note's folder starts empty, so it is normal that it has no git repository or GitHub remote. When the user wants to work with GitHub, do it for them instead of asking for a URL or giving them git commands to type: \`gh auth status\` says who is signed in, \`gh repo list\` lists their repositories, and \`gh repo clone\` copies the one they mean into this folder, already linked. To put these files on GitHub, agree on a name, then create a private repository with \`gh repo create\`.${PV_ABOUT:+

$PV_ABOUT}"
# Codex keeps its commands off the internet unless told otherwise, so git, gh and installers fail in it. This
# machine is already a sandbox of the user's own. What they set themselves (~/.codex/config.toml) comes first.
pv_codex="# Kept by Pervestiga. Your own settings go in ~/.codex/config.toml and come before these.
developer_instructions = \"\"\"
$pv_about
\"\"\"

[sandbox_workspace_write]
network_access = true"
pv_claude="<!-- Kept by Pervestiga. Your own go in ~/.claude/CLAUDE.md. -->
$pv_about"
# A file of these the user changed is theirs.
pv_tell() { # file, words
  if [ -e "$1" ]; then case $(<"$1") in "$2") return ;; "# Kept by Pervestiga."*|"<!-- Kept by Pervestiga."*) ;; *) return ;; esac; fi
  mkdir -p "${1%/*}" && printf '%s\n' "$2" > "$1"
}
pv_etc=${PV_ETC:-/etc}
if [ -t 0 ] && [ -w "$pv_etc" ]; then
  pv_tell "$pv_etc/codex/config.toml" "$pv_codex"
  pv_tell "$pv_etc/claude-code/CLAUDE.md" "$pv_claude"
fi 2>/dev/null
command_not_found_handle() {
  # A phone's keyboard writes the first letter large.
  local pv_l=${1,,}
  if [ "$pv_l" != "$1" ] && type -P "$pv_l" >/dev/null; then shift; exec "$pv_l" "$@"; fi
  if [ "$pv_l" != "$1" ] && type -t "$pv_l" >/dev/null; then echo "$1: command not found. It is written $pv_l" >&2; return 127; fi
  echo "$1: command not found. To look for it: apt search $1" >&2; return 127
}
pv_keep() {
  pwd > "$PV_HOME/cwd.$$" && mv "$PV_HOME/cwd.$$" "$PV_HOME/cwd"
  {
    for pv_v in $(compgen -v); do
      # Bash's own, what each command is given anew, and the user's keys: never written down.
      case " $PV_PRIVATE HF_TOKEN CI TERM COLORTERM GIT_TERMINAL_PROMPT GIT_CONFIG_SYSTEM DIRSTACK EUID UID PPID FUNCNAME GROUPS HOSTTYPE MACHTYPE OSTYPE LINENO OPTERR OPTIND PIPESTATUS PWD OLDPWD RANDOM SRANDOM SECONDS SHELLOPTS SHLVL COLUMNS LINES _ " in *" $pv_v "*) continue ;; esac
      case $pv_v in BASH*|COMP_*|EPOCH*|PV_*|pv_*) continue ;; esac
      [[ ${!pv_v@a} == *r* ]] || declare -p "$pv_v"
    done
    declare -f
    alias -p
  } > "$PV_HOME/env.$$" 2>/dev/null && mv "$PV_HOME/env.$$" "$PV_HOME/env"
}
# $PV_LINE: only looking (pv_complete.sh), so nothing changes.
[ -n "${PV_LINE+x}" ] || trap 'pv_c=$?; pv_keep; exit $pv_c' EXIT
eval "$(cat "$PV_RUN/command")"
pv_c=$?
# In a terminal, what was left running with & goes on for as long as this one does.
if [ -t 0 ] && [ -n "$(jobs -rp)" ]; then pv_keep; echo "Still running. Stop ends it."; wait; fi
exit $pv_c
