def find(im):
    """(top, bottom, x) of the thumb of the left panel: the longest run of blue beside the middle."""
    W,H=im.size; best=None
    for x in range(W//2-16,W//2,2):
        run=0
        for y in range(int(H*.07),int(H*.9)):
            r,g,b=im.getpixel((x,y))
            if b-r>100: run+=1
            else:
                if run>40 and (not best or run>best[1]-best[0]): best=(y-run,y,x)
                run=0
    return best
