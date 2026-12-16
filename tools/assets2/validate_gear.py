#!/usr/bin/env python3
"""Validate the split landing-gear aircraft assets (assets/models/aircraft_manifest.json).

Usage:  python3 tools/assets2/validate_gear.py [--repo .] [--report tools/assets2/validate_gear-report.txt]
Requires: numpy (see tools/assets2/requirements-gear.txt). Exit code 0 = PASS.

Checks (per aircraft, per part):
  manifest schema/ids/categories, every listed file exists (OBJ primary + MTL + GLB copy, atlas.png),
  OBJ: triangles only, faces 'f v//vn', 'mtllib <stem>.mtl', materials defined in the MTL, SpotView paint prefixes,
       winding CCW-outward (face normal agrees with vn), no brand strings,
  GLB: strict glTF 2.0 binary, 1 mesh / 1 TRIANGLES primitive, POSITION+NORMAL+TEXCOORD_0 float32 only,
       UNSIGNED_SHORT indices, no extensions/animations/skins/morphs/cameras/lights/images/textures,
  OBJ vs GLB: same triangle count and bounds (same frame: metres, y up, nose -z; part files hinge-local, body = local + hinge_m),
  budgets: body <= 6000 tris, gear leg <= 800, door <= 100,
  frame: nose (glass_cockpit) at -z, body length matches length_m,
  animation: unit axis, keys monotonic, keys end at retract_deg, t_start/t_end in [0,1],
  retracted (t=1, incl. parent chain) part bounds inside body bounds + 5 cm,
  gear down: tyres touch ground_plane_y_gear_down (+-1 cm) and nothing goes below it,
  stricter: retracted gear vertices enclosed by body + closed doors (6 axis rays) and no part edge crosses the
  body skin or another moving part (gear vs door) at t = 0, 0.1, ... 1.0 (bounding-box check alone can't see poke-through).
"""
import json, os, re, struct, sys, math, argparse
import numpy as np
BRANDS=re.compile(r'airbus|boeing|embraer|bombardier|gulfstream|cessna|textron|\batr\b|dassault|lufthansa|emirates|indigo|air india|vistara|qatar|delta|united airlines|american airlines|ryanair|easyjet',re.I)
PAINT={'white','grey','belly','dark','glass','metal','tail','tyre'}
CATS={'narrowbody','widebody','regional_jet','turboprop','ga'}
BUDGET={'body':6000,'gear':800,'door':100}
def rotm(axis,deg):
    k=np.asarray(axis,float); k=k/np.linalg.norm(k); a=math.radians(deg)
    K=np.array([[0,-k[2],k[1]],[k[2],0,-k[0]],[-k[1],k[0],0]]); return np.eye(3)+math.sin(a)*K+(1-math.cos(a))*K@K
def M4(h,axis,deg):
    R=rotm(axis,deg); h=np.asarray(h,float); M=np.eye(4); M[:3,:3]=R; M[:3,3]=h-R@h; return M
def angle(keys,t):
    return float(np.interp(t,[k[0] for k in keys],[k[1] for k in keys])) if keys else 0.0
class V:
    def __init__(s): s.lines=[]; s.err=0; s.nchk=0
    def ok(s,cond,msg):
        s.nchk+=1
        if not cond: s.err+=1; s.lines.append('  FAIL '+msg)
        return cond
    def info(s,msg): s.lines.append(msg)
def read_mtl(path):
    mats=set()
    for l in open(path):
        if l.startswith('newmtl '): mats.add(l.split()[1])
    return mats
def read_obj(path,v):
    Vs=[];Ns=[];F=[];FN=[];FM=[];mtllib=None;cur=None;bad=0;txt=open(path).read()
    for l in txt.splitlines():
        if l.startswith('v '): Vs.append([float(x) for x in l.split()[1:4]])
        elif l.startswith('vn '): Ns.append([float(x) for x in l.split()[1:4]])
        elif l.startswith('mtllib '): mtllib=l.split()[1]
        elif l.startswith('usemtl '): cur=l.split()[1]
        elif l.startswith('vt '): bad+=1
        elif l.startswith('f '):
            t=l.split()[1:]
            if len(t)!=3 or not all(re.fullmatch(r'\d+//\d+',x) for x in t): bad+=1; continue
            F.append([int(x.split('//')[0])-1 for x in t]); FN.append([int(x.split('//')[1])-1 for x in t]); FM.append(cur)
    return dict(V=np.array(Vs),N=np.array(Ns),F=np.array(F,int),FN=np.array(FN,int),M=FM,mtllib=mtllib,bad=bad,brand=bool(BRANDS.search(txt)))
