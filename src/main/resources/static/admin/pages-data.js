/* ============================================================
 * 机器人后台 - 数据页：记忆星云 / 成就任务 / 好感度曲线 / 生图画廊
 * 星云与曲线用 ECharts（本页内生命周期管理实例），主题切换时重绘
 * ============================================================ */

window.YYPages = window.YYPages || {};

/* ===== 记忆类型配置（颜色走 CSS 变量，跟随主题） ===== */
const YY_TYPE_CFG = {
    event:     { label: '📅 事件',     colorVar: '--yy-blue' },
    fact_user: { label: '👤 关于主人', colorVar: '--yy-green' },
    promise:   { label: '🤝 约定',     colorVar: '--yy-gold' },
    self_flag: { label: '🌙 关于幽幽', colorVar: '--yy-pink' }
};
function yyTypeColor(t) { return YYUtil.cssVar((YY_TYPE_CFG[t] || {}).colorVar || '--yy-dim'); }
function yyTypeLabel(t) { return (YY_TYPE_CFG[t] || { label: '❓ 未知' }).label; }
function yyClampImp(v) { return Math.max(1, Math.min(5, parseInt(v) || 3)); }
function yySplitTags(tags) { return String(tags || '').split(',').map(s => s.trim()).filter(Boolean); }
/* 闲置天数（口径与后端 decayWeights 一致：COALESCE(last_access_time, created_at)） */
function yyIdleDays(r) {
    const t = r.lastAccessTime || r.createdAt;
    if (!t) return 0;
    return Math.max(0, Math.floor((Date.now() - new Date(String(t).replace(' ', 'T')).getTime()) / 86400000));
}

