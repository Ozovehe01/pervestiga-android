# gh with the connection made in the app, inside the Linux: Debian's gh, installed on first use, by the app's own
# program to a gate standing in for the app's. $1: the app's gh, $2: the app's get. Ends with ALL GOOD, or says what failed.
mkdir -p /tmp/ghtest; bash "$2" --setup /tmp/ghtest/bin; cp "$1" /tmp/ghtest/bin/.open/gh; chmod +x /tmp/ghtest/bin/.open/gh
cat > /tmp/ghtest/gate.py <<'P'
import http.server
class H(http.server.BaseHTTPRequestHandler):
    def a(s):
        s.rfile.read(int(s.headers.get('content-length') or 0))
        o = b'{"data":{"repositoryOwner":{"login":"ada","repositories":{"nodes":[{"name":"n","nameWithOwner":"ada/n","description":"d","isPrivate":true}],"totalCount":1,"pageInfo":{"hasNextPage":false}}}}}' if s.path == '/K/api.github.com/graphql' else b'{"login":"ada","id":7}'
        s.send_response(200 if s.path.startswith('/K/api.github.com/') and not s.headers.get('authorization') else 500)
        s.send_header('Content-Type', 'application/json'); s.send_header('X-Oauth-Scopes', 'repo'); s.path.endswith('/user') or s.send_header('Content-Length', str(len(o))); s.end_headers(); s.wfile.write(o)
    do_GET = do_POST = a
    def log_message(*a): pass
http.server.ThreadingHTTPServer(('127.0.0.1', 8766), H).serve_forever()
P
python3 /tmp/ghtest/gate.py & gate=$!; trap 'kill $gate' EXIT; sleep 1.5
printf '# Kept by Pervestiga.\n[url "http://127.0.0.1:8766/K/"]\n\tinsteadOf = https://github.com/\n[user]\n\tname = ada\n' > /tmp/ghtest/gitconfig
export GIT_CONFIG_SYSTEM=/tmp/ghtest/gitconfig PATH=/tmp/ghtest/bin/.open:$PATH:/tmp/ghtest/bin
is() { local said; said=$(eval "$3" 2>&1); [[ "$said" == $2 ]] || { echo "$1: $said"; exit 1; }; }
is "it installs itself" "*gh version 2.*" "gh --version"
is "who" "ada" "gh api user --jq .login"
is "signed in" "*Logged in to github.com*ada*" "gh auth status"
is "the user's repositories" "ada/n*" "gh repo list"
is "from a program" "ada" "python3 -c 'import subprocess; print(subprocess.run([\"gh\",\"api\",\"user\",\"--jq\",\".login\"],capture_output=True,text=True).stdout.strip())'"
is "nothing left behind" "" "ls -d /tmp/gh-*/ 2>/dev/null"
echo "ALL GOOD"
