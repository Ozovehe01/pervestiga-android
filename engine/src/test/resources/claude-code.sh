# Claude Code working on files in $1, from inside the Linux in the app. No AI: claude-code.mjs, beside this, says what to do.
mkdir -p "$1" && cd "$1" || exit 1
# Twice: the second time is an update, which has the first one's names to take over.
for i in 1 2; do npm install -g --silent --no-audit --no-fund @anthropic-ai/claude-code@2.1.346 && claude --version || exit 1; done
node "${0%.sh}.mjs" "$1" 2>/tmp/said & ai=$!
until (exec 3<>/dev/tcp/127.0.0.1/8199) 2>/dev/null; do sleep 0.3; done
IS_SANDBOX=1 ANTHROPIC_BASE_URL=http://127.0.0.1:8199 ANTHROPIC_API_KEY=none CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1 timeout --foreground 150 claude -p go --allowedTools 'Write,Read,Edit,Bash'
kill $ai; cat /tmp/said; cat made.py