window.YYPages.memory = {
    data() {
        return {
            mem: YYState.memory,
            loading: false,
            drawer: {
                open: false, id: null, content: '', tags: '', importance: '3',
                memType: 'event', archived: 0, meta: '', msg: ''
            },
            tasks: [], achievements: [], curveRows: null, curveDays: '7',
            gallery: [], nebulaRenderer: null
        };
    },
    computed: {
        typeChips() {
            return [{ key: 'all', label: '✨ 全部' }, { key: 'archived', label: '📦 已归档' }]
                .concat(Object.keys(YY_TYPE_CFG).map(t => ({ key: t, label: YY_TYPE_CFG[t].label })));
        },
        statsText() {
            let active = 0, wither = 0, archived = 0;
            for (const r of this.mem.rows) {
                if (r.archived === 1) archived++;
                else if (yyIdleDays(r) >= 7) wither++;
                else active++;
            }
            return '✨ 共 ' + this.mem.rows.length + ' 条 · 在册 ' + active + ' · 淡忘中 ' + wither + ' · 已归档 ' + archived
                + (this.mem.weighted ? '' : ' · ⚠️ weight 列未启用（sql/p2_memory_weight.sql 未执行），按重要度渲染');
        }
    },
    mounted() {
        window.__memPage = this; // 调试句柄：控制台可直接驱动本页
        // 主题切换 → 图表重绘
        this.__unwatchTheme = this.$watch(() => YYState.theme, () => {
            if (this.nebulaRenderer) this.nebulaRenderer.setTheme();
            if (this.curveRows) this.renderCurve();
        });
        this.__onResize = () => {
            if (this.nebulaRenderer) this.nebulaRenderer.resize();
            if (this.curveChart) this.curveChart.resize();
        };
        window.addEventListener('resize', this.__onResize);
        this.$nextTick(() => {
            this.initNebula();
            if (this.mem.loaded) this.renderNebulaCanvas();
        });
        if (this.mem.loaded) this.loadGamification();
        this.loadGallery();
    },
    unmounted() {
        if (this.__unwatchTheme) this.__unwatchTheme();
        window.removeEventListener('resize', this.__onResize);
        if (this.nebulaRenderer) { this.nebulaRenderer.destroy(); this.nebulaRenderer = null; }
        if (this.nebulaChart) { this.nebulaChart.dispose(); this.nebulaChart = null; }
        if (this.curveChart) { this.curveChart.dispose(); this.curveChart = null; }
    },
    methods: {
        /* ---- 数据加载 ---- */
        load() {
            if (!this.mem.qq) { ElementPlus.ElMessage.warning('先填用户 QQ'); return; }
            this.loading = true;
            this.loadGamification();
            adminFetch('/api/admin/memory/tree?userId=' + encodeURIComponent(this.mem.qq))
                .then(res => res.json()).then(data => {
                    this.loading = false;
                    if (!data.success) { ElementPlus.ElMessage.error(data.msg || '加载失败'); return; }
                    this.mem.rows = data.rows || [];
                    this.mem.weighted = data.weighted !== false;
                    this.mem.loaded = true;
                    this.$nextTick(() => this.renderNebulaCanvas());
                }).catch(e => { this.loading = false; ElementPlus.ElMessage.error('记忆加载失败：' + e.message); });
        },
        loadGamification() {
            adminFetch('/api/admin/gamification/list?userId=' + encodeURIComponent(this.mem.qq))
                .then(res => res.json()).then(data => {
                    if (!data.success) return;
                    const defs = [
                        { code: 'chat5', icon: '🗣️', title: '陪幽幽聊 5 句', target: 5 },
                        { code: 'praise1', icon: '🍬', title: '彩虹屁夸幽幽 1 次', target: 1 }
                    ];
                    this.tasks = defs.map(t => {
                        const cur = Math.min(data.tasks[t.code] || 0, t.target);
                        return { ...t, cur, done: cur >= t.target, pct: Math.round(100 * cur / t.target) };
                    });
                    const catalog = [
                        { code: 'first_words', icon: '🌱', title: '初次对话', desc: '第一次和幽幽说话' },
                        { code: 'week_company', icon: '📅', title: '相伴七日', desc: '认识满 7 天' },
                        { code: 'hundred_rounds', icon: '💬', title: '百句之交', desc: '累计聊满 100 句' },
                        { code: 'soul_memory', icon: '🧠', title: '记忆图谱', desc: '幽幽记了你 50 条记忆' },
                        { code: 'deep_bond', icon: '💗', title: '情根深种', desc: '好感度达到 6000' },
                        { code: 'true_love', icon: '💞', title: '十级恋人', desc: '好感度拉满 10000' }
                    ];
                    this.achievements = catalog.map(a => ({
                        ...a, got: (data.unlocked || []).includes(a.code), when: (data.unlockedAt || {})[a.code]
                    }));
                }).catch(() => {});
        },
        loadGallery() {
            adminFetch('/api/admin/gallery/list')
                .then(res => res.json()).then(data => {
                    this.gallery = (data.items || []).map(p => ({
                        path: p,
                        url: '/api/admin/gallery/file?path=' + encodeURIComponent(p) + '&adminKey=' + encodeURIComponent(YYState.adminKey),
                        cap: (() => { const d = p.split('/')[0]; return d.slice(4, 6) + '月' + d.slice(6, 8) + '日'; })()
                    }));
                }).catch(() => {});
        },
        /* ---- 星云 ---- */
        filteredRows() {
            if (this.mem.filter === 'archived') return this.mem.rows.filter(r => r.archived === 1);
            if (this.mem.filter !== 'all') return this.mem.rows.filter(r => (r.memType || 'event') === this.mem.filter);
            return this.mem.rows;
        },
        initNebula() {
            if (this.nebulaRenderer || !this.$refs.nebulaCanvas || !window.YYNebula) return;
            this.nebulaRenderer = new window.YYNebula(this.$refs.nebulaCanvas, this.$refs.nebulaTip);
            this.nebulaRenderer.onNodeClick = row => {
                if (row && row.id != null) this.openDrawer(row.id);
            };
        },
        renderNebulaCanvas() {
            if (!this.nebulaRenderer) this.initNebula();
            if (!this.nebulaRenderer) return;
            const rows = this.filteredRows();
            const palette = { event: '#6ea8ff', fact_user: '#7ee787', promise: '#ffd166', self_flag: '#ff8fd0' };
            const nodes = [{
                id: 'root', kind: 'root', label: '💗 幽幽',
                color: '#ffd6f5', size: 18
            }];
            const links = [];
            const byType = {};
            for (const r of rows) {
                const t = r.memType || 'event';
                byType[t] = (byType[t] || 0) + 1;
            }
            for (const t of Object.keys(YY_TYPE_CFG)) {
                if (!byType[t]) continue;
                const color = palette[t] || '#8fb8ff';
                nodes.push({ id: 'type:' + t, kind: 'type', label: YY_TYPE_CFG[t].label + ' ' + byType[t], color, size: 10 });
                links.push({ source: 'root', target: 'type:' + t, color });
            }
            for (const r of rows) {
                const t = r.memType || 'event';
                const imp = yyClampImp(r.importance);
                const w = (typeof r.weight === 'number') ? r.weight : null;
                const archived = r.archived === 1;
                const withered = !archived && yyIdleDays(r) >= 7;
                const size = archived ? 3.2 : (withered ? 4 + imp * 0.6 : 4.5 + (w == null ? imp * 1.1 : Math.min(7, w * 0.10)));
                const color = archived ? '#737b9c' : (withered ? '#ffb454' : (palette[t] || '#8fb8ff'));
                nodes.push({
                    id: 'm:' + r.id, kind: 'memory', label: YYUtil.shortText(r.content, 14),
                    color, size, memType: t, archived,
                    row: Object.assign({}, r, { __idle: yyIdleDays(r) })
                });
                links.push({ source: 'type:' + t, target: 'm:' + r.id, color });
            }
            this.nebulaRenderer.setData(nodes, links);
            this.nebulaRenderer.setSearch(this.mem.search || '');
        },
        toggleFullscreen() {
            const el = this.$refs.nebulaStage;
            if (!el) return;
            if (document.fullscreenElement) document.exitFullscreen();
            else if (el.requestFullscreen) el.requestFullscreen();
            setTimeout(() => { if (this.nebulaRenderer) this.nebulaRenderer.resize(); }, 120);
        },
        renderNebula() {
            const el = document.getElementById('nebulaChart');
            if (!el || !window.echarts) return;
            if (!this.nebulaChart) { el.innerHTML = ''; this.nebulaChart = echarts.init(el); }
            const rows = this.filteredRows();
            const nodes = [], links = [];
            nodes.push({
                id: 'root', name: '💗 幽幽的主人', kind: 'root', symbolSize: 62,
                itemStyle: { color: yyTypeColor('self_flag'), shadowBlur: 22, shadowColor: YYUtil.cssVar('--yy-cap-grad') },
                label: { show: true, fontSize: 13, fontWeight: 'bold', color: YYUtil.cssVar('--yy-text') }
            });
            const tagAgg = {};
            for (const r of rows) {
                const t = r.memType || 'event';
                if (!tagAgg[t]) tagAgg[t] = {};
                for (const tag of yySplitTags(r.tags)) tagAgg[t][tag] = (tagAgg[t][tag] || 0) + 1;
            }
            const typePresent = new Set(rows.map(r => r.memType || 'event'));
            for (const t of Object.keys(YY_TYPE_CFG)) {
                if (!typePresent.has(t)) continue;
                const cnt = rows.filter(r => (r.memType || 'event') === t).length;
                nodes.push({
                    id: 'type:' + t, name: YY_TYPE_CFG[t].label + ' ' + cnt, kind: 'type',
                    symbolSize: 30 + Math.min(16, cnt * 2),
                    itemStyle: { color: yyTypeColor(t), opacity: 0.95 },
                    label: { show: true, fontSize: 12, fontWeight: 'bold', color: YYUtil.cssVar('--yy-text') }
                });
                links.push({ source: 'root', target: 'type:' + t, lineStyle: { width: 2, opacity: 0.55 } });
            }
            for (const t of Object.keys(YY_TYPE_CFG)) {
                const agg = tagAgg[t];
                if (!agg) continue;
                for (const tag of Object.keys(agg)) {
                    nodes.push({
                        id: 'tag:' + t + ':' + tag, name: '#' + tag, kind: 'tag',
                        symbolSize: 12 + Math.min(10, agg[tag] * 3),
                        itemStyle: { color: yyTypeColor(t), opacity: 0.75 },
                        label: { show: true, fontSize: 10.5, color: YYUtil.cssVar('--yy-dim') }
                    });
                    links.push({ source: 'type:' + t, target: 'tag:' + t + ':' + tag, lineStyle: { opacity: 0.35 } });
                }
            }
            for (const r of rows) {
                const t = r.memType || 'event';
                const w = (typeof r.weight === 'number') ? r.weight : null;
                const archived = r.archived === 1;
                const withered = !archived && yyIdleDays(r) >= 7;
                let size, color, opacity;
                if (archived) { size = 9; color = YYUtil.cssVar('--yy-dim'); opacity = 0.35; }
                else if (withered) {
                    size = Math.max(8, w == null ? 10 : 8 + w * 0.16);
                    color = YYUtil.cssVar('--yy-gold'); opacity = 0.55;
                } else {
                    size = w == null ? 8 + yyClampImp(r.importance) * 2.5 : 8 + w * 0.18;
                    color = yyTypeColor(t); opacity = 0.95;
                }
                const tags = yySplitTags(r.tags);
                nodes.push({
                    id: 'm:' + r.id, name: YYUtil.shortText(r.content, 14), kind: 'memory', raw: r,
                    symbolSize: size,
                    itemStyle: {
                        color: color, opacity: opacity, borderColor: color,
                        borderWidth: archived ? 1.5 : 0, borderType: archived ? 'dashed' : 'solid'
                    },
                    label: { show: size >= 14, fontSize: 10, color: YYUtil.cssVar('--yy-dim') }
                });
                if (tags.length) {
                    for (const tag of tags) {
                        const nid = 'tag:' + t + ':' + tag;
                        if (nodes.some(n => n.id === nid)) links.push({ source: nid, target: 'm:' + r.id, lineStyle: { opacity: 0.3 } });
                    }
                } else {
                    links.push({ source: 'type:' + t, target: 'm:' + r.id, lineStyle: { opacity: 0.3 } });
                }
            }
            this.nebulaChart.setOption({
                backgroundColor: 'transparent',
                tooltip: {
                    confine: true, extraCssText: 'max-width:320px;white-space:normal;',
                    formatter: p => {
                        if (p.data.kind !== 'memory') return YYUtil.escapeHtml(p.name);
                        const r = p.data.raw;
                        return '<b>' + YYUtil.escapeHtml(yyTypeLabel(r.memType)) + '</b> · 权重 ' + (r.weight == null ? '-' : r.weight)
                            + ' · 重要度 ' + (r.importance == null ? '-' : r.importance)
                            + ' · 闲置 ' + yyIdleDays(r) + ' 天' + (r.archived === 1 ? ' · 已归档' : '')
                            + '<br>' + YYUtil.escapeHtml(r.content);
                    }
                },
                series: [{
                    type: 'graph', layout: 'force', roam: true, draggable: true,
                    data: nodes, links: links,
                    force: { repulsion: 300, edgeLength: [28, 100], gravity: 0.08, layoutAnimation: true },
                    label: { position: 'right' },
                    lineStyle: { color: YYUtil.cssVar('--yy-border'), curveness: 0.08 },
                    emphasis: { focus: 'adjacency', itemStyle: { shadowBlur: 18, shadowColor: YYUtil.cssVar('--yy-cap-grad') } },
                    scaleLimit: { min: 0.3, max: 5 }
                }]
            }, true);
            this.nebulaChart.off('click');
            this.nebulaChart.on('click', p => {
                if (p.dataType === 'node' && p.data.kind === 'memory') this.openDrawer(p.data.raw.id);
            });
        },
        applySearch() {
            if (this.nebulaRenderer) this.nebulaRenderer.setSearch(this.mem.search || '');
        },
        /* ---- 抽屉 ---- */
        openDrawer(id) {
            const r = this.mem.rows.find(x => String(x.id) === String(id));
            if (!r) return;
            this.drawer.id = r.id;
            this.drawer.content = r.content || '';
            this.drawer.tags = r.tags || '';
            this.drawer.importance = String(yyClampImp(r.importance));
            this.drawer.memType = r.memType || 'event';
            this.drawer.archived = r.archived === 1 ? 1 : 0;
            this.drawer.meta = yyTypeLabel(r.memType) + ' · 权重 ' + (r.weight == null ? '-' : r.weight)
                + ' · 重要度 ' + (r.importance == null ? '-' : r.importance)
                + ' · 闲置 ' + yyIdleDays(r) + ' 天 · 创建于 ' + YYUtil.fmtDateTime(r.createdAt);
            this.drawer.msg = '';
            this.drawer.open = true;
        },
        saveDrawer() {
            if (this.drawer.id == null) return;
            adminFetch('/api/admin/memory/update', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    id: this.drawer.id, content: this.drawer.content, tags: this.drawer.tags,
                    importance: this.drawer.importance, memType: this.drawer.memType
                })
            }).then(res => res.json()).then(d => {
                if (d.success) {
                    ElementPlus.ElMessage.success('已保存');
                    this.drawer.open = false;
                    this.load();
                } else { this.drawer.msg = '❌ ' + (d.msg || '保存失败'); }
            }).catch(e => { this.drawer.msg = '❌ ' + e.message; });
        },
        archiveDrawer() {
            if (this.drawer.id == null) return;
            const next = this.drawer.archived === 1 ? 0 : 1;
            if (next === 1 && !confirm('确定归档这条记忆吗？（幽幽以后想不起来了）')) return;
            adminFetch('/api/admin/memory/archive', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ id: this.drawer.id, archived: next })
            }).then(res => res.json()).then(d => {
                if (d.success) { this.drawer.open = false; this.load(); }
                else { this.drawer.msg = '❌ ' + (d.msg || '操作失败'); }
            }).catch(e => { this.drawer.msg = '❌ ' + e.message; });
        },
        /* ---- 好感度曲线（ECharts 折线） ---- */
        loadCurve() {
            const days = parseInt(this.curveDays) || 7;
            adminFetch('/api/admin/state/history?userId=' + encodeURIComponent(this.mem.qq) + '&days=' + days)
                .then(res => res.json()).then(data => {
                    if (!data.success) { ElementPlus.ElMessage.error(data.msg || '查询失败'); return; }
                    this.curveRows = data.rows || [];
                    this.$nextTick(() => this.renderCurve());
                }).catch(e => ElementPlus.ElMessage.error('曲线加载失败：' + e.message));
        },
        renderCurve() {
            const el = document.getElementById('curveChart');
            if (!el || !window.echarts) return;
            if (!this.curveChart) this.curveChart = echarts.init(el);
            const rows = this.curveRows || [];
            const dim = YYUtil.cssVar('--yy-dim'), border = YYUtil.cssVar('--yy-border'), pink = YYUtil.cssVar('--yy-pink');
            if (!rows.length) {
                this.curveChart.setOption({
                    backgroundColor: 'transparent',
                    title: {
                        text: '暂无流水数据（刚上线还没积累，聊几轮再来）', left: 'center', top: 'middle',
                        textStyle: { color: dim, fontSize: 13, fontWeight: 'normal' }
                    }
                });
                return;
            }
            this.curveChart.setOption({
                backgroundColor: 'transparent',
                tooltip: { trigger: 'axis' },
                grid: { left: 52, right: 20, top: 24, bottom: 34 },
                xAxis: {
                    type: 'category', boundaryGap: false,
                    data: rows.map(r => YYUtil.fmtDateTime(r.createdAt)),
                    axisLabel: { color: dim, fontSize: 10, interval: Math.max(0, Math.ceil(rows.length / 8) - 1) },
                    axisLine: { lineStyle: { color: border } }
                },
                yAxis: {
                    type: 'value', scale: true,
                    axisLabel: { color: dim, fontSize: 10 },
                    splitLine: { lineStyle: { color: border } }
                },
                series: [{
                    type: 'line', smooth: true, showSymbol: false,
                    data: rows.map(r => r.affection),
                    lineStyle: { color: pink, width: 2 },
                    itemStyle: { color: pink },
                    areaStyle: {
                        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
                            { offset: 0, color: pink + '44' }, { offset: 1, color: pink + '00' }
                        ])
                    }
                }]
            }, true);
        }
    },
    template: `
    <div class="nebula-stage" ref="nebulaStage">
      <canvas ref="nebulaCanvas" id="nebulaCanvas"></canvas>
      <div ref="nebulaTip" class="nebula-tip"></div>
      <div v-if="!mem.loaded" class="nebula-empty">🌌 填 QQ 后点「生成星云」<br>每条记忆是一颗星，越常被想起越亮越大</div>
      <div class="nebula-ov nebula-ov-top">
        <div class="nebula-left">
          <el-input v-model="mem.qq" placeholder="要看谁的记忆？默认主人 QQ" style="width:240px;" @keyup.enter="load"/>
          <el-button type="primary" :loading="loading" @click="load">生成星云</el-button>
        </div>
        <div class="nebula-right">
          <el-input v-model="mem.search" placeholder="🔍 搜索内容/标签" clearable style="width:190px;" @input="applySearch"/>
          <el-radio-group v-model="mem.filter" size="small" @change="renderNebulaCanvas">
            <el-radio-button v-for="c in typeChips" :key="c.key" :value="c.key">{{ c.label }}</el-radio-button>
          </el-radio-group>
          <el-button size="small" @click="toggleFullscreen">⛶ 全屏</el-button>
        </div>
      </div>
      <div class="nebula-ov nebula-ov-bottom">
        <div>{{ statsText }}</div>
        <div>✦ 节点大小 = 权重 · ✦ 枯黄 = 7 天未被想起 · ✦ 灰虚线 = 已归档 · 拖拽旋转、滚轮缩放、点击记忆节点 → 详情抽屉</div>
      </div>
    </div>
    <div class="mem-below">

    <div class="yy-card">
      <div class="yy-card-title">🏅 成就 · 今日任务 <small class="yy-hint" style="font-weight:normal;">随「生成星云」一起刷新</small></div>
      <div v-for="t in tasks" :key="t.code" style="display:flex;align-items:center;gap:10px;margin-bottom:8px;font-size:13px;">
        <span style="width:160px;">{{ t.icon }} {{ t.title }}</span>
        <el-progress :percentage="t.pct" :status="t.done ? 'success' : ''" style="flex:1;"/>
        <span class="yy-hint" style="width:52px;">{{ t.cur }}/{{ t.target }}{{ t.done ? ' ✅' : '' }}</span>
      </div>
      <div style="display:flex;flex-wrap:wrap;gap:8px;margin-top:10px;">
        <el-tooltip v-for="a in achievements" :key="a.code" :content="a.desc" placement="top">
          <el-tag :type="a.got ? 'warning' : 'info'" effect="plain" size="large">
            {{ a.got ? a.icon : '🔒' }} {{ a.title }}<small v-if="a.got && a.when">&nbsp;{{ a.when }}</small>
          </el-tag>
        </el-tooltip>
      </div>
    </div>

    <div class="yy-card">
      <div class="yy-card-title">💗 好感度曲线
        <el-input v-model="curveDays" style="width:70px;margin:0 6px;" placeholder="7"/>
        天
        <el-button size="small" style="margin-left:10px;" @click="loadCurve">刷新</el-button>
      </div>
      <div id="curveChart"></div>
    </div>

    <div class="yy-card">
      <div class="yy-card-title">🖼️ 生图画廊
        <el-button size="small" style="margin-left:10px;" @click="loadGallery">刷新</el-button>
        <small class="yy-hint" style="font-weight:normal;">实时自拍/表情包/说说配图，生成即存档（最近 60 张），点击可放大</small>
      </div>
      <div v-if="!gallery.length" class="yy-hint">还没有生成过图片，聊出一次自拍/表情包就会出现在这里</div>
      <div class="gallery-grid">
        <div v-for="(g, i) in gallery" :key="g.path" class="gallery-item">
          <el-image :src="g.url" :preview-src-list="gallery.map(x => x.url)" :initial-index="i"
                    preview-teleported fit="cover"
                    style="width:128px;height:128px;display:block;" lazy/>
          <div class="cap">{{ g.cap }}</div>
        </div>
      </div>
    </div>
    </div><!-- /mem-below -->

    <el-drawer v-model="drawer.open" title="💫 记忆详情" size="380px">
      <div class="yy-hint" style="margin-bottom:14px;">{{ drawer.meta }}</div>
      <el-form label-position="top">
        <el-form-item label="记忆内容">
          <el-input type="textarea" :rows="5" v-model="drawer.content"/>
        </el-form-item>
        <el-form-item label="标签（英文逗号分隔，最多 3 个）">
          <el-input v-model="drawer.tags" placeholder="如：游戏,日常"/>
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="重要度">
              <el-select v-model="drawer.importance" style="width:100%">
                <el-option value="1" label="1 · 随口一提"/>
                <el-option value="2" label="2"/>
                <el-option value="3" label="3 · 普通"/>
                <el-option value="4" label="4"/>
                <el-option value="5" label="5 · 铭记于心"/>
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="类型">
              <el-select v-model="drawer.memType" style="width:100%">
                <el-option value="event" label="📅 事件"/>
                <el-option value="fact_user" label="👤 关于主人"/>
                <el-option value="promise" label="🤝 约定"/>
                <el-option value="self_flag" label="🌙 关于幽幽"/>
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <div style="display:flex;gap:10px;">
          <el-button type="primary" style="flex:1;" @click="saveDrawer">💾 保存修改</el-button>
          <el-button v-if="drawer.archived === 1" @click="archiveDrawer">♻️ 恢复</el-button>
          <el-button v-else type="warning" plain @click="archiveDrawer">📦 归档</el-button>
        </div>
        <div v-if="drawer.msg" class="yy-hint" style="margin-top:8px;">{{ drawer.msg }}</div>
      </el-form>
    </el-drawer>`
};