def read_glb(path,v,name):
    b=open(path,'rb').read(); out={}
    if not v.ok(len(b)>=20 and struct.unpack('<I',b[:4])[0]==0x46546C67,f'{name}: GLB magic'): return None
    ver,ln=struct.unpack('<II',b[4:12]); v.ok(ver==2 and ln==len(b),f'{name}: GLB version 2 / length header')
    jl,jt=struct.unpack('<II',b[12:20]); v.ok(jt==0x4E4F534A,f'{name}: first chunk JSON')
    js=json.loads(b[20:20+jl]); o=20+jl; bl,bt=struct.unpack('<II',b[o:o+8]); v.ok(bt==0x004E4942,f'{name}: second chunk BIN'); bin_=b[o+8:o+8+bl]
    v.ok(js.get('asset',{}).get('version')=='2.0',f'{name}: asset.version 2.0')
    for k in ['extensionsUsed','extensionsRequired','extensions','animations','skins','cameras','images','textures','samplers']:
        v.ok(k not in js or not js[k],f'{name}: no {k}')
    v.ok('KHR_' not in json.dumps(js) and 'draco' not in json.dumps(js).lower() and 'meshopt' not in json.dumps(js).lower(),f'{name}: no KHR_/draco/meshopt')
    v.ok(len(js.get('meshes',[]))==1,f'{name}: exactly one mesh')
    prims=js['meshes'][0]['primitives']; v.ok(len(prims)==1,f'{name}: exactly one primitive'); p=prims[0]
    v.ok(p.get('mode',4)==4,f'{name}: TRIANGLES'); v.ok('targets' not in p,f'{name}: no morph targets')
    v.ok(set(p['attributes'])=={'POSITION','NORMAL','TEXCOORD_0'},f'{name}: attributes exactly POSITION,NORMAL,TEXCOORD_0')
    for n in js.get('nodes',[]): v.ok(not any(k in n for k in ('skin','camera','extensions','weights')),f'{name}: plain node')
    v.ok(len(js['buffers'])==1 and 'uri' not in js['buffers'][0],f'{name}: single embedded buffer')
    def acc(i,ct,typ):
        a=js['accessors'][i]; bv=js['bufferViews'][a['bufferView']]
        v.ok(a['componentType']==ct and a['type']==typ,f'{name}: accessor {i} type {ct}/{typ}')
        v.ok('byteStride' not in bv or bv['byteStride'] in (0,{'VEC3':12,'VEC2':8,'SCALAR':2}[typ]),f'{name}: tight stride')
        n={'VEC3':3,'VEC2':2,'SCALAR':1}[typ]; dt={5126:np.float32,5123:np.uint16}[ct]
        off=bv.get('byteOffset',0)+a.get('byteOffset',0)
        return np.frombuffer(bin_,dt,count=a['count']*n,offset=off).reshape(a['count'],n) if n>1 else np.frombuffer(bin_,dt,count=a['count'],offset=off)
    P=acc(p['attributes']['POSITION'],5126,'VEC3'); N=acc(p['attributes']['NORMAL'],5126,'VEC3'); T=acc(p['attributes']['TEXCOORD_0'],5126,'VEC2'); I=acc(p['indices'],5123,'SCALAR')
    v.ok(len(I)%3==0 and int(I.max())<len(P),f'{name}: index range')
    a=js['accessors'][p['attributes']['POSITION']]; v.ok(np.allclose(a['min'],P.min(0),atol=1e-5) and np.allclose(a['max'],P.max(0),atol=1e-5),f'{name}: POSITION min/max')
    v.ok(((T>=0)&(T<=1)).all(),f'{name}: UVs inside atlas')
    v.ok(np.allclose(np.linalg.norm(N,axis=1),1,atol=1e-3),f'{name}: unit normals')
    v.ok(not BRANDS.search(json.dumps(js)),f'{name}: no brand strings')
    return dict(P=P.astype(float),N=N.astype(float),I=I.reshape(-1,3).astype(int))
