# Files with several names (hard links), which Android refuses and PRoot gives instead: from inside the Linux in the app,
# what uv, pnpm, git and dpkg do with them. A temporary folder of each place it is given.
bad=0
is() { got=$(cd "$at" && eval "$3" 2>&1 | tr '\n' ' ' | sed 's/ *$//'); [ "$got" = "$2" ] || { echo "WRONG $at $1: wanted [$2], got [$got]"; bad=$((bad + 1)); }; }
for place in "$@"; do
  at=$(mktemp -d -p "$place")
  is "written through" "a b" 'echo a > f; ln f g; echo b >> g; cat f'
  is "counted" "2 1" 'echo a > c1; ln c1 c2; stat -c %h c1; rm c2; stat -c %h c1'
  is "again after one went" "x 1" 'echo x > r1; ln r1 r2; rm r2; ln r1 r3; rm r3; cat r1; stat -c %h r1'
  is "the first name gone" "x" 'echo x > k1; ln k1 k2; rm k1; cat k2'
  is "the folder renamed" "x x" 'mkdir d; echo x > d/a; ln d/a d/b; mv d e; cat e/a e/b'
  is "the folder moved deeper" "x x" 'mkdir -p d2/o s; echo x > d2/o/a; ln d2/o/a d2/o/b; mv d2 s/; cat s/d2/o/a s/d2/o/b'
  is "the first folder deleted" "x" 'mkdir q p; echo x > q/a; ln q/a p/b; rm -rf q; cat p/b'
  is "the first folder renamed" "x" 'mkdir q3 p3; echo x > q3/a; ln q3/a p3/b; mv q3 q4; cat p3/b'
  is "the second moved deeper" "x" 'mkdir q5 p5 z5; echo x > q5/a; ln q5/a p5/b; mv p5 z5/; cat z5/p5/b'
  is "eight at once" "9" 'echo a > pa; for i in 1 2 3 4 5 6 7 8; do ln pa pb$i & done; wait; stat -c %h pa'
  is "files, and nothing else there" "2 a b gone" 'mkdir t; echo a > t/a; ln t/a t/b; find t -type f | wc -l; ls -A t; rm t/a t/b; rmdir t && echo gone'
  is "copied and packed" "x x x x" 'mkdir u; echo x > u/a; ln u/a u/b; cp -a u v; tar cf u.tar u; rm -rf u; cat v/a v/b; tar xf u.tar; cat u/a u/b'
  is "one that can't be written" "x 1" 'echo x > ro; chmod 444 ro; ln ro ro2; rm ro2; cat ro; stat -c %h ro'
  is "another moved over it" "n o" 'echo o > m1; ln m1 m2; echo n > m3; mv m3 m1; cat m1 m2'
  is "one file" "True" 'echo a > s1; ln s1 s2; python3 -c "import os; print(os.path.samefile(\"s1\", \"s2\"))"'
  is "a program" "hi" 'mkdir x1 x2; printf "#!/bin/sh\necho hi\n" > x1/p; chmod +x x1/p; ln x1/p x2/p; rm -rf x1; x2/p'
done
at=/; is "from place to place" "x x 2" 'd=$(mktemp -d -p '"$1"'); e=$(mktemp -d -p '"${2:-$1}"'); echo x > $d/f; ln $d/f $e/f; ln $d/f $e/g; rm -rf $d; cat $e/f $e/g; stat -c %h $e/f'
at=$(mktemp -d -p "$1")
is "uv, its cache emptied" "fine" 'pip install -q --root-user-action=ignore --disable-pip-version-check uv; uv venv -q v; uv pip install -q --link-mode hardlink --python v/bin/python requests; uv cache clean -q; v/bin/python -c "import requests; print(\"fine\")"; find v -type f -exec cat {} + > /dev/null'
[ $bad = 0 ] && echo "ALL GOOD"