/* ===== 仪表盘：消息统计 + 近 14 天趋势 + 活跃时段 ===== */
/* 好感度档位（与后端 StateTranslator.LEVELS 一致：每 1000 分一档，0~10 共 11 档） */
const AFFECTION_TIERS = ['厌恶', '礼貌/冷淡', '友好/默契', '熟络', '挚友', '知己', '专属', '羁绊', '灵魂伴侣', '唯一', '永恒'];

window.YYPages.dashboard = {
    data() {
        return { qq: '', loading: false, loaded: false, d: null };
    },
    computed: {
        affectionTier() {
            const a = this.d && this.d.affection;
            if (a == null) return null;
            const lv = Math.min(10, Math.max(0, Math.floor(a / 1000)));
            return { lv: lv, word: AFFECTION_TIERS[lv] };
        }
    },
    mounted() {
        this.__unwatchTheme = this.$watch(() => YYState.theme, () => { if (this.loaded) this.renderCharts(); });
        this.__onResize = () => {
            if (this.dailyChart) this.dailyChart.resize();
            if (this.hourChart) this.hourChart.resize();
        };
        window.addEventListener('resize', this.__onResize);
        if (!this.qq) this.qq = YYState.cfg.masterQq || '';
        if (this.qq) this.load();
        /* 启动竞态兜底：本页是默认页，mounted 时配置可能还没加载完（masterQq 空），
         * 等它回填后自动加载一次（用户已手动加载过则不打扰） */
        this.__unwatchQq = this.$watch(() => YYState.cfg.masterQq, v => {
            if (v && !this.qq) { this.qq = v; this.load(); }
        });
    },
    unmounted() {
        if (this.__unwatchTheme) this.__unwatchTheme();
        if (this.__unwatchQq) this.__unwatchQq();
        window.removeEventListener('resize', this.__onResize);
        if (this.dailyChart) { this.dailyChart.dispose(); this.dailyChart = null; }
        if (this.hourChart) { this.hourChart.dispose(); this.hourChart = null; }
    },
    methods: {
        load() {
            if (!this.qq) { ElementPlus.ElMessage.warning('先填用户 QQ'); return; }
            this.loading = true;
            adminFetch('/api/admin/dashboard/summary?userId=' + encodeURIComponent(this.qq))
                .then(res => res.json()).then(data => {
                    this.loading = false;
                    if (!data.success) { ElementPlus.ElMessage.error(data.msg || '加载失败'); return; }
                    this.d = data.data || {};
                    this.loaded = true;
                    this.$nextTick(() => this.renderCharts());
                }).catch(e => { this.loading = false; ElementPlus.ElMessage.error('仪表盘加载失败：' + e.message); });
        },
        renderCharts() {
            const el1 = document.getElementById('dashDailyChart');
            const el2 = document.getElementById('dashHourChart');
            if (!el1 || !el2 || !window.echarts) return;
            if (!this.dailyChart) this.dailyChart = echarts.init(el1);
            if (!this.hourChart) this.hourChart = echarts.init(el2);
            const dim = YYUtil.cssVar('--yy-dim'), border = YYUtil.cssVar('--yy-border');
            const blue = YYUtil.cssVar('--yy-blue'), pink = YYUtil.cssVar('--yy-pink');
            const base = {
                backgroundColor: 'transparent',
                tooltip: { trigger: 'axis' },
                yAxis: {
                    type: 'value', minInterval: 1,
                    axisLabel: { color: dim, fontSize: 10 },
                    splitLine: { lineStyle: { color: border } }
                }
            };
            const daily = this.d.daily || [];
            this.dailyChart.setOption({
                ...base,
                grid: { left: 40, right: 14, top: 30, bottom: 28 },
                xAxis: {
                    type: 'category', data: daily.map(r => String(r.d).slice(5)),
                    axisLabel: { color: dim, fontSize: 10 },
                    axisLine: { lineStyle: { color: border } }
                },
                series: [{
                    type: 'bar', data: daily.map(r => r.c), barMaxWidth: 22,
                    itemStyle: { color: blue, borderRadius: [5, 5, 0, 0], opacity: 0.85 }
                }]
            }, true);
            const hours = this.d.hours || [];
            const hourMap = {};
            for (const r of hours) hourMap[r.h] = r.c;
            const hourData = [];
            for (let h = 0; h < 24; h++) hourData.push(hourMap[h] || 0);
            this.hourChart.setOption({
                ...base,
                grid: { left: 40, right: 14, top: 30, bottom: 28 },
                xAxis: {
                    type: 'category', data: hourData.map((_, h) => h),
                    axisLabel: { color: dim, fontSize: 10, interval: 2 },
                    axisLine: { lineStyle: { color: border } }
                },
                series: [{
                    type: 'bar', data: hourData, barMaxWidth: 12,
                    itemStyle: {
                        borderRadius: [4, 4, 0, 0],
                        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
                            { offset: 0, color: pink }, { offset: 1, color: pink + '33' }
                        ])
                    }
                }]
            }, true);
        }
    },
    template: `
    <div class="yy-card">
      <div class="dash-hero">
        <div class="dash-hero-main">
          <div class="yy-card-title">🏠 欢迎回来，主人</div>
          <div class="yy-hint" style="margin-bottom:10px;">幽幽一直在岗——数据总览随时可看</div>
          <div style="display:flex;gap:10px;align-items:center;flex-wrap:wrap;">
            <el-input v-model="qq" placeholder="看谁的仪表盘？默认主人 QQ" style="width:240px;max-width:100%;" @keyup.enter="load"/>
            <el-button type="primary" :loading="loading" @click="load">刷新总览</el-button>
            <span v-if="d && d.firstTime" class="yy-hint">相识于 {{ YYUtil.fmtDateTime(d.firstTime) }}</span>
          </div>
        </div>
        <span class="yy-polaroid" title="戳一戳幽幽">
          <img src="img/youyou-hero.png" alt="幽幽立绘" loading="lazy" onerror="this.closest('.yy-polaroid').classList.add('is-broken')">
          <span class="yy-cap">Y O U Y O U</span>
        </span>
      </div>
    </div>
    <div v-if="d" class="dash-grid" style="margin-bottom:18px;">
      <div class="dash-stat"><div class="num">{{ d.today }}</div><div class="lab">今日消息</div>
        <div class="sub">主人 {{ d.todayUser }} · 幽幽 {{ d.todayBot }}</div></div>
      <div class="dash-stat"><div class="num">{{ d.total }}</div><div class="lab">累计消息</div></div>
      <div class="dash-stat"><div class="num">{{ d.affection == null ? '—' : d.affection }}</div><div class="lab">当前好感度</div>
        <div class="sub">{{ affectionTier == null ? '暂无数据' : 'Lv.' + affectionTier.lv + ' · ' + affectionTier.word }}</div></div>
      <div class="dash-stat"><div class="num">{{ d.memoryActive }}</div><div class="lab">在册记忆</div>
        <div class="sub">已归档 {{ d.memoryArchived }} 条</div></div>
      <div class="dash-stat"><div class="num">{{ d.achievements }}</div><div class="lab">已解锁成就</div></div>
      <div class="dash-stat"><div class="num">{{ d.galleryCount }}</div><div class="lab">生图画廊</div>
        <div class="sub">最近 60 张内</div></div>
    </div>
    <div v-if="d" class="yy-card">
      <div class="yy-card-title">📈 近 14 天消息量</div>
      <div id="dashDailyChart"></div>
    </div>
    <div v-if="d" class="yy-card">
      <div class="yy-card-title">⏰ 活跃时段分布 <small class="yy-hint" style="font-weight:normal;">全部历史按小时累计——看看你们最爱在几点聊天</small></div>
      <div id="dashHourChart"></div>
    </div>`
};

