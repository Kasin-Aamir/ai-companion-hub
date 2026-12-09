/* ============================================================
 * 幽幽后台 - 应用入口：布局 / 菜单路由 / 主题 / 配置加载保存
 * 依赖加载顺序：vue → element-plus → pages-config.js（建状态）→ pages-data.js → app.js
 * ============================================================ */
(function () {
    'use strict';
    const State = YYState;
    const EP = ElementPlus;

    /* 主题应用：html.dark 同时驱动 Element Plus 暗色变量与自定义 --yy-* 变量 */
    function applyTheme(theme) {
        State.theme = theme;
        document.documentElement.classList.toggle('dark', theme === 'dark');
        localStorage.setItem('youyou_theme', theme);
    }
    applyTheme(State.theme); // 首屏按 localStorage 立即生效，避免闪烁

    const app = Vue.createApp({
        template: '#yy-app-tpl',
        computed: {
            page: {
                get() { return State.page; },
                set(v) { State.page = YYPages[v] ? v : 'stub'; }
            },
            dark: {
                get() { return State.theme === 'dark'; },
                set(v) { applyTheme(v ? 'dark' : 'light'); }
            },
            dirty() { return State.loadedJson !== '' && JSON.stringify(State.cfg) !== State.loadedJson; },
            groups() {
                return [
                    { title: '总 览', items: [{ k: 'dashboard', l: '📊 仪表盘' }, { k: 'chatlog', l: '📜 聊天记录' }] },
                    { title: '对 话', items: [{ k: 'ai', l: '🧠 AI 核心' }, { k: 'account', l: '👤 账号人设' }, { k: 'voice', l: '🎙️ 语音选配' }] },
                    { title: '知 识', items: [{ k: 'rag', l: '📚 RAG 知识库' }] },
                    { title: '社 交', items: [{ k: 'zone', l: '🌤️ 动态' }, { k: 'wechat', l: '💬 微信' }, { k: 'media', l: '📱 抖音' }] },
                    { title: '创 作', items: [{ k: 'pet', l: '🐾 桌宠' }, { k: 'imagegen', l: '🎨 生图' }, { k: 'fun', l: '🎉 趣味' }] },
                    { title: '数 据', items: [{ k: 'memory', l: '🌌 记忆星云' }, { k: 'tokenusage', l: '🪙 Token 消耗' }, { k: 'health', l: '🩺 体检' }] }
                ];
            },
            pageTitle() {
                for (const g of this.groups) {
                    const it = g.items.find(i => i.k === this.page);
                    if (it) return it.l;
                }
                return '';
            }
        },
        data() {
            return { saving: false };
        },
        methods: {
            async saveAll() {
                const need = [['zhipuKey', 'ai'], ['apiUrl', 'ai'], ['model', 'ai'], ['selfQq', 'account'], ['masterQq', 'account']];
                for (const [k, page] of need) {
                    if (!State.cfg[k]) {
                        EP.ElMessage.error('必填项【' + k + '】还没填，已跳转到对应页面');
                        State.page = page;
                        return;
                    }
                }
                this.saving = true;
                try {
                    const res = await adminFetch('/api/admin/save', {
                        method: 'POST', headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify(State.cfg)
                    }).then(r => r.json());
                    EP.ElMessage.success(res.msg || '已保存并生效');
                    // 密钥可能刚被修改：保存成功后同步本地缓存，避免下次请求 401
                    if (State.cfg.adminKey) {
                        State.adminKey = State.cfg.adminKey;
                        localStorage.setItem('youyou_admin_key', State.cfg.adminKey);
                    }
                    State.loadedJson = JSON.stringify(State.cfg);
                } catch (e) {
                    if (e.message === 'needAuth') EP.ElMessage.error('密钥缺失或错误，重新输入后再保存');
                    else EP.ElMessage.error('保存失败：' + e.message);
                } finally {
                    this.saving = false;
                }
            }
        }
    });

    app.use(ElementPlus, { locale: ElementPlusLocaleZhCn });
    app.config.globalProperties.YYUtil = YYUtil; // 模板里可直接用 fmtDateTime 等工具
    app.component('yy-form', YYUi.YyForm);
    app.component('yy-field', YYUi.YyField);
    for (const k of Object.keys(YYPages)) app.component(k, YYPages[k]);
    app.mount('#app');

    /* ===== 启动：先试加载，401 才弹密钥框（本机 adminKey 留空时不打扰） ===== */
    async function loadConfig() {
        const data = await adminFetch('/api/admin/load').then(r => r.json());
        // 2026-11-16：把 load 返回的所有键都纳入提交快照（不只 UI 已知键），
        // 避免保存时丢掉页面未暴露的 greeting/blogFeed/qzone 等字段。
        for (const k of Object.keys(data)) {
            if (data[k] !== undefined && data[k] !== null) State.cfg[k] = String(data[k]);
        }
        // ttsMode 从未设置过时按已填字段预填（放进快照，不误亮"未保存"角标；保存后正式落盘）
        State.ttsModeInferred = false;
        if (!State.cfg.ttsMode) {
            State.ttsModeInferred = true;
            if (State.cfg.ttsLocalUrl || State.cfg.ttsLocalVoice) State.cfg.ttsMode = 'local';
            else State.cfg.ttsMode = 'cloud';
        }
        State.loadedJson = JSON.stringify(State.cfg);
        if (State.cfg.masterQq) State.memory.qq = State.cfg.masterQq;
    }
    (async function boot() {
        // 所有键先归位空串（与旧版"全量提交"语义一致）
        for (const k of YYConfigKeys) State.cfg[k] = '';
        try {
            try {
                await loadConfig();
            } catch (e) {
                if (e.message !== 'needAuth') throw e;
                await ensureAdminKey();
                await loadConfig();
            }
        } catch (e) {
            if (e.message === 'needAuth') EP.ElMessage.info('已取消：输入密钥后刷新页面即可加载配置');
            else EP.ElMessage.error('配置加载失败：' + e.message);
        }
    })();

    /* 401 兜底提示（任何页面的请求被拒时给出可读反馈） */
    window.addEventListener('unhandledrejection', ev => {
        if (ev.reason && ev.reason.message === 'needAuth') {
            ev.preventDefault();
            EP.ElMessage.error('后台密钥缺失或错误，请重新操作并输入密钥');
        }
    });
})();
