# The same system run by both of the app's engines, one after the other: files with several names stay whole. Ends with ALL GOOD.
is() { [ "$2" = "$3" ] || { echo "WRONG $1: wanted [$2], got [$3]"; bad=1; }; }
bad=
case $1 in
  made)
    { apt-get -qq update; apt-get install -y -qq git; pip install -q uv; } >/tmp/both 2>&1
    mkdir -p up && cd up && echo x >a && ln a b && ln a /root/up-c && ln a /usr/up-d && echo k >k1 && ln k1 k2 &&
    git init -q g && cd g && git config user.name a && git config user.email a@b.c && echo 1 >f && git add f && git commit -qm m && cd .. && git clone -q g h &&
    uv venv -q v && uv pip install -q --link-mode hardlink --python v/bin/python requests rich && echo made || tail -5 /tmp/both; exit ;;
  used)
    cd up; is names "x x x x" "$(echo $(cat a b /root/up-c /usr/up-d))"; echo y >>b; is through "x y" "$(echo $(cat /usr/up-d))"
    is venv fine "$(v/bin/python -c 'import requests, rich; print("fine")' 2>&1)"; is git 1 "$(git -C h log --oneline | wc -l)"
    is more fine "$(uv pip install -q --link-mode hardlink --python v/bin/python idna flask 2>&1; v/bin/python -c 'import flask; print("fine")' 2>&1)"
    ln k1 k3; ln k3 k4; echo n >n1; ln n1 n2; git clone -q g i
    mkdir -p ../up2/deep; mv b k1 k2 k3 k4 n1 n2 h i v ../up2/deep/; cd ..; rm -rf up; cd up2/deep
    is moved "x y" "$(echo $(cat b))"; is fsck "" "$(git -C h fsck 2>&1 | grep -v dangling)"; rm /root/up-c; is left "x y" "$(echo $(cat /usr/up-d))" ;;
  after)
    cd up2/deep; is names "k k k k n n" "$(echo $(cat k1 k2 k3 k4 n1 n2))"; rm k1 k2 n1; is kept "k k n" "$(echo $(cat k3 k4 n2))"; rm k3; is still k "$(cat k4)"
    ln k4 k5; is new k "$(cat k5)"; is venv fine "$(python3 -c 'import sys; sys.path.insert(0, "v/lib/python3.12/site-packages"); import flask, rich; print("fine")' 2>&1)"
    is fsck "" "$(for r in h i; do git -C $r fsck 2>&1 | grep -v dangling; done)" ;;
  last)
    cd up2/deep; is names "k k n x y" "$(echo $(cat k4 k5 n2 b))"; rm k4 b; is kept "k x y" "$(echo $(cat k5 /usr/up-d))"
    uv cache clean -q; is venv fine "$(python3 -c 'import sys; sys.path.insert(0, "v/lib/python3.12/site-packages"); import flask, rich; print("fine")' 2>&1)" ;;
esac
[ -n "$bad" ] || echo "ALL GOOD"
