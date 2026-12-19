/* 下一班 · 地政總署 3D 行人道路網 — 精簡客戶端路由核心
 * 圖塊格式見 scripts/build_ped_tiles.py
 * 用法：
 *   const tiles = await Promise.all([PedRouter.loadTile('22.360_114.130')]);
 *   const g = PedRouter.buildGraph(tiles);
 *   const r = PedRouter.route(g, {lat:22.3655, lon:114.136}, {lat:22.36736, lon:114.134946});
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

  const PedRouter = {
    TILE_DEG: TILE_DEG, tileIdFor: tileIdFor, tileBBox: tileBBox, tileIdsForBBox: tileIdsForBBox,
    loadTile: loadTile, buildGraph: buildGraph, route: route, snap: snap, _cache: tileCache
  };
  root.PedRouter = PedRouter;
  if (typeof module !== 'undefined' && module.exports) module.exports = PedRouter;
})(typeof window !== 'undefined' ? window : globalThis);