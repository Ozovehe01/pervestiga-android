# What Tab offers for a line being typed ($PV_LINE), run in the lasting shell (pv_shell.sh): the word it is
# about first, then each way it could go on. The phone's Linux and the cloud machine both use it.
pv_word=$(grep -oE '(\\.|[^[:space:];|&()<>])*$' <<< "$PV_LINE" | head -n 1)
pv_before=${PV_LINE%"$pv_word"}
pv_plain=${pv_word//\\/}
printf '%s\n' "$pv_word"
pv_first=$(sed -E 's/.*[;|&(]//; s/^[[:space:]]+//; s/^((sudo|env|time|nohup|exec)[[:space:]]+)*//; s/^([A-Za-z_][A-Za-z_0-9]*=[^[:space:]]*[[:space:]]+)*//' <<< "$pv_before")
pv_files() {
  local at=$pv_plain f shown
  case $at in "~/"*) at=$HOME/${at#"~/"} ;; esac
  compgen "$1" -- "$at" | sort | head -n 200 | while IFS= read -r f; do
    [ -d "$f" ] && f=$f/
    shown=$(printf '%q' "$f")
    case $pv_word in "~/"*) shown="~/${shown#"$(printf '%q' "$HOME/")"}" ;; esac
    printf '%s\n' "$shown"
  done
}
case $pv_plain in
  '$'*) compgen -v -P '$' -- "${pv_plain#?}" | grep -v '^.pv_\|^.PV_\|^.BASH' | sort | head -n 200 ;;
  *)
    if [ -z "$pv_first" ] && [[ $pv_plain != */* ]]; then
      [ -n "$pv_plain" ] && compgen -abck -A function -- "$pv_plain" | grep -v '^pv_' | sort -u | head -n 200
    elif [[ $pv_first =~ ^git[[:space:]]+$ ]]; then
      git --list-cmds=list-mainporcelain,others,alias 2>/dev/null | grep -- "^$pv_plain" | sort -u
    elif [[ $pv_first =~ ^(cd|rmdir|pushd)[[:space:]] ]]; then pv_files -d
    else pv_files -f
    fi ;;
esac
