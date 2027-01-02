#!/bin/bash
# The thumb on a folder with names of one and of two lines: pictures of each step.
. ./start.sh; D=/sdcard/Lista
adb shell "mkdir -p $D; cd $D; i=100; while [ \$i -lt 340 ]; do if [ \$((i % 6)) = 0 ] || [ \$i -gt 322 -a \$((i % 2)) = 0 ]; then echo > \"f\$i a name that is so long that it needs two lines in the list.txt\"; else echo > f\$i.txt; fi; i=\$((i+1)); done"
view $D; sleep 6; shot start
n=0; for _ in $(seq 34); do adb shell input swipe $((W/4)) $((H*6/10)) $((W/4)) $((H*35/100)) 250; n=$((n+1)); timeout 30 adb exec-out screencap -p > out/f$(printf %02d $n).png; done
python3 - $W $H <<'P'
import sys,glob
from PIL import Image
W,H=int(sys.argv[1]),int(sys.argv[2]); fs=sorted(glob.glob('out/f*.png')); base=None; S=Image.new('RGB',(40*len(fs),H)); ys=[]
ims=[Image.open(f).convert('RGB') for f in fs]
for i,im in enumerate(ims): S.paste(im.crop((W//2-38,0,W//2,H)),(40*i,0))
S.resize((S.width,H//2)).save('out/strip.png')
# The thumb: the longest run of one colour that is not the background, in the last columns of the left panel.
for im in ims:
    best=(0,0)
    for x in range(W//2-14,W//2-2,2):
        col=[im.getpixel((x,y)) for y in range(int(H*.12),int(H*.9))]; bg=max(set(col),key=col.count); run=s=0
        for k,c in enumerate(col+[bg]):
            if sum(abs(a-b) for a,b in zip(c,bg))>60: run+=1
            else:
                if run>best[0] and run>60: best=(run,k-run)
                run=0
    ys.append(best[1] if best[0] else None)
print('      thumb:',ys); v=[y for y in ys if y is not None]; back=[a-b for a,b in zip(v,v[1:]) if b<a]
print('      steps back:',len(back),'the biggest',max(back,default=0),'pixels')
P
ui | grep -oE 'text="f3[23][0-9][^"]*"' | tail -2 | sed 's/^/      /'; shot end
[ -n "$(at text f339.txt)" ] && pass "the last file is reached" || fail "the last file is not reached"
# From the top, with the thumb, in one go to the end.
view /sdcard; sleep 2; adb shell input keyevent BACK; view $D; sleep 3; adb shell am force-stop $PKG; view $D; sleep 7; adb shell input swipe $((W/4)) $((H*6/10)) $((W/4)) $((H*5/10)) 250
python3 - $W $H <<'P' > pos
import sys,subprocess,io
from PIL import Image
W,H=int(sys.argv[1]),int(sys.argv[2]); im=Image.open(io.BytesIO(subprocess.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout)).convert('RGB'); im.save('out/thumb.png'); best=(0,0,0)
for x in range(W//2-14,W//2-2,2):
    col=[im.getpixel((x,y)) for y in range(int(H*.1),int(H*.9))]; bg=max(set(col),key=col.count); run=0
    for k,c in enumerate(col+[bg]):
        if sum(abs(a-b) for a,b in zip(c,bg))>60: run+=1
        else:
            if run>best[0]: best=(run,k-run//2+int(H*.1),x)
            run=0
print(best[2],best[1])
P
echo "      thumb at $(cat pos)"; adb shell input swipe $(cat pos) $((W/2-8)) $((H*97/100)) 1500; sleep 2; shot dragged
[ -n "$(at text f339.txt)" ] && pass "dragged, it takes to the end" || fail "dragged, it does not"
end