def png_size(path):
    b=open(path,'rb').read(33)
    if b[:8]!=b'\x89PNG\r\n\x1a\n': return None
    w,h=struct.unpack('>II',b[16:24]); return w,h,b[25]
def rays_any(T,O,d):
    out=np.zeros(len(O),bool); e1=T[:,1]-T[:,0]; e2=T[:,2]-T[:,0]; p=np.cross(d,e2); det=(e1*p).sum(1); ok=np.abs(det)>1e-12; inv=np.where(ok,1/np.where(ok,det,1),0)
    for s in range(0,len(O),64):
        sv=O[s:s+64][:,None,:]-T[None,:,0]; u=(sv*p[None]).sum(2)*inv; q=np.cross(sv,e1[None]); vv=(q*d).sum(2)*inv; t=(q*e2[None]).sum(2)*inv
        out[s:s+64]=(ok&(u>=0)&(vv>=0)&(u+vv<=1)&(t>1e-6)).any(1)
    return out
def seg_hits(T,S0,S1):
    out=np.zeros(len(S0),bool); e1=T[:,1]-T[:,0]; e2=T[:,2]-T[:,0]
    for s in range(0,len(S0),32):
        o=S0[s:s+32][:,None,:]; d=(S1[s:s+32]-S0[s:s+32])[:,None,:]; p=np.cross(d,e2[None]); det=(e1[None]*p).sum(2); ok=np.abs(det)>1e-12; inv=np.where(ok,1/np.where(ok,det,1),0)
        sv=o-T[None,:,0]; u=(sv*p).sum(2)*inv; q=np.cross(sv,e1[None]); vv=(q*d).sum(2)*inv; t=(q*e2[None]).sum(2)*inv
        out[s:s+32]=(ok&(u>=1e-6)&(vv>=1e-6)&(u+vv<=1-1e-6)&(t>1e-6)&(t<1-1e-6)).any(1)
    return out