/* ===== 聊天记录查看器：最近 / 按日期 / 关键词三种模式 ===== */
window.YYPages.chatlog = {
    data() {
        return {
            qq: '', mode: 'recent', date: '', keyword: '', limit: '200',
            roleFilter: 'all', rows: [], loaded: false, loading: false, searchedKw: ''
        };
    },
    computed: {
        /* 展示前过滤 role；recent/keyword 后端是倒序，翻转为时间正序 */
        viewRows() {
            let rows = this.rows;
            if (this.roleFilter !== 'all') rows = rows.filter(r => r.role === this.roleFilter);
            if (this.mode !== 'date') rows = rows.slice().reverse();
            return rows;
        },
        dayGroups() {
            const groups = [];
            let cur = null;
            for (const r of this.viewRows) {
                const day = String(r.createTime || '').slice(0, 10);
                if (!cur || cur.day !== day) { cur = { day, rows: [] }; groups.push(cur); }
                cur.rows.push(r);
            }
            return groups;
        },
        dayLabel() {
            const d = this.dayGroups[0] && this.dayGroups[0].day;
            if (!d) return '';
            const fmt = t => {
                const x = new Date(Date.now() + t);
                return x.getFullYear() + '-' + String(x.getMonth() + 1).padStart(2, '0') + '-' + String(x.getDate()).padStart(2, '0');
            };
            if (d === fmt(0)) return '今天';
            if (d === fmt(-86400000)) return '昨天';
            return d;
        }
    },
    mounted() {
        if (!this.qq) this.qq = YYState.cfg.masterQq || '';
        /* 同仪表盘：配置晚于页面挂载时，masterQq 回填后补上默认 QQ */
        this.__unwatchQq = this.$watch(() => YYState.cfg.masterQq, v => {
            if (v && !this.qq) this.qq = v;
        });
    },
    unmounted() {
        if (this.__unwatchQq) this.__unwatchQq();
    },
    methods: {
        load() {
            if (!this.qq) { ElementPlus.ElMessage.warning('先填用户 QQ'); return; }
            if (this.mode === 'date' && !this.date) { ElementPlus.ElMessage.warning('先选日期'); return; }
            if (this.mode === 'keyword' && !this.keyword.trim()) { ElementPlus.ElMessage.warning('先输入关键词'); return; }
            this.loading = true;
            let url = '/api/admin/chatlog/list?userId=' + encodeURIComponent(this.qq)
                + '&limit=' + encodeURIComponent(this.limit || '200');
            if (this.mode === 'date') url += '&date=' + encodeURIComponent(this.date);
            if (this.mode === 'keyword') url += '&keyword=' + encodeURIComponent(this.keyword.trim());
            adminFetch(url).then(res => res.json()).then(data => {
                this.loading = false;
                if (!data.success) { ElementPlus.ElMessage.error(data.msg || '加载失败'); return; }
                this.rows = data.rows || [];
                this.searchedKw = this.mode === 'keyword' ? this.keyword.trim() : '';
                this.loaded = true;
            }).catch(e => { this.loading = false; ElementPlus.ElMessage.error('聊天记录加载失败：' + e.message); });
        },
        /* 关键词命中高亮：先整体转义再包 mark，杜绝注入 */
        hl(text) {
            const esc = YYUtil.escapeHtml(this.fmtContent(text));
            if (!this.searchedKw) return esc;
            const kEsc = YYUtil.escapeHtml(this.searchedKw).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
            return esc.replace(new RegExp(kEsc, 'gi'), m => '<mark>' + m + '</mark>');
        },
        /* 协议标记转可读图标（仅显示层，不改库里的原文） */
        fmtContent(t) {
            return String(t || '')
                .replace(/\[img:[^\]]*\]/g, '🖼️〔图片〕')
                .replace(/\[voice\]/g, '🎙️〔语音〕');
        },
        roleIcon(role) { return role === 'assistant' ? '🌸' : '👤'; },
        roleName(role) { return role === 'assistant' ? '幽幽' : '主人'; },
        /* 导出当前结果为 Markdown（走前端过滤后的 viewRows，所见即所得） */
        exportMd() {
            if (!this.viewRows.length) { ElementPlus.ElMessage.warning('没有可导出的记录'); return; }
            const lines = ['# 聊天记录 · QQ ' + this.qq, '',
                '> 导出于 ' + new Date().toLocaleString('zh-CN', { hour12: false })
                + ' · 模式 ' + this.mode + (this.searchedKw ? ' · 关键词「' + this.searchedKw + '」' : '') + ' · ' + this.viewRows.length + ' 条', ''];
            let lastDay = '';
            for (const r of this.viewRows) {
                const day = String(r.createTime || '').slice(0, 10);
                if (day !== lastDay) { lines.push('## ' + day); lastDay = day; }
                lines.push('- `' + String(r.createTime || '').slice(11, 16) + '` **' + this.roleName(r.role) + '**：' + String(r.content || '').replace(/\n/g, ' '));
            }
            const blob = new Blob([lines.join('\n')], { type: 'text/markdown;charset=utf-8' });
            const a = document.createElement('a');
            a.href = URL.createObjectURL(blob);
            a.download = 'chatlog-' + this.qq + '-' + (this.mode === 'date' ? this.date : Date.now()) + '.md';
            a.click();
            URL.revokeObjectURL(a.href);
            ElementPlus.ElMessage.success('已导出 ' + this.viewRows.length + ' 条');
        }
    },
    template: `
    <div class="yy-card">
      <div style="display:flex;gap:10px;align-items:center;flex-wrap:wrap;">
        <el-input v-model="qq" placeholder="看谁的聊天记录？默认主人 QQ" style="width:230px;" @keyup.enter="load"/>
        <el-radio-group v-model="mode">
          <el-radio-button value="recent">最近</el-radio-button>
          <el-radio-button value="date">按日期</el-radio-button>
          <el-radio-button value="keyword">搜关键词</el-radio-button>
        </el-radio-group>
        <el-date-picker v-if="mode === 'date'" v-model="date" type="date" value-format="YYYY-MM-DD"
                        placeholder="选一天" style="width:150px;"/>
        <el-input v-if="mode === 'keyword'" v-model="keyword" placeholder="搜聊天内容…" clearable
                  style="width:190px;" @keyup.enter="load"/>
        <el-select v-model="limit" style="width:105px;">
          <el-option value="100" label="100 条"/>
          <el-option value="200" label="200 条"/>
          <el-option value="500" label="500 条"/>
        </el-select>
        <el-button type="primary" :loading="loading" @click="load">查看</el-button>
        <el-button v-if="loaded && viewRows.length" size="small" @click="exportMd">⬇ 导出 MD</el-button>
        <el-radio-group v-if="loaded" v-model="roleFilter" size="small">
          <el-radio-button value="all">全部</el-radio-button>
          <el-radio-button value="user">只看主人</el-radio-button>
          <el-radio-button value="assistant">只看幽幽</el-radio-button>
        </el-radio-group>
      </div>
      <div v-if="loaded" class="yy-hint" style="margin-top:8px;">
        共 {{ viewRows.length }} 条{{ searchedKw ? ' · 高亮「' + searchedKw + '」' : '' }}{{ mode === 'recent' ? ' · 最近记录倒序拉取，页面内已按时间正序排好' : '' }}
      </div>
    </div>
    <div v-if="loaded" class="yy-card">
      <div v-if="!viewRows.length" class="yy-hint" style="text-align:center;padding:20px 0;">这段没有聊天记录（或被角色过滤掉了）</div>
      <div v-for="(g, gi) in dayGroups" :key="g.day">
        <div class="cl-day"><span>{{ dayGroups.length === 1 ? dayLabel : g.day }}</span></div>
        <div v-for="r in g.rows" :key="r.id" class="cl-row" :class="{ me: r.role === 'assistant' }">
          <div class="cl-avatar">{{ roleIcon(r.role) }}</div>
          <div class="cl-bubble">
            <div v-if="searchedKw" v-html="hl(r.content)"></div>
            <template v-else>{{ fmtContent(r.content) }}</template>
          </div>
          <div class="cl-time">{{ String(r.createTime || '').slice(11, 16) }}</div>
        </div>
      </div>
    </div>`
};

