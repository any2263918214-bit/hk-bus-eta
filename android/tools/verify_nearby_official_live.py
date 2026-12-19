import gzip,json,math,time,urllib.request,urllib.parse
from datetime import datetime,timezone,timedelta
from pathlib import Path
P=str(Path(__file__).resolve().parents[1]/'app/src/main/assets/nearby_index.json.gz')
idx=json.loads(gzip.decompress(open(P,'rb').read()))
stops=idx['stops']; routes=idx['routes']
print('stops',len(stops),'routes',len(routes))
def dist(a,b,c,d):
    dx=(a-c)*111320; dy=(b-d)*103000; return math.hypot(dx,dy)
now=int(time.time()*1000); HKT=timezone(timedelta(hours=8))
def get(u):
    try:
        r=urllib.request.urlopen(urllib.request.Request(u,headers={'User-Agent':'Mozilla/5.0','Accept':'application/json'}),timeout=10)
        return json.loads(r.read())
    except Exception as e:
        return {'ERR':str(e)}
def parse_t(s):
    try:
        return int(datetime.fromisoformat(s).timestamp()*1000)
    except Exception:
        return None
def fetch_etas(co,sid):
    if co in ('KMB','LWB'): u='https://data.etabus.gov.hk/v1/transport/kmb/stop-eta/'+urllib.parse.quote(sid)
    elif co=='CTB': u='https://rt.data.gov.hk/v1/transport/batch/stop-eta/ctb/'+urllib.parse.quote(sid)
    elif co=='NLB': u='https://rt.data.gov.hk/v1/transport/batch/stop-eta/nlb/'+urllib.parse.quote(sid)
    elif co=='GMB': u='https://data.etagmb.gov.hk/eta/stop/'+urllib.parse.quote(sid)
    else: return None
    d=get(u)
    if not isinstance(d,dict) or 'ERR' in d: return None
    rows=[]
    for e in d.get('data',[]) or []:
        if co=='GMB':
            ts=[parse_t(x.get('timestamp','')) for x in e.get('eta',[]) or []]
            ts=[t for t in ts if t]
            rows.append({'route':str(e.get('route_id')),'route_id':str(e.get('route_id')),'route_seq':e.get('route_seq'),'dir':'','dest':'','etas':ts})
        else:
            t=parse_t(e.get('eta',''))
            if t: rows.append({'route':str(e.get('route')),'dir':str(e.get('dir') or ''),'dest':str(e.get('dest') or ''),'route_id':'','route_seq':0,'etas':[t]})
    return rows
def search(ola,olo,dla,dlo,deadline,origin_name, dest_name):
    near=[]
    for i,s in enumerate(stops):
        d=dist(ola,olo,s[1],s[2])
        if d<=650: near.append((d,i))
    near.sort()
    dests={}
    for i,s in enumerate(stops):
        d=dist(dla,dlo,s[1],s[2])
        if d<=650: dests[i]=d
    # all occurrences per stop + alight options per route
    occ={}; alight={}
    for ri,r in enumerate(routes):
        seq=r[5]; cum=r[6]; drop=r[8]
        for pos,si in enumerate(seq):
            occ.setdefault(si,[]).append((ri,pos))
            if si in dests and (not drop or pos>=len(drop) or drop[pos]!='0'):
                alight.setdefault(ri,[]).append((pos,dests[si],si))
    # plans
    plans=[]
    for d,si in near[:80]:
        s=stops[si]
        w=max(1,round(d*1.28/78))
        for ri,board in occ.get(si,[]):
            r=routes[ri]; co=r[0]; seq=r[5]; cum=r[6]; pickup=r[7]; drop=r[8]
            if pickup and board<len(pickup) and pickup[board]=='0': continue
            best=None
            for apos,ad,ai in alight.get(ri,[]):
                if apos<=board: continue
                tenths=cum[apos]-cum[board]
                if tenths<=0: continue
                ride=max(1,round(tenths/10)); post=0 if ad<=20 else max(1,round(ad*1.28/78))
                score=ride+post
                if best is None or score<best[0]: best=(score,ride,post,ai,apos)
            if not best: continue
            score,ride,post,ai,apos=best
            if w+2+ride+post <= (deadline-now)/60000:
                plans.append((w+ride+post,co,r,si,w,ride,post,stops[ai][0]))
    plans.sort()
    print('\nScenario',origin_name,'->',dest_name,'near stops',len(near),'plans',len(plans),'top',[(p[1],p[2][1],stops[p[3]][0],p[4],p[5],p[6]) for p in plans[:8]])
    cache={}; besttrip=None
    for low,co,r,si,w,ride,post,dest_stop in plans[:30]:
        s=stops[si]; key=(co,si)
        if key not in cache:
            rows=None; used=None
            for sid in s[3][:2]:
                rows=fetch_etas(co,sid)
                if rows: used=sid; break
            cache[key]=(rows,used)
        rows,used=cache[key]
        if not rows: continue
        for e in rows:
            match=False
            if co in ('KMB','LWB','CTB'):
                match=e['route'].strip()==r[1].strip() and e['dir'].strip().upper()==('O' if r[2]!='2' else 'I')
            elif co=='NLB':
                def norm(x): return ''.join(ch for ch in x.lower() if ch.isalnum())
                x=norm(r[4]); y=norm(e['dest']); match=e['route'].strip()==r[1].strip() and bool(x and y and (x==y or (len(min(x,y,key=len))>=4 and (x.startswith(y) or y.startswith(x)))))
            elif co=='GMB':
                match=e['route_id']==str(r[3]) and e['route_seq']==int(r[2])
            if not match: continue
            for t in e['etas']:
                eta=max(0,(t-now)//60000)
                if t<now-15000: continue
                if eta < w+2: continue
                arr=t+ride*60000+post*60000
                if arr>deadline: continue
                cand=(arr,w,co,r[1],s[0],s[3][:1],eta,ride,post)
                if besttrip is None or cand<besttrip: besttrip=cand
    print('BEST',besttrip)
    assert besttrip and besttrip[0]<=deadline, 'no official-ETA candidate for '+origin_name
    return besttrip
def main():
    found=[]
    for nm,o,d in [
        ('Mong Kok->TST',(22.3193,114.1694),(22.2946,114.1690)),
        ('Central->Causeway Bay',(22.2819,114.1582),(22.2800,114.1850)),
        ('Sha Tin->Kowloon Tong',(22.3820,114.1880),(22.3370,114.1760)),
        ('Sai Kung->Kowloon Bay',(22.3825,114.2708),(22.3230,114.2140)),
        ('Tsuen Wan->Kwai Fong',(22.3710,114.1130),(22.3570,114.1290)),
    ]:
        found.append(search(o[0],o[1],d[0],d[1],now+60*60000,o and nm,d and nm.split('->')[1]))
    print('NEARBY OFFICIAL LIVE CHECK: PASS | scenarios=%d' % len(found))

if __name__ == '__main__':
    main()
