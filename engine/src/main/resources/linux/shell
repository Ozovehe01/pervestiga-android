# One command in a shell that lasts: what the last one left (its folder, variables, functions and aliases) is
# there first, and kept again at the end. The phone's Linux and the cloud machine both use it.
# $PV_HOME/{cwd,env}: what is kept. $PV_RUN/{command,size}: the command, and the terminal's size when it has one.
shopt -s expand_aliases
[ -f "$PV_HOME/env" ] && . "$PV_HOME/env" 2>/dev/null
# The user's own settings, read again when they change (an installer that adds itself there, say).
pv_rc=$(stat -c %Y ~/.bashrc 2>/dev/null)
if [ -n "$pv_rc" ] && [ "${PERVESTIGA_RC:-}" != "$pv_rc" ]; then PERVESTIGA_RC=$pv_rc; PS1='$ '; . ~/.bashrc >/dev/null 2>&1; fi
pv_at=$(cat "$PV_HOME/cwd" 2>/dev/null)
# An empty name would leave it where it is, which must never be anywhere but the workspace.
{ [ -n "$pv_at" ] && cd "$pv_at" 2>/dev/null; } || cd "$PV_WORKDIR" || exit 1
[ -t 0 ] && [ -f "$PV_RUN/size" ] && { stty $(cat "$PV_RUN/size"); tty > "$PV_RUN/tty"; } 2>/dev/null
command_not_found_handle() { echo "$1: command not found. To look for it: apt search $1" >&2; return 127; }
pv_keep() {
  pwd > "$PV_HOME/cwd.$$" && mv "$PV_HOME/cwd.$$" "$PV_HOME/cwd"
  {
    for pv_v in $(compgen -v); do
      # Bash's own, what each command is given anew, and the user's keys: never written down.
      case " $PV_PRIVATE HF_TOKEN CI TERM COLORTERM GIT_TERMINAL_PROMPT DIRSTACK EUID UID PPID FUNCNAME GROUPS HOSTTYPE MACHTYPE OSTYPE LINENO OPTERR OPTIND PIPESTATUS PWD OLDPWD RANDOM SRANDOM SECONDS SHELLOPTS SHLVL COLUMNS LINES _ " in *" $pv_v "*) continue ;; esac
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