window.YYPages.stub = {
    template: `<div class="yy-card"><el-empty description="页面建设中"/></div>`
};

/* 服务体检页（§15.5五个依赖死活一览，接口永不 500 */
window.YYPages.health = {
    data() {
        return { loading: false, ran: false, ok: true, totalMs: 0, rows: null };
    },
    methods: {
        run() {
            this.loading = true;
            adminFetch('/api/admin/healthcheck').then(r => r.json()).then(data => {
                this.loading = false;
                this.ran = true;
                this.ok = !!data.ok;
                this.totalMs = data.totalMs || 0;
                this.rows = data.items || [];
            }).catch(e => { this.loading = false; ElementPlus.ElMessage.error('体检失败：' + e.message); });
        }
    },
    template: `
    <div class="yy-card">
      <div class="yy-card-title">🩺 服务体检</div>
      <div style="display:flex;gap:10px;align-items:center;">
        <el-button type="primary" size="small" :loading="loading" @click="run">跑一轮体检</el-button>
        <span class="yy-hint">探测各项依赖服务，短超时不阻塞</span>
      </div>
      <el-alert v-if="ran && ok" type="success" :closable="false" style="margin-top:10px"
        :title="'✅ 必填项全部通过（总耗时 ' + totalMs + 'ms）' + (rows && rows.some(r => r.optional && !r.ok) ? '；可选的本机 frp 服务未连接' : '')"/>
      <el-alert v-else-if="ran" type="error" :closable="false" style="margin-top:10px"
        :title="'❌ 有依赖不通过（总耗时 ' + totalMs + 'ms），红色项看详情'"/>
      <el-table v-if="rows" :data="rows" size="small" style="margin-top:10px">
        <el-table-column prop="name" label="服务" width="110"/>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.ok ? 'success' : (row.optional ? 'warning' : 'danger')" size="small">{{ row.ok ? '正常' : (row.optional ? '可选未连接' : '异常') }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="详情" show-overflow-tooltip/>
        <el-table-column prop="ms" label="耗时(ms)" width="90"/>
      </el-table>
    </div>`
};

