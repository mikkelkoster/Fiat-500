# Converts the Phosphor SVGs in an .xcassets folder to Android vector drawables.
# Usage: python3 docs/android/svg2vd.py FiatPreheat/Resources/Assets.xcassets android/app/src/main/res/drawable
import re, sys, os, xml.etree.ElementTree as ET
src, out = sys.argv[1], sys.argv[2]
def nums(s): return [float(x) for x in re.findall(r'-?[\d.]+(?:e-?\d+)?', s)]
def f(x): return ('%.3f' % x).rstrip('0').rstrip('.')
for d in sorted(os.listdir(src)):
    if not d.startswith('ph-') or not d.endswith('.imageset'): continue
    svgs=[x for x in os.listdir(os.path.join(src,d)) if x.endswith('.svg')]
    if not svgs: continue
    root=ET.parse(os.path.join(src,d,svgs[0])).getroot()
    vx,vy,vw,vh=nums(root.get('viewBox'))
    size=max(vw,vh); ox=vx-(size-vw)/2; oy=vy-(size-vh)/2
    sw=root.get('stroke-width','16')
    paths=[]
    for el in root.iter():
        tag=el.tag.split('}')[-1]
        if tag=='path': paths.append(el.get('d'))
        elif tag=='circle':
            cx,cy,r=float(el.get('cx')),float(el.get('cy')),float(el.get('r'))
            paths.append(f"M{f(cx-r)},{f(cy)}a{f(r)},{f(r)} 0 1,0 {f(2*r)},0a{f(r)},{f(r)} 0 1,0 {f(-2*r)},0Z")
        elif tag=='line':
            paths.append(f"M{el.get('x1')},{el.get('y1')}L{el.get('x2')},{el.get('y2')}")
        elif tag in ('polyline','polygon'):
            p=nums(el.get('points')); pts=list(zip(p[::2],p[1::2]))
            s='M'+f(pts[0][0])+','+f(pts[0][1])+''.join('L'+f(a)+','+f(b) for a,b in pts[1:])
            paths.append(s+('Z' if tag=='polygon' else ''))
        elif tag=='rect':
            x,y,w,h=[float(el.get(k)) for k in ('x','y','width','height')]; r=float(el.get('rx','0'))
            paths.append(f"M{f(x+r)},{f(y)}H{f(x+w-r)}A{f(r)},{f(r)} 0 0,1 {f(x+w)},{f(y+r)}V{f(y+h-r)}A{f(r)},{f(r)} 0 0,1 {f(x+w-r)},{f(y+h)}H{f(x+r)}A{f(r)},{f(r)} 0 0,1 {f(x)},{f(y+h-r)}V{f(y+r)}A{f(r)},{f(r)} 0 0,1 {f(x+r)},{f(y)}Z")
    name='ph_'+d[3:-9].replace('-','_')
    body=''.join(f'''        <path android:pathData="{p}" android:strokeColor="#FFFFFFFF" android:strokeWidth="{sw}" android:strokeLineCap="round" android:strokeLineJoin="round" android:fillColor="#00000000"/>\n''' for p in paths)
    xml=f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Phosphor "{d[3:-9]}" (regular), converted from FiatPreheat/Resources/Assets.xcassets. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="{f(size)}" android:viewportHeight="{f(size)}">
    <group android:translateX="{f(-ox)}" android:translateY="{f(-oy)}">
{body}    </group>
</vector>
'''
    open(os.path.join(out,name+'.xml'),'w').write(xml)
    print(name)
