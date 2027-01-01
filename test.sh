#!/bin/bash
# RARs of the real program, in every way: what comes out of the decryptor has to be unpacked by libarchive and by unrar
FAILED=0; pass() { echo "PASS  $*"; }; fail() { echo "FAIL  $*"; FAILED=1; }
bsdtar() { LC_ALL=C.UTF-8 timeout 60 ./la/bin/bsdtar "$@"; }
mkdir -p src/folder/deep; cd src
seq 1 60000 > numbers.txt; head -c 5 numbers.txt > five.txt; : > empty.txt; head -c 300000 /dev/urandom > random.bin
cp /usr/bin/python3.12 program.bin 2>/dev/null || cp /bin/bash program.bin; echo "ñandú 中文" > "folder/ñandú 中文.txt"; seq 5 90 > folder/deep/small.txt; cp numbers.txt folder/deep/again.txt
head -c 16 random.bin > sixteen.bin; head -c 17 random.bin > seventeen.bin
cd ..; (cd src; find . -type f -exec sha256sum {} + | sort -k2) > good.sum
LONG=una_clave_muy_larga_de_mas_de_28_letras_1234567890_y_mas_aun_para_llegar_a_los_ochenta_y_tantos
J="java -cp out.jar me.zhanghai.android.files.provider.archive.archiver.MainKt"
one() { # one <rar program> <name> <password> <options...>
  local rar=$1 n=$2 p=$3; shift 3; mkdir -p r/$n v/$n; (cd src; ../$rar a -idq -r "$@" ../r/$n/a.rar .) || { fail "$n: rar"; return; }
  local files; files=$(ls r/$n/*.rar r/$n/*.r[0-9][0-9] 2>/dev/null | sort -V); [ -f r/$n/a.rar ] && files="r/$n/a.rar $(ls r/$n/*.r[0-9][0-9] 2>/dev/null)"
  local o; o=$($J "$p" v/$n.rar $files 2>&1) || { fail "$n: $o"; return; }
  echo "      $n: $o"
  local who
  for who in bsdtar unrar; do rm -rf x; mkdir x
    if [ $who = bsdtar ]; then bsdtar -xf v/$n.rar -C x 2> err || true; else ./unrar x -idq v/$n.rar x/ 2> err >/dev/null || true; fi
    (cd x; find . -type f -exec sha256sum {} + | sort -k2) > got.sum
    if cmp -s got.sum good.sum && [ ! -s err ]; then pass "$n with $who"; elif grep -q 'solid archive support' err; then echo "      $n: RAR 4 solid, that $who does not read with or without a password"; else fail "$n with $who: $(head -3 err | tr '\n' '|') $(diff got.sum good.sum | wc -l) lines"; fi
  done
  bsdtar -tf v/$n.rar.list > list 2> err; [ "$(wc -l < list)" = "$(find src -mindepth 1 | wc -l)" ] && [ ! -s err ] && pass "$n listed" || fail "$n list: $(head -2 err) $(wc -l < list)"
  $J wrong v/w.rar $files > w 2>&1; echo "      $n, wrong password: $(cut -c1-130 w) -> $(bsdtar -xOf v/w.rar 2>&1 >/dev/null | head -1)"; rm -f v/w.rar
}
P5="-ma5"; 
for s in "$@"; do case $s in
 5) for m in 0 3 5; do one rar6/rar five-m$m secret -ma5 -m$m -psecret; done; one rar6/rar five-names secret -ma5 -hpsecret; one rar6/rar five-solid secret -ma5 -s -m5 -psecret; one rar6/rar five-solid-names "$LONG" -ma5 -s -hp"$LONG" ;;
 5b) one rar6/rar five-volumes secret -ma5 -v400k -psecret; one rar6/rar five-volumes-names ñandú中 -ma5 -v300k -hpñandú中; one rar6/rar five-volumes-solid secret -ma5 -s -v350k -psecret; one rar6/rar five-stored-volumes secret -ma5 -m0 -v350k -psecret; one rar6/rar five-blake secret -ma5 -htb -psecret; one rar6/rar five-recovery secret -ma5 -rr5 -hpsecret ;;
 4) for m in 0 3 5; do one rar6/rar four-m$m secret -ma4 -m$m -psecret; done; one rar6/rar four-names secret -ma4 -hpsecret; one rar6/rar four-long "$LONG" -ma4 -p"$LONG"; one rar6/rar four-long-names "$LONG" -ma4 -hp"$LONG" ;;
 4b) one rar6/rar four-volumes secret -ma4 -v400k -psecret; one rar6/rar four-volumes-names ñandú中 -ma4 -v300k -hpñandú中; one rar6/rar four-stored-volumes secret -ma4 -m0 -v350k -psecret; one rar6/rar four-old-names secret -ma4 -vn -v400k -hpsecret; one rar6/rar four-solid secret -ma4 -s -psecret; one rar6/rar four-28 abcdefghijklmnopqrstuvwxyz12 -ma4 -pabcdefghijklmnopqrstuvwxyz12 ;;
 7) one rar7/rar seven secret -psecret; one rar7/rar seven-names secret -hpsecret; one rar7/rar seven-solid-volumes secret -s -v300k -hpsecret
    (cd src; ../rar6/rar a -idq -r ../plain.rar .); $J secret v/p.rar plain.rar; [ $? = 3 ] && pass "without encryption it is left alone" || fail "plain"
    $J - v/p.rar r/seven-names/a.rar; [ $? = 4 ] && pass "it asks for the password" || fail "no password" 
    cp r/seven-names/a.rar cut.rar; truncate -s 200000 cut.rar; $J secret v/c.rar cut.rar | cut -c1-200; bsdtar -tf v/c.rar 2>&1 | tail -1
    for i in $(seq 1 60); do python3 -I -c "
import random,sys; r=random.Random($i); b=bytearray(open('r/five-x/a.rar' if 0 else 'r/seven/a.rar','rb').read())
for _ in range(6): b[r.randrange(8,min(len(b),3000) if $i%2 else len(b))]=r.randrange(256)
open('bad.rar','wb').write(b)"; timeout 20 $J secret v/b.rar bad.rar > w 2>&1; c=$?; grep -qE 'IOException|EOFException|ok|Wrong|no enc|is not the same' w || { fail "damaged $i ($c): $(head -3 w | cut -c1-300)"; }; done; pass "60 damaged ones end well" ;;
 big) head -c 250000000 /dev/zero | openssl enc -aes-128-ctr -K 00 -iv 00 2>/dev/null | head -c 120000000 > src/big.bin; (for i in $(seq 1 25); do cat /usr/bin/python3.12; done) >> src/big.bin; (cd src; find . -type f -exec sha256sum {} + | sort -k2) > good.sum; one rar6/rar five-big secret -ma5 -m1 -psecret; one rar6/rar four-big secret -ma4 -m1 -psecret ;;
esac; done
[ $FAILED = 0 ] && echo ALL PASSED || { echo SOME FAILED; exit 1; }
