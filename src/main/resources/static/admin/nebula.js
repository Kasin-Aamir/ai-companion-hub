/* ============================================================
 * 幽幽后台 - 记忆星云渲染器（2026-11-17）
 * 纯 Canvas 2D：深空星尘 / 星云云团 / 3D 旋转视差 / 发光节点与连线
 * 不依赖 ECharts；由 pages-data.js 的 memory 页驱动数据与点击。
 * ============================================================ */
(function () {
    'use strict';

    const TAU = Math.PI * 2;

    function hash(str) {
        let h = 2166136261;
        const s = String(str);
        for (let i = 0; i < s.length; i++) {
            h ^= s.charCodeAt(i);
            h = Math.imul(h, 16777619);
        }
        return (h >>> 0) / 4294967295;
    }

    function clamp(v, a, b) { return Math.max(a, Math.min(b, v)); }

    function withAlpha(color, a) {
        const c = String(color || '').trim();
        if (c.startsWith('#')) {
            let hex = c.slice(1);
            if (hex.length === 3) hex = hex.split('').map(x => x + x).join('');
            if (hex.length === 6) {
                const n = parseInt(hex, 16);
                return 'rgba(' + ((n >> 16) & 255) + ',' + ((n >> 8) & 255) + ',' + (n & 255) + ',' + a + ')';
            }
        }
        if (c.startsWith('rgb(')) return c.replace('rgb(', 'rgba(').replace(')', ',' + a + ')');
        if (c.startsWith('rgba(')) return c.replace(/rgba\(([^)]+),[^,]+\)/, 'rgba($1,' + a + ')');
        return 'rgba(180,200,255,' + a + ')';
    }

    function esc(s) {
        return String(s == null ? '' : s)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;');
    }

    class YYNebula {
        constructor(canvas, tipEl) {
            this.canvas = canvas;
            this.ctx = canvas.getContext('2d');
            this.tip = tipEl || null;
            this.nodes = [];
            this.links = [];
            this.byId = new Map();
            this.zoom = 1;
            this.yaw = 0.3;
            this.pitch = -0.08;
            this.pointer = { x: 0, y: 0, inside: false };
            this.smooth = { x: 0, y: 0 };
            this.drag = null;
            this.hover = null;
            this.search = '';
            this.time = 0;
            this.running = true;
            this.onNodeClick = null;
            this.glowCache = new Map();
            this.stars = [];
            this.clouds = [];
            this.colors = {
                pink: '#f5c2e7', blue: '#89b4fa', green: '#a6e3a1',
                gold: '#f9e2af', purple: '#cba6f7', text: 'rgba(235,240,255,0.92)'
            };
            this._bind();
            this.resize();
            this._draw(performance.now());
            if (window.ResizeObserver) {
                this._ro = new ResizeObserver(() => this.resize());
                this._ro.observe(this.canvas);
            }
            this._loop = this._loop.bind(this);
            requestAnimationFrame(this._loop);
        }

        setData(nodes, links) {
            this.nodes = (nodes || []).map(n => Object.assign({}, n, { _seed: hash(n.id) }));
            this.byId = new Map(this.nodes.map(n => [n.id, n]));
            this.links = (links || []).filter(l => this.byId.has(l.source) && this.byId.has(l.target));
            this._layout();
            this.setSearch(this.search);
            // 同步先画一帧：浏览器后台/未聚焦时 rAF 会暂停，不能只靠动画循环出画面
            this._draw(performance.now());
        }

        _layout() {
            const root = this.byId.get('root');
            const types = this.nodes.filter(n => n.kind === 'type');
            if (root) {
                root.x = 0; root.y = 0; root.z = 0;
            }
            // 四臂星云：每个记忆类型占一条旋臂，节点沿臂螺旋展开，避免随机散点
            const arms = Math.max(1, types.length);
            const armOf = new Map();
            types.forEach((t, i) => {
                const a0 = -Math.PI / 2 + (i / arms) * TAU;
                t._arm = a0;
                t.x = Math.cos(a0) * 46;
                t.y = Math.sin(a0) * 46 * 0.62;
                t.z = 0;
                armOf.set(t.id, a0);
            });
            // 正面旋涡：x/y 展开，z 只做轻微景深（原来 z 当主轴会变成一条横带）
            const groups = new Map();
            for (const n of this.nodes) {
                if (n.kind !== 'memory') continue;
                const key = 'type:' + (n.memType || 'event');
                if (!groups.has(key)) groups.set(key, []);
                groups.get(key).push(n);
            }
            for (const [hubId, list] of groups) {
                const a0 = armOf.has(hubId) ? armOf.get(hubId) : 0;
                list.sort((a, b) => (a.archived ? 1 : 0) - (b.archived ? 1 : 0));
                const count = Math.max(1, list.length);
                list.forEach((n, idx) => {
                    const t = (idx + 1) / (count + 1);
                    const radius = 58 + t * 262 + (hash(n.id + ':r') - 0.5) * 26;
                    const angle = a0 + radius * 0.011 + (hash(n.id + ':a') - 0.5) * 0.16;
                    n.x = Math.cos(angle) * radius;
                    n.y = Math.sin(angle) * radius * 0.62;
                    n.z = (hash(n.id + ':z') - 0.5) * (n.archived ? 26 : 48);
                });
            }
        }

        setSearch(kw) {
            this.search = String(kw || '').trim().toLowerCase();
            for (const n of this.nodes) {
                if (!this.search || n.kind === 'root' || n.kind === 'type') {
                    n._dim = false;
                    continue;
                }
                const row = n.row || {};
                const hay = (n.label + ' ' + (row.content || '') + ' ' + (row.tags || '')).toLowerCase();
                n._dim = !hay.includes(this.search);
            }
        }

        setTheme() {
            // 星云固定深空背景；这里只让标签保持可读，不需要跟随主题换底色
            this.glowCache.clear();
        }

        resize() {
            const dpr = Math.min(2, window.devicePixelRatio || 1);
            const w = Math.max(320, this.canvas.clientWidth || 800);
            const h = Math.max(320, this.canvas.clientHeight || 600);
            this.w = w; this.h = h; this.dpr = dpr;
            this.canvas.width = Math.round(w * dpr);
            this.canvas.height = Math.round(h * dpr);
            this._buildStars();
            this._buildClouds();
            if (this.ctx && this.nodes) this._draw(performance.now());
        }

        destroy() {
            this.running = false;
            if (this._raf) cancelAnimationFrame(this._raf);
            if (this._ro) { this._ro.disconnect(); this._ro = null; }
            this._unbind();
            if (this.tip) this.tip.style.display = 'none';
        }

        _buildStars() {
            let seed = 20261117;
            const rnd = () => {
                seed = (seed * 1664525 + 1013904223) >>> 0;
                return seed / 4294967296;
            };
            this.stars = [];
            for (let i = 0; i < 260; i++) {
                this.stars.push({
                    x: rnd(), y: rnd(),
                    r: 0.35 + rnd() * 1.15,
                    p: rnd() * TAU,
                    c: rnd() > 0.82 ? this.colors.pink : (rnd() > 0.5 ? this.colors.blue : '#ffffff')
                });
            }
        }

        _buildClouds() {
            this.clouds = [
                { x: 0.24, y: 0.30, r: 0.46, c: this.colors.purple, a: 0.20, s: 0.7 },
                { x: 0.72, y: 0.38, r: 0.52, c: this.colors.blue, a: 0.16, s: 1.1 },
                { x: 0.56, y: 0.72, r: 0.44, c: this.colors.pink, a: 0.15, s: 0.9 },
                { x: 0.38, y: 0.62, r: 0.34, c: this.colors.green, a: 0.10, s: 1.3 }
            ];
        }

        _bind() {
            this._onMove = e => this._pointerMove(e);
            this._onDown = e => this._pointerDown(e);
            this._onUp = e => this._pointerUp(e);
            this._onLeave = () => { this.pointer.inside = false; this._hideTip(); };
            this._onWheel = e => this._wheel(e);
            this._onResize = () => this.resize();
            this.canvas.addEventListener('pointermove', this._onMove);
            this.canvas.addEventListener('pointerdown', this._onDown);
            this.canvas.addEventListener('pointerup', this._onUp);
            this.canvas.addEventListener('pointercancel', this._onUp);
            this.canvas.addEventListener('pointerleave', this._onLeave);
            this.canvas.addEventListener('wheel', this._onWheel, { passive: false });
            window.addEventListener('resize', this._onResize);
        }

        _unbind() {
            this.canvas.removeEventListener('pointermove', this._onMove);
            this.canvas.removeEventListener('pointerdown', this._onDown);
            this.canvas.removeEventListener('pointerup', this._onUp);
            this.canvas.removeEventListener('pointercancel', this._onUp);
            this.canvas.removeEventListener('pointerleave', this._onLeave);
            this.canvas.removeEventListener('wheel', this._onWheel);
            window.removeEventListener('resize', this._onResize);
        }

        _pointerMove(e) {
            const r = this.canvas.getBoundingClientRect();
            const x = e.clientX - r.left;
            const y = e.clientY - r.top;
            this.pointer.x = (x / r.width) * 2 - 1;
            this.pointer.y = (y / r.height) * 2 - 1;
            this.pointer.inside = true;
            if (this.drag) {
                const dx = e.clientX - this.drag.x;
                const dy = e.clientY - this.drag.y;
                this.yaw += dx * 0.004;
                this.pitch = clamp(this.pitch + dy * 0.003, -1.1, 1.1);
                this.drag.moved += Math.abs(dx) + Math.abs(dy);
                this.drag.x = e.clientX;
                this.drag.y = e.clientY;
                this._hideTip();
                return;
            }
            this._hitTest(x, y);
        }

        _pointerDown(e) {
            this.canvas.setPointerCapture && this.canvas.setPointerCapture(e.pointerId);
            this.drag = { x: e.clientX, y: e.clientY, moved: 0 };
            this.canvas.style.cursor = 'grabbing';
        }

        _pointerUp(e) {
            const drag = this.drag;
            this.drag = null;
            this.canvas.style.cursor = 'grab';
            if (!drag) return;
            if (drag.moved < 6 && this.hover && this.hover.kind === 'memory' && this.onNodeClick) {
                this.onNodeClick(this.hover.row);
            }
        }

        _wheel(e) {
            e.preventDefault();
            const factor = Math.exp(-e.deltaY * 0.0012);
            this.zoom = clamp(this.zoom * factor, 0.45, 3.2);
        }

        _hitTest(x, y) {
            let best = null;
            let bestD = 1e9;
            for (const n of this.nodes) {
                if (n._sx == null) continue;
                const r = Math.max(5, (n._sr || 3) + 7);
                const d = Math.hypot(x - n._sx, y - n._sy);
                if (d < r && d < bestD) { best = n; bestD = d; }
            }
            this.hover = best;
            this.canvas.style.cursor = best ? 'pointer' : 'grab';
            if (best) this._showTip(best, x, y);
            else this._hideTip();
        }

        _showTip(node, x, y) {
            if (!this.tip) return;
            const row = node.row || {};
            let html = '<div class="nt-title">' + esc(node.label) + '</div>';
            if (node.kind === 'memory') {
                html += '<div class="nt-meta">' + esc(row.memType || 'event') + ' · 权重 ' + (row.weight == null ? '-' : esc(row.weight))
                    + ' · 重要度 ' + (row.importance == null ? '-' : esc(row.importance))
                    + ' · 闲置 ' + (row.__idle == null ? '-' : esc(row.__idle)) + ' 天'
                    + (row.archived === 1 ? ' · 已归档' : '') + '</div>'
                    + '<div class="nt-body">' + esc(row.content || '') + '</div>';
            }
            this.tip.innerHTML = html;
            this.tip.style.display = 'block';
            const w = this.tip.offsetWidth || 260;
            const h = this.tip.offsetHeight || 80;
            const stage = this.canvas.getBoundingClientRect();
            let left = x + 18;
            let top = y + 16;
            if (left + w > stage.width - 12) left = x - w - 18;
            if (top + h > stage.height - 12) top = y - h - 16;
            this.tip.style.left = Math.max(12, left) + 'px';
            this.tip.style.top = Math.max(12, top) + 'px';
        }

        _hideTip() {
            if (this.tip) this.tip.style.display = 'none';
        }

        _loop(now) {
            if (!this.running) return;
            this._raf = requestAnimationFrame(this._loop);
            this.time = now;
            if (!this.drag) this.yaw += 0.00035;
            this.smooth.x += (this.pointer.x - this.smooth.x) * 0.05;
            this.smooth.y += (this.pointer.y - this.smooth.y) * 0.05;
            this._draw(now);
            if (this.pointer.inside && !this.drag) {
                const r = this.canvas.getBoundingClientRect();
                this._hitTest(this.pointer.x * r.width / 2 + r.width / 2,
                    this.pointer.y * r.height / 2 + r.height / 2);
            }
        }

        _projectXYZ(x0, y0, z0) {
            const cy = Math.cos(this.yaw), sy = Math.sin(this.yaw);
            let x = x0 * cy - z0 * sy;
            let z = x0 * sy + z0 * cy;
            const cp = Math.cos(this.pitch), sp = Math.sin(this.pitch);
            let y = y0 * cp - z * sp;
            z = y0 * sp + z * cp;
            const persp = 820 / (820 + z * 0.85);
            const scale = persp * this.zoom;
            return {
                x: this.w / 2 + x * scale + this.smooth.x * 18,
                y: this.h / 2 + y * scale + this.smooth.y * 14,
                z: z,
                scale: scale,
                alpha: clamp(0.35 + (1 - clamp((z + 260) / 520, 0, 1)) * 0.65, 0.3, 1)
            };
        }

        _project(n) {
            return this._projectXYZ(n.x, n.y, n.z);
        }

        _draw(now) {
            const ctx = this.ctx;
            ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);
            ctx.clearRect(0, 0, this.w, this.h);
            this._drawBackground(ctx);
            this._drawClouds(ctx, now);
            this._drawStars(ctx, now);
            this._drawVignette(ctx);
            this._drawCoreRings(ctx);
            this._drawArms(ctx);
            for (const n of this.nodes) {
                const p = this._project(n);
                n._sx = p.x; n._sy = p.y; n._sz = p.z; n._scale = p.scale; n._alpha = p.alpha;
                n._sr = Math.max(1, (n.size || 6) * p.scale);
            }
            this._drawLinks(ctx);
            this._drawNodes(ctx);
            this._drawLabels(ctx);
        }

        _drawBackground(ctx) {
            const g = ctx.createRadialGradient(this.w * 0.5, this.h * 0.45, 0,
                this.w * 0.5, this.h * 0.45, Math.max(this.w, this.h) * 0.78);
            g.addColorStop(0, '#0c0c1a');
            g.addColorStop(0.55, '#070711');
            g.addColorStop(1, '#030309');
            ctx.fillStyle = g;
            ctx.fillRect(0, 0, this.w, this.h);
        }

        _drawClouds(ctx, now) {
            ctx.save();
            ctx.globalCompositeOperation = 'lighter';
            for (let i = 0; i < this.clouds.length; i++) {
                const c = this.clouds[i];
                const t = now * 0.00006 * c.s;
                const x = this.w * c.x + Math.sin(t + i) * this.w * 0.05;
                const y = this.h * c.y + Math.cos(t * 1.3 + i) * this.h * 0.04;
                const r = Math.max(this.w, this.h) * c.r;
                const g = ctx.createRadialGradient(x, y, 0, x, y, r);
                g.addColorStop(0, withAlpha(c.c, c.a));
                g.addColorStop(0.45, withAlpha(c.c, c.a * 0.45));
                g.addColorStop(1, withAlpha(c.c, 0));
                ctx.fillStyle = g;
                ctx.beginPath();
                ctx.arc(x, y, r, 0, TAU);
                ctx.fill();
            }
            ctx.restore();
        }

        _drawStars(ctx, now) {
            for (const s of this.stars) {
                const tw = 0.45 + 0.55 * (0.5 + 0.5 * Math.sin(now * 0.0012 + s.p));
                ctx.globalAlpha = tw * 0.8;
                ctx.fillStyle = s.c;
                ctx.beginPath();
                ctx.arc(s.x * this.w, s.y * this.h, s.r, 0, TAU);
                ctx.fill();
            }
            ctx.globalAlpha = 1;
        }

        _drawVignette(ctx) {
            const g = ctx.createRadialGradient(this.w / 2, this.h / 2, Math.min(this.w, this.h) * 0.22,
                this.w / 2, this.h / 2, Math.max(this.w, this.h) * 0.78);
            g.addColorStop(0, 'rgba(0,0,0,0)');
            g.addColorStop(1, 'rgba(0,0,0,0.52)');
            ctx.fillStyle = g;
            ctx.fillRect(0, 0, this.w, this.h);
        }

        _drawCoreRings(ctx) {
            const colors = [this.colors.pink, this.colors.blue, this.colors.purple];
            for (let k = 0; k < 3; k++) {
                const radius = 74 + k * 46;
                ctx.beginPath();
                for (let i = 0; i <= 90; i++) {
                    const a = (i / 90) * TAU;
                    const p = this._projectXYZ(Math.cos(a) * radius, Math.sin(a) * radius * 0.62, 0);
                    if (i === 0) ctx.moveTo(p.x, p.y); else ctx.lineTo(p.x, p.y);
                }
                ctx.closePath();
                ctx.strokeStyle = withAlpha(colors[k], 0.10);
                ctx.lineWidth = 1;
                ctx.stroke();
            }
        }

        _drawArms(ctx) {
            for (const hub of this.nodes) {
                if (hub.kind !== 'type' || hub._arm == null) continue;
                ctx.beginPath();
                for (let r = 26; r <= 336; r += 6) {
                    const a = hub._arm + r * 0.011;
                    const p = this._projectXYZ(Math.cos(a) * r, Math.sin(a) * r * 0.62, 0);
                    if (r === 26) ctx.moveTo(p.x, p.y); else ctx.lineTo(p.x, p.y);
                }
                ctx.strokeStyle = withAlpha(hub.color, 0.16);
                ctx.lineWidth = 1.5;
                ctx.stroke();
                // 沿旋臂撒一层星尘，让臂有“星云”质感而不是孤零零的线
                for (let r = 30; r <= 330; r += 5) {
                    const a = hub._arm + r * 0.011 + (hash(hub.id + r) - 0.5) * 0.12;
                    const rr = r + (hash(hub.id + 'r' + r) - 0.5) * 14;
                    const p = this._projectXYZ(Math.cos(a) * rr, Math.sin(a) * rr * 0.62, (hash(hub.id + 'z' + r) - 0.5) * 34);
                    ctx.globalAlpha = 0.10 + hash(hub.id + 'a' + r) * 0.22;
                    ctx.fillStyle = hub.color;
                    ctx.fillRect(p.x, p.y, 1.2, 1.2);
                }
            }
            ctx.globalAlpha = 1;
        }

        _drawLinks(ctx) {
            for (const l of this.links) {
                const a = this.byId.get(l.source), b = this.byId.get(l.target);
                if (!a || !b || a._sx == null || b._sx == null) continue;
                const dim = (a._dim ? 0.12 : 1) * (b._dim ? 0.12 : 1);
                const alpha = clamp(0.10 * (a._alpha + b._alpha) * dim, 0.02, 0.5);
                ctx.globalAlpha = alpha;
                ctx.strokeStyle = l.color || a.color || this.colors.blue;
                ctx.lineWidth = clamp(0.7 * ((a._scale + b._scale) / 2), 0.4, 2);
                const mx = (a._sx + b._sx) / 2;
                const my = (a._sy + b._sy) / 2;
                const dx = b._sx - a._sx, dy = b._sy - a._sy;
                const off = (hash(l.source + '>' + l.target) - 0.5) * 22;
                const cx = mx - dy * 0.12 + off;
                const cy = my + dx * 0.12 + off;
                ctx.beginPath();
                ctx.moveTo(a._sx, a._sy);
                ctx.quadraticCurveTo(cx, cy, b._sx, b._sy);
                ctx.stroke();
            }
            ctx.globalAlpha = 1;
        }

        _glow(color) {
            const key = color || '#89b4fa';
            if (this.glowCache.has(key)) return this.glowCache.get(key);
            const c = document.createElement('canvas');
            c.width = c.height = 64;
            const g = c.getContext('2d');
            const grad = g.createRadialGradient(32, 32, 0, 32, 32, 32);
            grad.addColorStop(0, withAlpha(key, 0.95));
            grad.addColorStop(0.32, withAlpha(key, 0.5));
            grad.addColorStop(1, withAlpha(key, 0));
            g.fillStyle = grad;
            g.fillRect(0, 0, 64, 64);
            this.glowCache.set(key, c);
            return c;
        }

        _drawNodes(ctx) {
            const list = this.nodes.slice().sort((a, b) => (b._sz || 0) - (a._sz || 0));
            for (const n of list) {
                if (n._sx == null) continue;
                const r = Math.max(1.4, n._sr || 3);
                const dim = n._dim ? 0.16 : 1;
                const alpha = (n._alpha || 1) * dim;
                const color = n.color || this.colors.blue;
                ctx.globalAlpha = 1;
                const glow = this._glow(color);
                const gr = r * (n.kind === 'root' ? 6.2 : (n.kind === 'type' ? 5.2 : 4.0));
                ctx.globalAlpha = clamp(0.38 * alpha, 0.03, 0.8);
                ctx.drawImage(glow, n._sx - gr, n._sy - gr, gr * 2, gr * 2);
                ctx.globalAlpha = clamp(alpha, 0.1, 1);
                ctx.fillStyle = color;
                ctx.beginPath();
                ctx.arc(n._sx, n._sy, r, 0, TAU);
                ctx.fill();
                ctx.globalAlpha = clamp(alpha * 0.7, 0.1, 1);
                ctx.fillStyle = 'rgba(255,255,255,0.9)';
                ctx.beginPath();
                ctx.arc(n._sx, n._sy, Math.max(0.5, r * 0.22), 0, TAU);
                ctx.fill();
                if (n.kind === 'root' || n.kind === 'type') {
                    ctx.globalAlpha = clamp(alpha * 0.55, 0.1, 1);
                    ctx.strokeStyle = withAlpha(color, 0.7);
                    ctx.lineWidth = 1;
                    ctx.beginPath();
                    ctx.arc(n._sx, n._sy, r * (n.kind === 'root' ? 1.7 : 1.9), 0, TAU);
                    ctx.stroke();
                }
                if (n.archived) {
                    ctx.globalAlpha = 0.5;
                    ctx.strokeStyle = 'rgba(180,185,210,0.8)';
                    ctx.setLineDash([2, 3]);
                    ctx.beginPath();
                    ctx.arc(n._sx, n._sy, r * 1.5, 0, TAU);
                    ctx.stroke();
                    ctx.setLineDash([]);
                }
                if (this.hover === n) {
                    ctx.globalAlpha = 1;
                    ctx.strokeStyle = 'rgba(255,255,255,0.9)';
                    ctx.lineWidth = 1.4;
                    ctx.beginPath();
                    ctx.arc(n._sx, n._sy, r + 6, 0, TAU);
                    ctx.stroke();
                }
            }
            ctx.globalAlpha = 1;
        }

        _drawLabels(ctx) {
            const cx = this.w / 2, cy = this.h / 2;
            for (const n of this.nodes) {
                if (n._sx == null) continue;
                if (n.kind === 'memory') continue;
                if (n.kind === 'root') {
                    this._pill(ctx, n.label || '', n._sx, n._sy + 34, '#ffd6f5', '600 12px "Microsoft YaHei", system-ui, sans-serif');
                    continue;
                }
                const dx = n._sx - cx, dy = n._sy - cy;
                const len = Math.hypot(dx, dy) || 1;
                const lx = n._sx + dx / len * 118;
                const ly = n._sy + dy / len * 118;
                // 引线：把外圈标签和臂首连起来，避免标签被当成独立节点
                ctx.globalAlpha = 0.28;
                ctx.strokeStyle = withAlpha(n.color || this.colors.text, 0.5);
                ctx.lineWidth = 0.8;
                ctx.beginPath();
                ctx.moveTo(n._sx + dx / len * 12, n._sy + dy / len * 12);
                ctx.lineTo(lx - dx / len * 8, ly - dy / len * 8);
                ctx.stroke();
                ctx.globalAlpha = 1;
                this._pill(ctx, n.label || '', lx, ly, n.color || this.colors.text, '600 11px "Microsoft YaHei", system-ui, sans-serif');
            }
        }

        _pill(ctx, text, x, y, color, font) {
            ctx.font = font;
            ctx.textAlign = 'center';
            const w = ctx.measureText(text).width;
            const h = 18;
            const left = x - w / 2 - 7, top = y - h / 2;
            ctx.globalAlpha = 0.72;
            ctx.fillStyle = 'rgba(5,7,14,0.78)';
            if (ctx.roundRect) {
                ctx.beginPath();
                ctx.roundRect(left, top, w + 14, h, 9);
                ctx.fill();
            } else {
                ctx.fillRect(left, top, w + 14, h);
            }
            ctx.globalAlpha = 1;
            ctx.fillStyle = color;
            ctx.fillText(text, x, y + 4);
        }
    }

    window.YYNebula = YYNebula;
})();