def main():
    ap=argparse.ArgumentParser(); ap.add_argument('--repo',default='.'); ap.add_argument('--report',default=None); ap.add_argument('--fast',action='store_true')
    a=ap.parse_args(); R=a.repo; base=os.path.join(R,'assets/models'); v=V()
    man=json.load(open(os.path.join(base,'aircraft_manifest.json')))
    v.info('validate_gear.py report - manifest assets/models/aircraft_manifest.json')
    v.ok(man.get('version')==1,'manifest version 1')
    for ac in man['aircraft']:
        aid=ac['id']; v.info(f'== {aid} ({ac.get("name_generic")})'); e0=v.err
        v.ok(re.fullmatch(r'[a-z0-9_]+',aid) is not None,f'{aid}: id lowercase a-z0-9_')
        v.ok(ac.get('category') in CATS,f'{aid}: category in {sorted(CATS)}')
        v.ok(not BRANDS.search(json.dumps(ac.get('name_generic',''))),f'{aid}: generic name without brands')
        for k in ['length_m','span_m','body','body_glb','atlas','parts','retract_s','extend_s','ground_plane_y_gear_down']: v.ok(k in ac,f'{aid}: field {k}')
        gp=ac['ground_plane_y_gear_down']
        ps=png_size(os.path.join(base,ac['atlas'])) if os.path.exists(os.path.join(base,ac['atlas'])) else None
        v.ok(ps is not None and ps[0]==ps[1] and ps[0] in (1024,2048) and ps[2]==2,f'{aid}: atlas.png exists, RGB 1024 or 2048 square')
        def load(objrel,glbrel,name,kind):
            op=os.path.join(base,objrel); gpth=os.path.join(base,glbrel); mp=op[:-4]+'.mtl'
            if not (v.ok(os.path.exists(op),f'{name}: {objrel} exists') and v.ok(os.path.exists(gpth),f'{name}: {glbrel} exists') and v.ok(os.path.exists(mp),f'{name}: mtl exists')): return None
            o=read_obj(op,v); g=read_glb(gpth,v,name); mats=read_mtl(mp)
            v.ok(o['bad']==0,f'{name}: OBJ faces are triangles written f v//vn (no vt)')
            v.ok(o['mtllib']==os.path.basename(mp),f'{name}: mtllib {os.path.basename(mp)}')
            v.ok(set(o['M'])<=mats,f'{name}: all usemtl defined in MTL')
            v.ok(all(m and m.split('_')[0] in PAINT for m in set(o['M'])),f'{name}: material prefixes are SpotView paint keys')
            v.ok(not o['brand'],f'{name}: OBJ has no brand strings')
            P=o['V'][o['F']]; gn=np.cross(P[:,1]-P[:,0],P[:,2]-P[:,0]); vn=o['N'][o['FN']].sum(1); agree=((gn*vn).sum(1)>0).mean()
            v.ok(agree>0.995,f'{name}: CCW winding agrees with normals ({agree*100:.2f}%)')
            if g is not None:
                v.ok(len(g['I'])==len(o['F']),f'{name}: OBJ/GLB triangle count {len(o["F"])}/{len(g["I"])}')
                v.ok(np.allclose(g['P'].min(0),o['V'].min(0),atol=2e-3) and np.allclose(g['P'].max(0),o['V'].max(0),atol=2e-3),f'{name}: OBJ/GLB same frame & bounds')
            v.ok(len(o['F'])<=BUDGET[kind],f'{name}: {len(o["F"])} tris <= {BUDGET[kind]}')
            return dict(T=P,F=o['F'],V=o['V'],M=np.array(o['M']),tris=len(o['F']))
        body=load(ac['body'],ac['body_glb'],aid+'/body','body')
        if body is None: continue
        bmin=body['V'].min(0); bmax=body['V'].max(0)
        v.ok(abs((bmax[2]-bmin[2])-ac['length_m'])<0.05,f'{aid}: body length {bmax[2]-bmin[2]:.3f} m matches length_m')
        gl=body['T'][body['M']=='glass_cockpit']
        v.ok(len(gl)>0 and gl.reshape(-1,3)[:,2].mean()<0,f'{aid}: cockpit glazing at -z (nose -Z)')
        parts={}; 
        for p in ac['parts']:
            pid=p['id']; v.ok(re.fullmatch(r'[a-z0-9_]+',pid) is not None,f'{aid}/{pid}: id pattern')
            for k in ['file','glb','kind','hinge_m','axis','retract_deg','order','t_start','t_end','keys']: v.ok(k in p,f'{aid}/{pid}: field {k}')
            d=load(p['file'],p['glb'],f'{aid}/{pid}',p['kind'])
            if d is None: continue
            v.ok(abs(np.linalg.norm(p['axis'])-1)<1e-6,f'{aid}/{pid}: unit axis')
            v.ok(0<=p['t_start']<=p['t_end']<=1,f'{aid}/{pid}: 0<=t_start<=t_end<=1')
            ks=p['keys']
            if p.get('fixed'): v.ok(ks==[] and p['retract_deg']==0,f'{aid}/{pid}: fixed gear has no motion')
            else:
                v.ok(all(ks[i][0]<ks[i+1][0] for i in range(len(ks)-1)),f'{aid}/{pid}: keys strictly increasing t')
                v.ok(abs(ks[-1][1]-p['retract_deg'])<1e-6,f'{aid}/{pid}: last key == retract_deg')
                v.ok(abs(ks[0][0]-p['t_start'])<1e-9 and abs(ks[-1][0]-p['t_end'])<1e-9,f'{aid}/{pid}: keys span t_start..t_end')
            if p['kind']=='door' and p.get('open_when_down'): v.ok(p['retract_deg']!=0,f'{aid}/{pid}: open_when_down door closes on retraction')
            h=np.asarray(p['hinge_m'],float); d['T']=d['T']+h; d['V']=d['V']+h   # part files are hinge-local: body coords = local + hinge_m
            parts[pid]=dict(p=p,d=d)
        def Mat(pid,t):
            p=parts[pid]['p']; M=M4(p['hinge_m'],p['axis'],angle(p['keys'],t))
            return Mat(p['parent'],t)@M if p.get('parent') else M
        def posed(pid,t):
            M=Mat(pid,t); T=parts[pid]['d']['T']; return (T.reshape(-1,3)@M[:3,:3].T+M[:3,3]).reshape(-1,3,3)
        # gear down: tyres touch ground; nothing below
        allmin=min(parts[q]['d']['V'][:,1].min() for q in parts)
        v.ok(allmin>=gp-0.01,f'{aid}: nothing below ground plane in gear-down pose (min y {allmin:.3f}, ground {gp})')
        for pid,q in parts.items():
            if q['p']['kind']!='gear': continue
            ty=q['d']['T'][q['d']['M']=='tyre_rubber']
            if len(ty)==0: continue
            mn=ty.reshape(-1,3)[:,1].min()
            if not q['p'].get('parent') and not any(parts[c]['p'].get('parent')==pid for c in parts) or len(ty):
                v.ok(abs(mn-gp)<=0.01,f'{aid}/{pid}: tyres touch ground_plane_y_gear_down (min y {mn:.4f} vs {gp})')
        # retracted bbox
        for pid in parts:
            P=posed(pid,1.0).reshape(-1,3); lo=P.min(0); hi=P.max(0)
            v.ok((lo>=bmin-0.05).all() and (hi<=bmax+0.05).all(),f'{aid}/{pid}: retracted part inside body bounding box (+5 cm)')
        # stricter: enclosure + transit crossings
        moving=[q for q in parts if not parts[q]['p'].get('fixed')]
        if moving and not a.fast:
            Tc=np.concatenate([body['T']]+[posed(q,1.0) for q in parts if parts[q]['p']['kind']=='door'])
            for pid in moving:
                if parts[pid]['p']['kind']!='gear': continue
                pts=np.unique(np.round(posed(pid,1.0).reshape(-1,3),4),axis=0); ok=np.ones(len(pts),bool)
                for dd in np.eye(3).tolist()+(-np.eye(3)).tolist(): ok&=rays_any(Tc,pts,np.array(dd))
                v.ok(ok.all(),f'{aid}/{pid}: retracted gear fully enclosed by skin + closed doors ({(~ok).sum()} of {len(pts)} vertices outside)')
            worst={}
            for t in [i/10 for i in range(11)]:
                PP={q:posed(q,t) for q in moving}
                for pid in moving:
                    fam={pid,parts[pid]['p'].get('parent')}|{c for c in moving if parts[c]['p'].get('parent')==pid}
                    tg=[body['T']]+[PP[q] for q in moving if q not in fam and not (parts[q]['p']['kind']=='door' and parts[pid]['p']['kind']=='door')]
                    A=PP[pid]; s0=np.concatenate([A[:,0],A[:,1],A[:,2]]); s1=np.concatenate([A[:,1],A[:,2],A[:,0]])
                    n=int(seg_hits(np.concatenate(tg),s0,s1).sum())
                    if n: worst.setdefault(pid,[]).append((t,n))
            for pid in moving: v.ok(pid not in worst,f'{aid}/{pid}: no skin/part crossings during transit t=0..1 {worst.get(pid,"")}')
        summ=', '.join(f'{q}:{parts[q]["d"]["tris"]}' for q in parts)
        v.info(f'  body {body["tris"]} tris; parts {summ}; {"PASS" if v.err==e0 else "FAIL (%d)"%(v.err-e0)}')
    res=f'RESULT: {"PASS" if v.err==0 else "FAIL"} - {len(man["aircraft"])} aircraft, {v.nchk} checks, {v.err} failures'
    v.info(res); txt='\n'.join(v.lines)+'\n'; print(txt)
    if a.report: open(os.path.join(R,a.report) if not os.path.isabs(a.report) else a.report,'w').write(txt)
    return 0 if v.err==0 else 1
if __name__=='__main__': sys.exit(main())
