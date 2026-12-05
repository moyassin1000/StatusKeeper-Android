from PIL import Image, ImageDraw
from pathlib import Path
import random, math, subprocess
out=Path("app/src/androidTest/assets/store-demo")
out.mkdir(parents=True,exist_ok=True)
palettes=[
 ("01-mountains.jpg", (42,92,153),(255,188,139),[(72,89,142),(41,67,105),(23,60,68)]),
 ("02-coast.jpg", (19,105,143),(177,222,225),[(50,139,152),(23,109,128),(14,77,99)]),
 ("03-desert.jpg", (104,76,129),(255,204,140),[(205,139,113),(165,101,82),(108,65,73)]),
 ("04-forest.jpg", (64,117,119),(214,232,191),[(88,138,120),(41,99,92),(19,64,69)]),
 ("05-evening.jpg", (33,30,91),(230,145,151),[(112,79,137),(74,59,113),(35,43,88)]),
 ("06-lake.jpg", (45,124,172),(213,222,191),[(93,135,158),(52,98,128),(23,73,91)])]
for n,(name,top,bottom,colors) in enumerate(palettes):
    w,h=960,1280
    im=Image.new("RGB",(w,h)); d=ImageDraw.Draw(im)
    for y in range(h):
        t=min(1,y/(h*.8)); c=tuple(round(a+(b-a)*t) for a,b in zip(top,bottom))
        d.line((0,y,w,y),fill=c)
    rng=random.Random(721+n)
    x=250+90*n%500; y=320
    d.ellipse((x-76,y-76,x+76,y+76),fill=(255,229,174))
    for k,col in enumerate(colors):
        base=660+k*175
        pts=[(-40,h),(-40,base)]
        for j in range(11):
            xx=j*w/10
            yy=base-100*math.sin(j*.88+n*.7+k)-rng.randint(0,135)
            pts.append((int(xx),int(yy)))
        pts.extend([(w+40,base),(w+40,h)])
        d.polygon(pts,fill=col)
    for j in range(30):
        xx=rng.randrange(w); yy=rng.randrange(1030,h)
        d.line((xx,yy,xx+rng.randrange(8,46),yy),fill=tuple(min(255,v+15) for v in colors[-1]),width=2)
    im.save(out/name,quality=93)
subprocess.run(["ffmpeg","-hide_banner","-loglevel","error","-y","-loop","1","-i",str(out/"02-coast.jpg"),"-f","lavfi","-i","sine=frequency=220:sample_rate=44100","-t","12","-vf","scale=480:640","-c:v","libx264","-pix_fmt","yuv420p","-r","24","-c:a","aac","-b:a","64k","-movflags","+faststart",str(out/"07-coast-video.mp4")],check=True)
