/* 下一班 · 地政總署 3D 行人道路網 — 客戶端路由核心
 * 兩種模式：
 *   1. 全港完整圖（預設，PEDG v1 二進位，ped-graph.bin）：由官方 CSDI
 *      LandsD 3D Pedestrian Network 全部 465,892 條 enabled features 建構，
 *      全圖精確 Dijkstra + 沿折線吸附，保證最短路徑。
 *      const g = await PedRouter.loadFull(); PedRouter.route(g, from, to);
 *   2. 舊版圖塊 API（loadTile/buildGraph，保留給舊測試與工具用）。
 */
(function(root){
  'use strict';
  const TILE_DEG = 0.01;
  const KX = 111320 * Math.cos(22.366 * Math.PI / 180);
  const KY = 110540;
  const tileCache = new Map();

  function toXY(lat, lon){ return [lon * KX, lat * KY]; }
  function mdist(a, b){ return Math.hypot((a[0]-b[0])*KX, (a[1]-b[1])*KY); }
  function fmtTile(v){
    /* 14.36 -> "14.360"；避免浮點誤差令 boundary 落錯格 */
    return (Math.round(v * 1000) / 1000).toFixed(3);
  }
  function tileIdFor(lat, lon){
    return fmtTile(Math.floor((lat + 1e-9) / TILE_DEG) * TILE_DEG)
      + '_' + fmtTile(Math.floor((lon + 1e-9) / TILE_DEG) * TILE_DEG);
  }
  function tileBBox(id){
    const p = id.split('_');
    const la = +p[0], lo = +p[1];
    return [la, lo, la + TILE_DEG, lo + TILE_DEG];
  }
  function tileIdsForBBox(minLat, minLon, maxLat, maxLon, pad){
    pad = pad || 0.0008;
    const a = tileIdFor(minLat - pad, minLon - pad);
    const b = tileIdFor(maxLat + pad, maxLon + pad);
    const [la0, lo0] = a.split('_').map(Number);
    const [la1, lo1] = b.split('_').map(Number);
    const out = [];
    for (let la = la0; la <= la1 + 1e-9; la += TILE_DEG){
      for (let lo = lo0; lo <= lo1 + 1e-9; lo += TILE_DEG){
        out.push(fmtTile(la) + '_' + fmtTile(lo));
      }
    }
    return out;
  }
  function loadTile(id, base){
    if (tileCache.has(id)) return tileCache.get(id);
    base = base || 'ped-tiles/';
    const p = fetch(base + id + '.json', {cache: 'force-cache'}).then(function(r){
      if (!r.ok) throw new Error('tile ' + id + ' ' + r.status);
      return r.json();
    });
    tileCache.set(id, p);
    return p;
  }

  function buildGraph(tiles){
    const nodes = [];         // [latE6, lonE6, zE1]
    const grid = new Map();   // "la5,lo5" -> [nodeIdx,...]
    const edges = new Map();  // eid -> edge
    function nearNode(la, lo, z){
      const gx = Math.round(la * 1e5), gy = Math.round(lo * 1e5);
      for (let ix = gx - 1; ix <= gx + 1; ix++){
        for (let iy = gy - 1; iy <= gy + 1; iy++){
          const arr = grid.get(ix + ',' + iy);
          if (!arr) continue;
          for (let k = 0; k < arr.length; k++){
            const i = arr[k], q = nodes[i];
            const qla = q[0] / 1e6, qlo = q[1] / 1e6, qz = q[2] / 10;
            if (Math.abs(qz - z) <= 0.8 && Math.hypot((qla - la) * KY, (qlo - lo) * KX) <= 1.2) return i;
          }
        }
      }
      return -1;
    }
    (Array.isArray(tiles) ? tiles : [tiles]).forEach(function(t){
      if (!t || !t.nodes) return;
      const local = new Array(t.nodes.length);
      for (let i = 0; i < t.nodes.length; i++){
        const n = t.nodes[i];
        const la = n[0] / 1e6, lo = n[1] / 1e6, z = n[2] / 10;
        let idx = nearNode(la, lo, z);
        if (idx < 0){
          idx = nodes.length;
          nodes.push(n);
          const key = Math.round(la * 1e5) + ',' + Math.round(lo * 1e5);
          const arr = grid.get(key);
          if (arr) arr.push(idx); else grid.set(key, [idx]);
        }
        local[i] = idx;
      }
      const names = t.names || [];
      const es = t.edges || [];
      for (let i = 0; i < es.length; i++){
        const e = es[i];
        if (edges.has(e.e)) continue;
        edges.set(e.e, {
          id: e.e, a: local[e.a], b: local[e.b], l: e.l || 0,
          ft: e.f || 0, wp: e.w || 0, dir: e.d || 0,
          wa: e.c || 0, loc: e.o || 0, x: e.x || 0,
          name: (e.n !== undefined && names[e.n]) ? names[e.n] : '',
          p: e.p || null
        });
      }
    });
    const adj = new Map();
    function addAdj(u, v, e){ let a = adj.get(u); if (!a){ a = []; adj.set(u, a); } a.push([v, e.l, e.id]); }
    edges.forEach(function(e){
      if (e.x) return;
      if (e.dir === 1) addAdj(e.a, e.b, e);
      else if (e.dir === -1) addAdj(e.b, e.a, e);
      else { addAdj(e.a, e.b, e); addAdj(e.b, e.a, e); }
    });
    return {nodes: nodes, edges: edges, adj: adj, _xy: null};
  }

  function nodeLatLon(g, i){ const q = g.nodes[i]; return [q[0] / 1e6, q[1] / 1e6]; }
  function nodeXY(g, i){ const q = g.nodes[i]; return toXY(q[0] / 1e6, q[1] / 1e6); }

  function segProj(p, a, b){
    const dx = b[0] - a[0], dy = b[1] - a[1];
    const d2 = dx * dx + dy * dy;
    let t = 0;
    if (d2 > 1e-9) t = Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / d2));
    const x = a[0] + t * dx, y = a[1] + t * dy;
    return {d: Math.hypot(p[0] - x, p[1] - y), t: t, x: x, y: y};
  }
  function snap(g, lat, lon, opts){
    opts = opts || {};
    const p = toXY(lat, lon);
    let best = null;
    g.edges.forEach(function(e){
      if (e.x) return;
      if (!opts.allowPaid && e.loc === 3) return;
      const a = nodeXY(g, e.a), b = nodeXY(g, e.b);
      const sp = segProj(p, a, b);
      if (!best || sp.d < best.d) best = {d: sp.d, e: e, t: sp.t, x: sp.x, y: sp.y};
    });
    if (!best) return null;
    /* 由 meters 反推 lat/lon（用局部投影反算） */
    const q = best.e;
    const ala = g.nodes[q.a][0] / 1e6, alo = g.nodes[q.a][1] / 1e6;
    const bla = g.nodes[q.b][0] / 1e6, blo = g.nodes[q.b][1] / 1e6;
    best.lat = ala + (bla - ala) * best.t;
    best.lon = alo + (blo - alo) * best.t;
    return best;
  }

  function edgeCoords(g, e, fromNode, toNode){
    /* returns [[lat,lon],...] from fromNode side to toNode side, including p interior */
    const a = nodeLatLon(g, e.a), b = nodeLatLon(g, e.b);
    let arr;
    if (e.p && e.p.length >= 4){
      arr = [a];
      for (let i = 0; i < e.p.length; i += 2) arr.push([e.p[i] / 1e6, e.p[i + 1] / 1e6]);
      arr.push(b);
    } else arr = [a, b];
    if (fromNode === e.b) arr.reverse();
    return arr;
  }

  function binaryHeap(){
    const a = [];
    return {
      push: function(item){ a.push(item); let i = a.length - 1; while (i > 0){ const p = (i - 1) >> 1; if (a[p][0] <= a[i][0]) break; const t = a[p]; a[p] = a[i]; a[i] = t; i = p; } },
      pop: function(){ if (!a.length) return null; const top = a[0], last = a.pop(); if (a.length){ a[0] = last; let i = 0; for (;;){ let l = i * 2 + 1, r = l + 1, m = i; if (l < a.length && a[l][0] < a[m][0]) m = l; if (r < a.length && a[r][0] < a[m][0]) m = r; if (m === i) break; const t = a[m]; a[m] = a[i]; a[i] = t; i = m; } } return top; },
      size: function(){ return a.length; }
    };
  }

  function route(g, from, to, opts){
    opts = opts || {};
    if (g && g.full && g.full === true) return routeFull(g, from, to, opts);
    const s = snap(g, from.lat, from.lon, opts);
    const t = snap(g, to.lat, to.lon, opts);
    if (!s || !t) return null;
    if (s.e.id === t.e.id) {
      /* same edge: direct along edge if direction permits; fall back to endpoints via graph */
    }
    const starts = [];
    function addStart(node, w){ starts.push({node: node, w: w}); }
    const se = s.e;
    if (se.dir === 0 || se.dir === -1) addStart(se.a, s.t * se.l);
    if (se.dir === 0 || se.dir === 1) addStart(se.b, (1 - s.t) * se.l);
    const ends = new Map();
    const te = t.e;
    if (te.dir === 0 || te.dir === 1) ends.set(te.a, t.t * te.l);
    if (te.dir === 0 || te.dir === -1){
      const w = (1 - t.t) * te.l;
      if (!ends.has(te.b) || w < ends.get(te.b)) ends.set(te.b, w);
    }
    /* Same-edge direct shortcut (only when the snapped points lie on the same edge & direction allows) */
    let direct = null;
    if (se.id === te.id){
      const dt = t.t - s.t;
      let ok = false, w = 0;
      if (dt >= 0 && (se.dir === 0 || se.dir === 1)){ ok = true; w = dt * se.l; }
      if (dt <= 0 && (se.dir === 0 || se.dir === -1)){ ok = true; w = -dt * se.l; }
      if (ok) direct = w;
    }

    const dist = new Map(), prev = new Map();
    const heap = binaryHeap();
    starts.forEach(function(st){ if (!dist.has(st.node) || st.w < dist.get(st.node)){ dist.set(st.node, st.w); prev.set(st.node, null); heap.push([st.w, st.node]); } });
    let bestEnd = direct === null ? Infinity : direct, bestNode = null;
    while (heap.size()){
      const cur = heap.pop(), d = cur[0], u = cur[1];
      if (d > (dist.get(u) === undefined ? Infinity : dist.get(u))) continue;
      if (d >= bestEnd) continue;
      const endW = ends.get(u);
      if (endW !== undefined && d + endW < bestEnd){ bestEnd = d + endW; bestNode = u; }
      const list = g.adj.get(u);
      if (!list) continue;
      for (let i = 0; i < list.length; i++){
        const v = list[i][0], w = list[i][1], eid = list[i][2];
        const nd = d + w;
        if (nd < (dist.get(v) === undefined ? Infinity : dist.get(v))){
          dist.set(v, nd); prev.set(v, [u, eid]); heap.push([nd, v]);
        }
      }
    }
    if (bestNode === null && direct === null) return null;

    let path = [];
    const via = [];
    if (bestNode === null){
      /* direct on same edge */
      path = [[s.lat, s.lon], [t.lat, t.lon]];
      via.push(se.name);
    } else {
      /* reconstruct node->node edges, then add partial start/end segments */
      const seq = [];
      let cur = bestNode;
      while (prev.get(cur)){
        const pv = prev.get(cur);
        seq.push({u: pv[0], v: cur, e: g.edges.get(pv[1])});
        cur = pv[0];
      }
      seq.reverse();
      path.push([s.lat, s.lon]);
      let curNode = cur;
      /* start edge partial: from snap point to start edge endpoint (curNode) */
      if (se.id === t.e.id && seq.length === 0) { /* handled direct */ }
      /* Add start point -> start node; if start node is not first sequence's u, still add it */
      path.push(nodeLatLon(g, curNode));
      for (let i = 0; i < seq.length; i++){
        const q = seq[i];
        const arr = edgeCoords(g, q.e, q.u, q.v);
        for (let k = 1; k < arr.length; k++){
          const ll = arr[k], last = path[path.length - 1];
          if (Math.abs(last[0] - ll[0]) > 1e-9 || Math.abs(last[1] - ll[1]) > 1e-9) path.push(ll);
        }
        if (q.e.name) via.push(q.e.name);
        curNode = q.v;
      }
      /* final node -> target point */
      const last = path[path.length - 1];
      if (Math.abs(last[0] - t.lat) > 1e-9 || Math.abs(last[1] - t.lon) > 1e-9) path.push([t.lat, t.lon]);
    }
    /* dedupe consecutive */
    const clean = [];
    for (let i = 0; i < path.length; i++){
      const p = path[i], q = clean[clean.length - 1];
      if (!q || Math.abs(q[0] - p[0]) > 1e-9 || Math.abs(q[1] - p[1]) > 1e-9) clean.push(p);
    }
    return {
      dist: Math.round(bestEnd), min: Math.max(1, Math.round(bestEnd / 75)),
      appMin: Math.max(1, Math.round(bestEnd * 1.25 / 75)),
      path: clean, via: via.filter(function(x, i, a){ return x && a.indexOf(x) === i; }).slice(0, 5),
      snap: {start: {dist: Math.round(s.d), edge: s.e.id, name: s.e.name}, end: {dist: Math.round(t.d), edge: t.e.id, name: t.e.name}}
    };
  }


  /* ================= 全港完整 PEDG v1 二進位圖 =================
     建構：scripts/build_ped_graph_binary.py。座標為度*1e6；邊長為官方 3D 折線長（米）。
     所有陣列都是零拷貝 TypedArray 視圖，載入後只讀。 */
  let fullGraphPromise = null;
  function parseFull(buf){
    if (!buf || buf.byteLength === undefined) throw new Error('ped graph buffer');
    if (buf.byteLength < 40) throw new Error('ped graph short');
    const dv = new DataView(buf);
    const magic = String.fromCharCode(dv.getUint8(0), dv.getUint8(1), dv.getUint8(2), dv.getUint8(3));
    if (magic !== 'PEDG') throw new Error('ped graph magic');
    const ver = dv.getUint32(4, true);
    if (ver !== 1) throw new Error('ped graph version ' + ver);
    const nN = dv.getUint32(8, true), nE = dv.getUint32(12, true), nA = dv.getUint32(16, true),
      nG = dv.getUint32(20, true), nNames = dv.getUint32(24, true), namesBytes = dv.getUint32(28, true),
      total = dv.getUint32(32, true);
    if (total !== buf.byteLength) throw new Error('ped graph size ' + buf.byteLength + ' != ' + total);
    let o = 40;
    function take(Ctor, count){
      const bytes = count * Ctor.BYTES_PER_ELEMENT;
      if (o + bytes > buf.byteLength) throw new Error('ped graph truncated');
      const view = new Ctor(buf, o, count);
      o += bytes; o = (o + 3) & ~3;
      return view;
    }
    const nodeLat = take(Int32Array, nN), nodeLon = take(Int32Array, nN), nodeZ = take(Int16Array, nN);
    const edgeA = take(Uint32Array, nE), edgeB = take(Uint32Array, nE), edgeLen = take(Float32Array, nE),
      edgeFlags = take(Uint8Array, nE), edgeName = take(Int32Array, nE),
      edgeGeomOff = take(Uint32Array, nE), edgeGeomCnt = take(Uint16Array, nE);
    const geomLat = take(Int32Array, nG), geomLon = take(Int32Array, nG);
    const namesOff = take(Uint32Array, nNames + 1);
    const namesBlob = take(Uint8Array, namesBytes);
    const adjOff = take(Uint32Array, nN + 1), adjTo = take(Uint32Array, nA),
      adjEdge = take(Uint32Array, nA), adjW = take(Float32Array, nA);
    const names = new Array(nNames);
    let td = null; try{ td = new TextDecoder('utf-8'); }catch(e){}
    if (td){
      for (let i = 0; i < nNames; i++) names[i] = td.decode(namesBlob.subarray(namesOff[i], namesOff[i + 1]));
    } else {
      for (let i = 0; i < nNames; i++){
        const a = namesOff[i], b = namesOff[i + 1]; let s = '';
        for (let k = a; k < b; k++) s += String.fromCharCode(namesBlob[k]);
        try{ names[i] = decodeURIComponent(escape(s)); }catch(e){ names[i] = s; }
      }
    }
    return { full: true, nN: nN, nE: nE, nA: nA, nG: nG, nNames: nNames,
      nodeLat: nodeLat, nodeLon: nodeLon, nodeZ: nodeZ,
      edgeA: edgeA, edgeB: edgeB, edgeLen: edgeLen, edgeFlags: edgeFlags, edgeName: edgeName,
      edgeGeomOff: edgeGeomOff, edgeGeomCnt: edgeGeomCnt, geomLat: geomLat, geomLon: geomLon,
      names: names, adjOff: adjOff, adjTo: adjTo, adjEdge: adjEdge, adjW: adjW };
  }
  function loadFull(src){
    if (src && typeof src !== 'string'){
      if (typeof ArrayBuffer !== 'undefined' && src instanceof ArrayBuffer) return Promise.resolve(parseFull(src));
      if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView(src)) return Promise.resolve(parseFull(src.buffer.slice(src.byteOffset, src.byteOffset + src.byteLength)));
      return Promise.reject(new Error('ped graph source'));
    }
    if (fullGraphPromise) return fullGraphPromise;
    let url = src || 'ped-graph.bin';
    if (!/^(?:[a-z][a-z0-9+.-]*:|\/)/i.test(url)){
      try{ url = new URL(url, (typeof document !== 'undefined' && document.baseURI) ? document.baseURI : 'http://localhost/').href; }catch(e){}
    }
    fullGraphPromise = fetch(url, {cache: 'force-cache'}).then(function(r){
      if (!r || !r.ok) throw new Error('ped graph ' + (r ? r.status : 'fail'));
      return r.arrayBuffer();
    }).then(parseFull).catch(function(err){ fullGraphPromise = null; throw err; });
    return fullGraphPromise;
  }
  function fullSnap(g, lat, lon, opts){
    opts = opts || {};
    const allowPaid = !!opts.allowPaid;
    const px = lon * KX, py = lat * KY;
    let bestD = Infinity, bestE = -1, bestFrac = 0, bestLat = lat, bestLon = lon;
    const nE = g.nE, flags = g.edgeFlags, A = g.edgeA, B = g.edgeB;
    const nLat = g.nodeLat, nLon = g.nodeLon, gLat = g.geomLat, gLon = g.geomLon;
    const gOff = g.edgeGeomOff, gCnt = g.edgeGeomCnt;
    for (let i = 0; i < nE; i++){
      const fl = flags[i];
      if (fl & 4) continue;
      if (!allowPaid && (fl & 8)) continue;
      const ai = A[i], bi = B[i];
      let x0 = (nLon[ai] / 1e6) * KX, y0 = (nLat[ai] / 1e6) * KY;
      const bx = (nLon[bi] / 1e6) * KX, by = (nLat[bi] / 1e6) * KY;
      let la0 = nLat[ai], lo0 = nLon[ai];
      const cnt = gCnt[i];
      if (!cnt){
        const dx = bx - x0, dy = by - y0, d2 = dx * dx + dy * dy;
        let t = 0;
        if (d2 > 1e-9) t = Math.max(0, Math.min(1, ((px - x0) * dx + (py - y0) * dy) / d2));
        const qx = x0 + t * dx, qy = y0 + t * dy;
        const dd = (px - qx) * (px - qx) + (py - qy) * (py - qy);
        if (dd < bestD){
          bestD = dd; bestE = i; bestFrac = t;
          bestLat = (nLat[ai] + (nLat[bi] - nLat[ai]) * t) / 1e6;
          bestLon = (nLon[ai] + (nLon[bi] - nLon[ai]) * t) / 1e6;
        }
        continue;
      }
      const off = gOff[i];
      let total = 0, sD = Infinity, sCum = 0, sT = 0, sSeg = 0, sLat = 0, sLon = 0;
      for (let k = 0; k <= cnt; k++){
        let nx, ny, nla, nlo;
        if (k < cnt){ nla = gLat[off + k]; nlo = gLon[off + k]; nx = (nlo / 1e6) * KX; ny = (nla / 1e6) * KY; }
        else { nla = nLat[bi]; nlo = nLon[bi]; nx = bx; ny = by; }
        const dx = nx - x0, dy = ny - y0, d2 = dx * dx + dy * dy;
        let t = 0;
        if (d2 > 1e-9) t = Math.max(0, Math.min(1, ((px - x0) * dx + (py - y0) * dy) / d2));
        const qx = x0 + t * dx, qy = y0 + t * dy;
        const dd = (px - qx) * (px - qx) + (py - qy) * (py - qy);
        const seg = Math.sqrt(d2);
        if (dd < sD){
          sD = dd; sCum = total; sT = t; sSeg = seg;
          sLat = la0 + (nla - la0) * t; sLon = lo0 + (nlo - lo0) * t;
        }
        total += seg; x0 = nx; y0 = ny; la0 = nla; lo0 = nlo;
      }
      if (sD < bestD){
        bestD = sD; bestE = i;
        bestFrac = total > 1e-9 ? Math.max(0, Math.min(1, (sCum + sT * sSeg) / total)) : 0;
        bestLat = sLat / 1e6; bestLon = sLon / 1e6;
      }
    }
    if (bestE < 0) return null;
    return {d: Math.sqrt(bestD), ei: bestE, frac: bestFrac, lat: bestLat, lon: bestLon};
  }
  /* 多候選吸附：全港官方路網上，回傳最多 K 條距離合理（最近者 + snapRange，
     且不超過 maxSnap）的官方路段。舊版只吸最近一條，會出現「最近邊要繞一大圈，
     但第二近的合法街道其實更短」的假繞路；路由改為在候選邊上取總成本最小。 */
  function fullSnapCandidates(g, lat, lon, opts){
    opts = opts || {};
    const allowPaid = !!opts.allowPaid;
    const K = Math.max(1, Math.min(16, +(opts.maxCandidates || 8)));
    const maxSnap = (opts.maxSnap !== undefined) ? +opts.maxSnap : 160;
    const snapRange = (opts.snapRange !== undefined) ? +opts.snapRange : 80;
    const px = lon * KX, py = lat * KY;
    const best = [];
    function offer(d2, ei, frac, la, lo){
      if (best.length >= K && d2 >= best[best.length - 1].d2) return;
      const rec = {d2: d2, ei: ei, frac: frac, lat: la, lon: lo};
      let at = best.length;
      while (at > 0 && best[at - 1].d2 > d2) at--;
      best.splice(at, 0, rec);
      if (best.length > K) best.pop();
    }
    const nE = g.nE, flags = g.edgeFlags, A = g.edgeA, B = g.edgeB;
    const nLat = g.nodeLat, nLon = g.nodeLon, gLat = g.geomLat, gLon = g.geomLon;
    const gOff = g.edgeGeomOff, gCnt = g.edgeGeomCnt;
    for (let i = 0; i < nE; i++){
      const fl = flags[i];
      if (fl & 4) continue;
      if (!allowPaid && (fl & 8)) continue;
      const ai = A[i], bi = B[i];
      let x0 = (nLon[ai] / 1e6) * KX, y0 = (nLat[ai] / 1e6) * KY;
      const bx = (nLon[bi] / 1e6) * KX, by = (nLat[bi] / 1e6) * KY;
      let la0 = nLat[ai], lo0 = nLon[ai];
      const cnt = gCnt[i];
      if (!cnt){
        const dx = bx - x0, dy = by - y0, d2 = dx * dx + dy * dy;
        let t = 0;
        if (d2 > 1e-9) t = Math.max(0, Math.min(1, ((px - x0) * dx + (py - y0) * dy) / d2));
        const qx = x0 + t * dx, qy = y0 + t * dy;
        const dd = (px - qx) * (px - qx) + (py - qy) * (py - qy);
        offer(dd, i, t,
          (nLat[ai] + (nLat[bi] - nLat[ai]) * t) / 1e6,
          (nLon[ai] + (nLon[bi] - nLon[ai]) * t) / 1e6);
        continue;
      }
      const off = gOff[i];
      let total = 0, sD = Infinity, sCum = 0, sT = 0, sSeg = 0, sLat = 0, sLon = 0;
      for (let k = 0; k <= cnt; k++){
        let nx, ny, nla, nlo;
        if (k < cnt){ nla = gLat[off + k]; nlo = gLon[off + k]; nx = (nlo / 1e6) * KX; ny = (nla / 1e6) * KY; }
        else { nla = nLat[bi]; nlo = nLon[bi]; nx = bx; ny = by; }
        const dx = nx - x0, dy = ny - y0, d2 = dx * dx + dy * dy;
        let t = 0;
        if (d2 > 1e-9) t = Math.max(0, Math.min(1, ((px - x0) * dx + (py - y0) * dy) / d2));
        const qx = x0 + t * dx, qy = y0 + t * dy;
        const dd = (px - qx) * (px - qx) + (py - qy) * (py - qy);
        const seg = Math.sqrt(d2);
        if (dd < sD){
          sD = dd; sCum = total; sT = t; sSeg = seg;
          sLat = la0 + (nla - la0) * t; sLon = lo0 + (nlo - lo0) * t;
        }
        total += seg; x0 = nx; y0 = ny; la0 = nla; lo0 = nlo;
      }
      const frac = total > 1e-9 ? Math.max(0, Math.min(1, (sCum + sT * sSeg) / total)) : 0;
      offer(sD, i, frac, sLat / 1e6, sLon / 1e6);
    }
    if (!best.length) return [];
    const minD = Math.sqrt(best[0].d2);
    if (minD > maxSnap + 1e-9) return [];
    const limit = Math.min(maxSnap, minD + snapRange);
    const out = [];
    for (let i = 0; i < best.length; i++){
      const d = Math.sqrt(best[i].d2);
      if (d <= limit + 1e-6) out.push({d: d, ei: best[i].ei, frac: best[i].frac, lat: best[i].lat, lon: best[i].lon});
    }
    return out;
  }
  function fullEdgePoints(g, ei){
    const ai = g.edgeA[ei], bi = g.edgeB[ei], off = g.edgeGeomOff[ei], cnt = g.edgeGeomCnt[ei];
    const pts = [[g.nodeLat[ai] / 1e6, g.nodeLon[ai] / 1e6]];
    for (let k = 0; k < cnt; k++) pts.push([g.geomLat[off + k] / 1e6, g.geomLon[off + k] / 1e6]);
    pts.push([g.nodeLat[bi] / 1e6, g.nodeLon[bi] / 1e6]);
    return pts;
  }
  function edgeCum(pts){
    const cum = [0];
    for (let i = 1; i < pts.length; i++){
      const dx = (pts[i][1] - pts[i - 1][1]) * KX, dy = (pts[i][0] - pts[i - 1][0]) * KY;
      cum.push(cum[i - 1] + Math.sqrt(dx * dx + dy * dy));
    }
    return cum;
  }
  function edgePointAtFrac(pts, cum, frac){
    const total = cum[cum.length - 1];
    if (total <= 1e-9 || frac <= 0) return pts[0].slice();
    if (frac >= 1) return pts[pts.length - 1].slice();
    const target = frac * total;
    for (let i = 1; i < pts.length; i++){
      if (cum[i] >= target - 1e-9){
        const seg = cum[i] - cum[i - 1];
        const t = seg > 1e-9 ? (target - cum[i - 1]) / seg : 0;
        return [pts[i - 1][0] + (pts[i][0] - pts[i - 1][0]) * t, pts[i - 1][1] + (pts[i][1] - pts[i - 1][1]) * t];
      }
    }
    return pts[pts.length - 1].slice();
  }
  function pushLL(out, lat, lon){
    const last = out[out.length - 1];
    if (!last || Math.abs(last[0] - lat) > 1e-9 || Math.abs(last[1] - lon) > 1e-9) out.push([lat, lon]);
  }
  function appendFullEdge(out, g, ei, forward){
    const pts = fullEdgePoints(g, ei);
    if (forward){ for (let i = 0; i < pts.length; i++) pushLL(out, pts[i][0], pts[i][1]); }
    else { for (let i = pts.length - 1; i >= 0; i--) pushLL(out, pts[i][0], pts[i][1]); }
  }
  function appendEdgeSeg(out, g, ei, f0, f1){
    const pts = fullEdgePoints(g, ei), cum = edgeCum(pts), total = cum[cum.length - 1];
    if (total <= 1e-9 || Math.abs(f1 - f0) <= 1e-12){
      const p = edgePointAtFrac(pts, cum, f1); pushLL(out, p[0], p[1]); return;
    }
    const p0 = edgePointAtFrac(pts, cum, f0), p1 = edgePointAtFrac(pts, cum, f1);
    pushLL(out, p0[0], p0[1]);
    const lo = Math.min(f0, f1), hi = Math.max(f0, f1);
    if (f0 < f1){
      for (let i = 1; i < pts.length - 1; i++){
        const fr = cum[i] / total;
        if (fr > lo + 1e-12 && fr < hi - 1e-12) pushLL(out, pts[i][0], pts[i][1]);
      }
    } else {
      for (let i = pts.length - 2; i >= 1; i--){
        const fr = cum[i] / total;
        if (fr < hi - 1e-12 && fr > lo + 1e-12) pushLL(out, pts[i][0], pts[i][1]);
      }
    }
    pushLL(out, p1[0], p1[1]);
  }
  /* 最短路：起終點各取多條官方路段候選（最多 8 條，接駁上限 160m），
     以「起點接駁 + 官方路網最短路 + 終點接駁」總成本最小為準。
     這樣目的地/起點在建築內或馬路對面時，不會被單一「最近邊」綁死而繞遠路。 */
  function routeFull(g, from, to, opts){
    opts = opts || {};
    const sList = opts.snappedFromList || (opts.snappedFrom ? [opts.snappedFrom] : fullSnapCandidates(g, +from.lat, +from.lon, opts));
    const tList = opts.snappedToList || (opts.snappedTo ? [opts.snappedTo] : fullSnapCandidates(g, +to.lat, +to.lon, opts));
    if (!sList || !sList.length || !tList || !tList.length) return null;
    const A = g.edgeA, B = g.edgeB, n = g.nN;
    const dist = new Float64Array(n); dist.fill(Infinity);
    const prev = new Int32Array(n); prev.fill(-1);
    const startCand = new Int16Array(n); startCand.fill(-1);
    const heapD = [], heapN = [];
    let popD = 0, popN = 0;
    function hpush(d, node){
      let i = heapD.length; heapD.push(d); heapN.push(node);
      while (i > 0){
        const p = (i - 1) >> 1;
        if (heapD[p] <= d) break;
        heapD[i] = heapD[p]; heapN[i] = heapN[p]; i = p;
      }
      heapD[i] = d; heapN[i] = node;
    }
    function hpop(){
      const outD = heapD[0], outN = heapN[0];
      const lastD = heapD.pop(), lastN = heapN.pop();
      if (heapD.length){
        let i = 0; const len = heapD.length;
        for (;;){
          let l = i * 2 + 1; if (l >= len) break;
          let r = l + 1, m = l;
          if (r < len && heapD[r] < heapD[l]) m = r;
          if (heapD[m] >= lastD) break;
          heapD[i] = heapD[m]; heapN[i] = heapN[m]; i = m;
        }
        heapD[i] = lastD; heapN[i] = lastN;
      }
      popD = outD; popN = outN;
    }
    function setStart(node, w, ci){
      if (w < dist[node]){ dist[node] = w; prev[node] = -1; startCand[node] = ci; hpush(w, node); }
    }
    for (let si = 0; si < sList.length; si++){
      const s = sList[si], se = s.ei, lS = g.edgeLen[se], dirS = g.edgeFlags[se] & 3;
      if (dirS === 0 || dirS === 2) setStart(A[se], s.d + s.frac * lS, si);
      if (dirS === 0 || dirS === 1) setStart(B[se], s.d + (1 - s.frac) * lS, si);
    }
    const endNodes = [], endW = [], endT = [];
    for (let ti = 0; ti < tList.length; ti++){
      const t = tList[ti], te = t.ei, lT = g.edgeLen[te], dirT = g.edgeFlags[te] & 3;
      if (dirT === 0 || dirT === 1){ endNodes.push(A[te]); endW.push(t.frac * lT + t.d); endT.push(ti); }
      if (dirT === 0 || dirT === 2){ endNodes.push(B[te]); endW.push((1 - t.frac) * lT + t.d); endT.push(ti); }
    }
    /* 同一條邊上的起終點候選（唔經圖）：逐對候選計算，方向跟官方 one-way */
    let bestEnd = Infinity, bestNode = -1, bestT = -1, bestS = -1;
    for (let si = 0; si < sList.length; si++){
      const s = sList[si], se = s.ei, lS = g.edgeLen[se], dirS = g.edgeFlags[se] & 3;
      for (let ti = 0; ti < tList.length; ti++){
        const t = tList[ti];
        if (t.ei !== se) continue;
        const dt = t.frac - s.frac;
        let direct = null;
        if (dt >= 0 && (dirS === 0 || dirS === 1)) direct = dt * lS;
        if (dt <= 0 && (dirS === 0 || dirS === 2)){
          const w = -dt * lS;
          if (direct === null || w < direct) direct = w;
        }
        if (direct !== null){
          const cand = s.d + direct + t.d;
          if (cand < bestEnd){ bestEnd = cand; bestNode = -1; bestS = si; bestT = ti; }
        }
      }
    }
    while (heapD.length){
      hpop();
      const d = popD, u = popN;
      if (d > dist[u]) continue;
      if (d >= bestEnd) break;
      for (let k = 0; k < endNodes.length; k++){
        if (endNodes[k] === u){
          const cand = d + endW[k];
          if (cand < bestEnd){ bestEnd = cand; bestNode = u; bestT = endT[k]; }
        }
      }
      const off0 = g.adjOff[u], off1 = g.adjOff[u + 1];
      for (let k = off0; k < off1; k++){
        const v = g.adjTo[k], nd = d + g.adjW[k];
        if (nd < dist[v]){ dist[v] = nd; prev[v] = g.adjEdge[k]; hpush(nd, v); }
      }
    }
    if (bestNode < 0 && bestS < 0) return null;
    const path = [], via = [], chain = [];
    function addName(ei){
      const ni = g.edgeName[ei];
      const nm = ni >= 0 ? g.names[ni] : '';
      if (nm && via.indexOf(nm) < 0) via.push(nm);
    }
    let s, t, se, te;
    if (bestNode < 0){
      s = sList[bestS]; t = tList[bestT]; se = s.ei; te = t.ei;
      appendEdgeSeg(path, g, se, s.frac, t.frac);
      addName(se);
    } else {
      let cur = bestNode, guard = 0;
      while (prev[cur] !== -1 && guard++ < n + 5){
        const ei = prev[cur], a = A[ei], b = B[ei];
        const pr = (b === cur) ? a : b;
        chain.push({u: pr, v: cur, ei: ei});
        cur = pr;
      }
      const si = startCand[cur];
      if (si < 0) return null;
      s = sList[si]; t = tList[bestT]; se = s.ei; te = t.ei;
      chain.reverse();
      const startNode = cur;
      const startF = (startNode === A[se]) ? 0 : ((startNode === B[se]) ? 1 : s.frac);
      appendEdgeSeg(path, g, se, s.frac, startF);
      addName(se);
      for (let i = 0; i < chain.length; i++){
        const q = chain[i];
        appendFullEdge(path, g, q.ei, q.u === A[q.ei]);
        addName(q.ei);
      }
      const endF = (bestNode === A[te]) ? 0 : ((bestNode === B[te]) ? 1 : t.frac);
      appendEdgeSeg(path, g, te, endF, t.frac);
      addName(te);
    }
    const clean = [];
    for (let i = 0; i < path.length; i++){
      const p = path[i], q = clean[clean.length - 1];
      if (!q || Math.abs(q[0] - p[0]) > 1e-9 || Math.abs(q[1] - p[1]) > 1e-9) clean.push(p);
    }
    if (clean.length < 2) clean.push([t.lat, t.lon]);
    /* bestEnd 已含起終點接駁距離；對外 dist 維持「官方路網淨距離」，由 govFromResult 加回 snap */
    const net = Math.max(0, bestEnd - s.d - t.d);
    const nameOf = function(ei){ const ni = g.edgeName[ei]; return ni >= 0 ? g.names[ni] : ''; };
    return {
      dist: Math.round(net),
      min: Math.max(1, Math.round(net / 75)),
      appMin: Math.max(1, Math.round(net * 1.25 / 75)),
      path: clean,
      via: via.slice(0, 5),
      snap: {
        start: {dist: Math.round(s.d), edge: se, name: nameOf(se)},
        end: {dist: Math.round(t.d), edge: te, name: nameOf(te)}
      }
    };
  }

  const PedRouter = {
    TILE_DEG: TILE_DEG, tileIdFor: tileIdFor, tileBBox: tileBBox, tileIdsForBBox: tileIdsForBBox,
    /* 全港完整官方圖（PEDG v1） */
    loadFull: loadFull, parseFull: parseFull, routeFull: routeFull, snapFull: fullSnap, snapFullAll: fullSnapCandidates,
    /* 舊版圖塊 API，保留兼容 */
    loadTile: loadTile, buildGraph: buildGraph, route: route, snap: snap, _cache: tileCache
  };
  root.PedRouter = PedRouter;
  if (typeof module !== 'undefined' && module.exports) module.exports = PedRouter;
})(typeof window !== 'undefined' ? window : globalThis);