/* ===== Token 消耗页：每次 LLM 调用的 token 流水可视化 =====
   数据源 /api/admin/token/usage；趋势图用 ECharts，主题切换重绘（与 dashboard 同模式）。
   userId 留空 = 看全局；明细最多 500 条。 */
window.YYPages.tokenusage = {
    data() {
        return { qq: '', days: 7, loading: false, loaded: false, d: null, err: '' };
    },
    computed: {
        sum() { return (this.d && this.d.summary) || {}; },
        fmtNum() {
            return n => Number(n || 0).toLocaleString('zh-CN');
        }
    },
    mounted() {
        this.__unwatchTheme = this.$watch(() => YYState.theme, () => { if (this.loaded) this.renderCharts(); });
        this.__onResize = () => { if (this.trendChart) this.trendChart.resize(); };
        window.addEventListener('resize', this.__onResize);
        if (!this.qq) this.qq = YYState.cfg.masterQq || '';
        this.load();
    },
    unmounted() {
        if (this.__unwatchTheme) this.__unwatchTheme();
        window.removeEventListener('resize', this.__onResize);
        if (this.trendChart) { this.trendChart.dispose(); this.trendChart = null; }
    },
    methods: {
        load() {
            this.loading = true; this.err = '';
            const uid = this.qq ? encodeURIComponent(this.qq) : '0';
            adminFetch('/api/admin/token/usage?userId=' + uid + '&days=' + this.days + '&limit=300')
                .then(r => r.json()).then(data => {
                    this.loading = false;
                    if (!data.success) { this.err = data.msg || '加载失败'; this.loaded = false; return; }
                    this.d = data.data || {};
                    this.loaded = true;
                    this.$nextTick(() => this.renderCharts());
                }).catch(e => { this.loading = false; this.err = '接口失败：' + e.message; });
        },
        renderCharts() {
            const el = document.getElementById('tokTrendChart');
            if (!el || !window.echarts || !this.d) return;
            if (!this.trendChart) this.trendChart = echarts.init(el);
            const dim = YYUtil.cssVar('--yy-dim'), border = YYUtil.cssVar('--yy-border');
            const blue = YYUtil.cssVar('--yy-blue'), pink = YYUtil.cssVar('--yy-pink');
            const daily = this.d.daily || [];
            // 输出拆两段：可见输出（completion - reasoning）与推理链（reasoning）
            this.trendChart.setOption({
                backgroundColor: 'transparent',
                tooltip: { trigger: 'axis' },
                legend: { data: ['可见输出', '推理链'], textStyle: { color: dim }, top: 0 },
                grid: { left: 52, right: 16, top: 32, bottom: 26 },
                xAxis: { type: 'category', data: daily.map(r => String(r.d).slice(5)),
                    axisLabel: { color: dim, fontSize: 10 } },
                yAxis: { type: 'value', minInterval: 1,
                    axisLabel: { color: dim, fontSize: 10 }, splitLine: { lineStyle: { color: border } } },
                series: [
                    { name: '可见输出', type: 'bar', stack: 'tok',
                      data: daily.map(r => Math.max(0, Number(r.completion || 0) - Number(r.reasoning || 0))),
                      itemStyle: { color: blue, borderRadius: [2, 2, 0, 0] } },
                    { name: '推理链', type: 'bar', stack: 'tok',
                      data: daily.map(r => Number(r.reasoning || 0)),
                      itemStyle: { color: pink, borderRadius: [2, 2, 0, 0] } }
                ]
            }, true);
        }
    },
    template: `
    <div class="yy-card">
      <div class="yy-card-title">🪙 Token 消耗</div>
      <div class="yy-hint">每次大模型调用的输入/输出 token 流水，异步落库不影响聊天速度。留空 QQ 看全局。</div>
      <div style="display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin-top:10px;">
        <el-input v-model="qq" placeholder="QQ 号（留空 = 全部用户）" style="width:220px;max-width:100%;" @keyup.enter="load"/>
        <el-select v-model="days" style="width:120px;">
          <el-option :value="1" label="近 1 天"/><el-option :value="7" label="近 7 天"/>
          <el-option :value="14" label="近 14 天"/><el-option :value="30" label="近 30 天"/>
        </el-select>
        <el-button type="primary" size="small" :loading="loading" @click="load">刷新</el-button>
      </div>
      <el-alert v-if="err" type="warning" :closable="false" style="margin-top:10px" :title="err"/>
    </div>
    <template v-if="loaded">
      <div style="display:flex;gap:12px;flex-wrap:wrap;margin:14px 0;">
        <div class="dash-stat" style="min-width:140px;"><div class="num">{{ fmtNum(sum.total) }}</div><div class="lab">总 Token</div>
          <div class="sub">近 {{ days }} 天</div></div>
        <div class="dash-stat" style="min-width:140px;"><div class="num">{{ fmtNum(sum.prompt) }}</div><div class="lab">输入 Token</div>
          <div class="sub">其中命中缓存 {{ fmtNum(sum.cached) }}</div></div>
        <div class="dash-stat" style="min-width:140px;"><div class="num">{{ fmtNum(sum.completion) }}</div><div class="lab">输出 Token</div>
          <div class="sub">其中推理 {{ fmtNum(sum.reasoning) }}</div></div>
        <div class="dash-stat" style="min-width:140px;"><div class="num">{{ fmtNum(sum.calls) }}</div><div class="lab">调用次数</div>
          <div class="sub">失败 {{ fmtNum(sum.failed) }} 次 · 均 {{ sum.avgMs ? Math.round(sum.avgMs) : 0 }}ms</div></div>
      </div>
      <div class="yy-card">
        <div class="yy-card-title">📈 每日 Token 趋势 <small class="yy-hint" style="font-weight:normal;">输出拆分（可见+推理）</small></div>
        <div id="tokTrendChart" style="min-height:240px;"></div>
      </div>
      <div style="display:flex;gap:14px;flex-wrap:wrap;margin-top:14px;">
        <div class="yy-card" style="flex:1;min-width:260px;">
          <div class="yy-card-title">🎯 场景分布</div>
          <el-table :data="d.scenes || []" size="small">
            <el-table-column prop="name" label="场景"/>
            <el-table-column prop="calls" label="次数" width="80"/>
            <el-table-column prop="tokens" label="Token" width="110"/>
          </el-table>
        </div>
        <div class="yy-card" style="flex:1;min-width:260px;">
          <div class="yy-card-title">🤖 模型分布</div>
          <el-table :data="d.models || []" size="small">
            <el-table-column prop="name" label="模型" show-overflow-tooltip/>
            <el-table-column prop="calls" label="次数" width="80"/>
            <el-table-column prop="tokens" label="Token" width="110"/>
          </el-table>
        </div>
      </div>
      <div class="yy-card" style="margin-top:14px;">
        <div class="yy-card-title">📜 调用明细 <small class="yy-hint" style="font-weight:normal;">最近 {{ (d.rows || []).length }} 条，按时间倒序</small></div>
        <el-table :data="d.rows || []" size="small" max-height="480">
          <el-table-column label="时间" width="150">
            <template #default="{ row }"><span class="yy-hint">{{ row.createTime ? String(row.createTime).replace('T',' ').slice(0,19) : '—' }}</span></template>
          </el-table-column>
          <el-table-column prop="scene" label="场景" width="90"/>
          <el-table-column prop="model" label="模型" width="150" show-overflow-tooltip/>
          <el-table-column label="输入" width="80">
            <template #default="{ row }">{{ row.promptTokens }}
              <div class="yy-hint" style="font-size:11px;">缓存 {{ row.cachedTokens || 0 }}</div>
            </template>
          </el-table-column>
          <el-table-column label="输出" width="86">
            <template #default="{ row }">{{ row.completionTokens }}
              <div class="yy-hint" style="font-size:11px;">推理 {{ row.reasoningTokens || 0 }}</div>
            </template>
          </el-table-column>
          <el-table-column label="可见" width="70">
            <template #default="{ row }">{{ Math.max(0, (row.completionTokens || 0) - (row.reasoningTokens || 0)) }}</template>
          </el-table-column>
          <el-table-column prop="totalTokens" label="总计" width="80"/>
          <el-table-column prop="durationMs" label="耗时" width="75">
            <template #default="{ row }">{{ row.durationMs }}ms</template>
          </el-table-column>
          <el-table-column label="状态" width="70">
            <template #default="{ row }"><el-tag :type="row.success ? 'success' : 'danger'" size="small">{{ row.success ? 'OK' : '失败' }}</el-tag></template>
          </el-table-column>
          <el-table-column prop="inputPreview" label="用户输入" show-overflow-tooltip>
            <template #default="{ row }">{{ row.success ? row.inputPreview : (row.errorMessage || row.inputPreview) }}</template>
          </el-table-column>
        </el-table>
      </div>
    </template>`
};


/* ===== 反馈页：后台填表，机器人代发 GitHub Issues =====
   提交走服务器中转：内容发到中转服务，由它用自己的 Token 建 Issue，提交的人不需要任何凭证；
   没配中转则本机直投兜底；都不通时给预填链接。密钥只存 bot-config.json，不回传前端。 */
(function () {
    const FB_CFG_FIELDS = [
        { k: 'githubRepo', l: '反馈目标仓库', ph: 'owner/repo，默认 Kasin-Aamir/ai-companion-hub', h: '反馈会开到这个仓库的 Issues；改成自己的仓亦可' },
        { k: 'ghRelayUrl', l: '代发服务地址', ph: '交付版已预置，通常不用改', h: '提交内容发到这里，由它代发 Issue；留空则走本机直投或预填链接', t: 'text' },
        { k: 'ghRelayKey', l: '代发服务 Key', ph: '交付版已预置，通常不用改', h: '访问代发服务的凭证；只存服务端，不回传浏览器', t: 'password' },
        { k: 'ghRelayFallbackUrl', l: '备用代发地址', ph: '主链路失败时自动切换（可选）', h: '留空 = 无备用链路', t: 'text' },
        { k: 'ghRelayFallbackKey', l: '备用代发 Key', ph: '备用链路的凭证（可选）', h: '只存服务端，不回传浏览器', t: 'password' },
        { k: 'githubToken', l: 'GitHub Token（可选）', ph: '自建裸部署才需要填', h: '没有代发服务时的兜底；交付版不用填；只存服务端', t: 'password' }    ];
    for (const f of FB_CFG_FIELDS) if (!window.YYConfigKeys.includes(f.k)) window.YYConfigKeys.push(f.k);

    window.YYPages.feedback = {
        data() {
            return {
                cfgFields: FB_CFG_FIELDS,
                status: null,
                category: 'bug',
                title: '',
                body: '',
                includeEnv: true,
                sending: false,
                result: null   // { ok, url, msg }
            };
        },
        mounted() { this.loadStatus(); },
        methods: {
            loadStatus() {
                adminFetch('/api/admin/feedback/status').then(r => r.json()).then(d => {
                    this.status = d;
                }).catch(() => { this.status = { configured: false, repo: '' }; });
            },
            async submit() {

                if (this.title.trim().length < 6) {
                    ElementPlus.ElMessage.warning('标题至少 6 个字：写清楚是什么问题，别只写「报错」「1」');
                    return;
                }
                if (this.body.trim().length < 30) {
                    ElementPlus.ElMessage.warning('正文至少 30 个字：说清做了什么、期望什么、实际发生什么，否则没法处理');
                    return;
                }                this.sending = true;
                try {
                    const d = await adminFetch('/api/admin/feedback/submit', {
                        method: 'POST', headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ category: this.category, title: this.title, body: this.body, includeEnv: this.includeEnv })
                    }).then(r => r.json());
                    if (d.success) {
                        this.result = { ok: true, url: d.url, msg: d.msg || 'Issue 已创建' };
                        ElementPlus.ElMessage.success('反馈已提交，感谢！');
                        this.title = '';
                        this.body = '';
                        this.loadStatus();
                    } else if (d.fallback && d.url) {
                        try {
                            await ElementPlus.ElMessageBox.confirm(

                                '已为你预填好标题与正文——打开 GitHub 登录后点「Submit new issue」即可完成。',
                                '需要你点一下', { confirmButtonText: '打开 GitHub', cancelButtonText: '取消', type: 'warning' }                            );
                            window.open(d.url, '_blank');
                            this.result = { ok: true, url: d.url, msg: '已在 GitHub 预填，点 Submit 即完成' };
                        } catch (_) { /* 用户取消 */ }
                    } else {
                        this.result = null;
                        ElementPlus.ElMessage.error(d.msg || '提交失败');
                    }
                } catch (e) {
                    ElementPlus.ElMessage.error('提交失败：' + e.message);
                } finally {
                    this.sending = false;
                }
            }
        },
        template: `
    <div class="yy-card">
      <div class="yy-card-title">📮 反馈</div>

      <div class="yy-hint">把问题或建议直接提交到项目的 GitHub Issues，不用再去 GitHub 手动新建。<b>全程匿名</b>：不记录 IP、浏览器、账号。<b>请说清楚再投</b>：只写「报错」「1」这类没有信息量的条目，投了也没法处理。安全漏洞请勿走这里（见仓库 SECURITY.md）。</div>
      <el-alert v-if="status" :type="status.configured ? 'success' : 'warning'" :closable="false" style="margin-top:10px"
        :title="status.configured
          ? ('✅ 可以直接提交 → ' + status.repo + '（本小时还可提交 ' + status.hourlyRemaining + ' 条）')
          : '⚠️ 暂时无法直接提交：点提交会给你一个预填链接，打开 GitHub 登录后点一下即可'"/>      <el-form label-width="92px" label-position="left" style="margin-top:12px;max-width:760px;">
        <el-form-item label="类型">
          <el-select v-model="category" style="width:230px;">
            <el-option value="bug" label="🐞 Bug / 异常"/>
            <el-option value="suggestion" label="💡 功能建议"/>
            <el-option value="usage" label="❓ 使用问题"/>
            <el-option value="other" label="💬 其他"/>
          </el-select>
        </el-form-item>
        <el-form-item label="一句话标题">

          <el-input v-model="title" maxlength="100" show-word-limit placeholder="如：语音消息偶发发送失败（至少 6 个字）"/>
        </el-form-item>
        <el-form-item label="详细描述">
          <el-input v-model="body" type="textarea" :rows="6" maxlength="8000" show-word-limit
            placeholder="做了什么操作、期望什么、实际发生什么；有报错就贴报错原文。至少 30 个字，说清楚才能处理"/>        </el-form-item>
        <el-form-item label="环境信息">
          <el-switch v-model="includeEnv"/>
          <span class="yy-hint" style="margin-left:10px;">附带 Java 版本 / 系统 / 已运行时长（不含密钥与内网地址），方便定位</span>
        </el-form-item>
      </el-form>
      <el-button type="primary" :loading="sending" @click="submit">提交反馈</el-button>
      <el-alert v-if="result && result.ok && result.url" type="success" :closable="false" style="margin-top:12px">
        <template #title>
          {{ result.msg }}　<el-link :href="result.url" target="_blank" style="vertical-align:baseline;">{{ result.url }}</el-link>
        </template>
      </el-alert>
    </div>
    <div class="yy-card" style="margin-top:14px;">

      <div class="yy-card-title">⚙️ 代发配置（交付版已预置，通常不用改）</div>
      <div class="yy-hint" style="margin-bottom:10px;">反馈默认由代发服务提交，这里什么都不用填。只有自己从源码裸跑、没有代发服务时，才需要填 GitHub Token 兜底。改完点右上角「保存并应用」。</div>      <yy-form :fields="cfgFields"/>
    </div>`
    };
})();
