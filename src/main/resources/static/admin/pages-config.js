/* ============================================================
 * 幽幽后台 - 配置页（描述符驱动，字段只声明一次）
 * 页面注册到 window.YYPages，键名 = 侧边栏菜单 index（app.js 按 :is 渲染）
 * ============================================================ */

/* 全局共享状态（第一个加载的文件负责创建） */
window.YYState = Vue.reactive({
    cfg: {},           // bot-config.json 镜像，全部键初始化为 ''
    loadedJson: '',    // 上次加载/保存后的快照，用于"未保存"角标
    page: 'dashboard',
    theme: localStorage.getItem('youyou_theme') || 'light',
    adminKey: localStorage.getItem('youyou_admin_key') || '',
    memory: { qq: '', rows: [], weighted: true, filter: 'all', search: '', loaded: false }
});

/* 工具 + 鉴权 fetch */
window.YYUtil = {
    cssVar(name) { return getComputedStyle(document.documentElement).getPropertyValue(name).trim(); },
    escapeHtml(s) {
        return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;')
            .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
    },
    shortText(s, n) { s = String(s || ''); return s.length > n ? s.slice(0, n) + '…' : s; },
    fmtDateTime(s) { return String(s || '').slice(0, 16).replace('T', ' '); }
};
window.adminFetch = function (url, opts) {
    opts = opts || {};
    opts.headers = Object.assign({ 'X-Admin-Key': YYState.adminKey }, opts.headers || {});
    return fetch(url, opts).then(res => {
        if (res.status === 401) {
            YYState.adminKey = '';
            localStorage.removeItem('youyou_admin_key');
            throw new Error('needAuth');
        }
        return res;
    });
};
/* 密钥缺失时弹 Element 输入框（替代浏览器 prompt；带迷你幽幽点缀，图挂了自动隐身不破版） */
window.ensureAdminKey = function () {
    if (YYState.adminKey) return Promise.resolve(YYState.adminKey);
    const msg = '<div style="display:flex;gap:12px;align-items:center;">'
        + '<img src="img/youyou-mini.png" alt="" loading="lazy" onerror="this.style.display=\'none\'" '
        + 'style="width:56px;border-radius:6px;border:1px solid rgba(127,127,127,0.25);flex-shrink:0;">'
        + '<span>请输入后台访问密钥 (adminKey)，<br>公网部署时在【AI 核心】页设置</span></div>';
    return ElementPlus.ElMessageBox.prompt(msg, '身份验证 🔐', {
        confirmButtonText: '确定', cancelButtonText: '取消', inputType: 'password',
        dangerouslyUseHTMLString: true
    }).then(({ value }) => {
        YYState.adminKey = value || '';
        localStorage.setItem('youyou_admin_key', YYState.adminKey);
        return YYState.adminKey;
    }).catch(() => Promise.reject(new Error('needAuth')));
};

/* ===== 字段描述符小工厂 ===== */
function F(k, l, ph, h) { return { k, l, ph, h }; }                          // 文本
function P(k, l, ph, h) { return { k, l, ph, h, t: 'password' }; }           // 密码
function S(k, l, o, h, d) { return { k, l, o, t: 'select', h, d }; }                  // 下拉
function SW(k, l, d, h) { return { k, l, t: 'switch', d, h }; }                    // 开关（true/false 字符串）
function TA(k, l, ph, h) { return { k, l, ph, h, t: 'textarea' }; }          // 多行
function SL(k, l, min, max, h, step, d) { return { k, l, min, max, h, step: step || 1, t: 'slider', d }; }   // 滑块
function ST(k, l, min, max, h, step, d) { return { k, l, min, max, h, step: step || 1, t: 'stepper', d }; }  // 步进器
function R() { return { row: Array.prototype.slice.call(arguments) }; }      // 行组（渲染时拍平为相邻网格单元）

/* 收集键名清单（app.js 用它初始化 cfg 并全量提交） */
window.YYConfigKeys = [];
function collect(fields) {
    for (const f of fields) {
        if (f.row) collect(f.row);
        else if (f.k && !window.YYConfigKeys.includes(f.k)) window.YYConfigKeys.push(f.k); // 分隔项无 k，跳过
    }
    return fields;
}

/* ===== 通用表单组件（设置列表风格：一行一项，无边框盒子） ===== */
window.YYUi = {
    YyForm: {
        props: { fields: { type: Array, default: () => [] } },
        template: `
        <div class="set-list">
          <template v-for="(f, i) in fields" :key="i">
            <div v-if="f.sep" class="yy-card-title" style="margin-top:6px;">{{ f.title }}</div>
            <template v-else-if="f.row">
              <yy-field v-for="(sf, j) in f.row" :key="i + '-' + j" :f="sf"/>
            </template>
            <yy-field v-else :f="f"/>
          </template>
        </div>`
    },
    YyField: {
        props: { f: { type: Object, required: true } },
        computed: {
            cfg() { return YYState.cfg; },
            /* 滑块/步进器：配置里存的是字符串，这里做 Number<->String 桥接；
             * 空串（配置文件里没这个键）显示描述符声明的默认值 d，而不是 min——
             * hint 里写的"默认 N"必须和显示值一致，否则用户看到的不是默认值 */
            numVal: {
                get() {
                    const v = parseFloat(this.cfg[this.f.k]);
                    if (!isNaN(v)) return v;
                    return this.f.d !== undefined ? this.f.d : (this.f.min || 0);
                },
                set(v) { this.cfg[this.f.k] = String(v); }
            },
            /* 下拉：空串时预填默认项 d（default/both…），避免显示空白 */
            selVal: {
                get() { return this.cfg[this.f.k] || this.f.d || ''; },
                set(v) { this.cfg[this.f.k] = v; }
            },
            /* 开关：空串时按默认 d（缺省 false）显示 */
            swVal: {
                get() { return this.cfg[this.f.k] === '' ? (this.f.d || 'false') : this.cfg[this.f.k]; },
                set(v) { this.cfg[this.f.k] = v; }
            }
        },
        template: `
        <div class="set-row" :class="{ 'set-col': f.t === 'textarea' }">
          <div class="set-info">
            <div class="set-label">{{ f.l }}</div>
            <div v-if="f.h" class="set-hint">{{ f.h }}</div>
          </div>
          <div class="set-ctrl">
            <el-switch v-if="f.t === 'switch'" v-model="swVal" active-value="true" inactive-value="false"/>
            <el-slider v-else-if="f.t === 'slider'" v-model="numVal" :min="f.min" :max="f.max" :step="f.step"/>
            <el-input-number v-else-if="f.t === 'stepper'" v-model="numVal" :min="f.min" :max="f.max" :step="f.step" controls-position="right"/>
            <el-select v-else-if="f.t === 'select'" v-model="selVal">
              <el-option v-for="o in f.o" :key="o.v" :value="o.v" :label="o.l"/>
            </el-select>
            <el-input v-else-if="f.t === 'textarea'" type="textarea" :rows="3" v-model="cfg[f.k]" :placeholder="f.ph"/>
            <el-input v-else-if="f.t === 'password'" type="password" show-password v-model="cfg[f.k]" :placeholder="f.ph"/>
            <el-input v-else v-model="cfg[f.k]" :placeholder="f.ph"/>
          </div>
        </div>`
    }
};

/* ===== 页面定义 ===== */
window.YYPages = window.YYPages || {};

/* 简单页工厂：一张描述符表就是一页（统一包白卡）。collect 必须在定义期执行（boot 依赖键清单） */
function simplePage(fields) {
    const fs = collect(fields);
    return { data() { return { fields: fs }; }, template: `<div class="yy-card"><yy-form :fields="fields"/></div>` };
}

window.YYPages.ai = simplePage([
    P('zhipuKey', 'API Key *', '请输入你的大模型 Key'),
    F('apiUrl', 'API 接口地址 (URL) *', '如：https://open.bigmodel.cn/api/paas/v4/chat/completions'),
    F('model', '大模型名称 (Model) *', '如：glm-4-flash'),
    F('visionModel', '视觉模型 (Vision Model)', '如：glm-4v-flash', '看图/表情包理解/桌宠屏幕吐槽用'),
    P('adminKey', '后台访问密钥 (adminKey)', '设置后打开后台首次访问需输入此密钥', '公网部署必填；留空=不校验，仅限本机调试')
]);

/* 字段表在定义期 collect（boot 依赖键清单），data() 只做引用 */
const ACC_BASE = collect([
    F('masterJob', '主人的职业/身份', '如：程序员、大学生、考研党、医生...'),
    F('selfQq', '机器人 QQ 号 *', '你的机器人小号'),
    F('masterQq', '主人 QQ 号 *', '你的大号'),
    F('blockedQq', '屏蔽 QQ 号', '不响应的小号，留空不屏蔽'),
    SW('groupChatEnabled', '群聊功能', 'true', '关闭后只响应私聊'),
    F('groupTriggerKeywords', '群聊唤醒词', '逗号分隔，如：幽幽,小幽,大肥鱼；被 @ 无条件回应'),
    ST('groupProactiveChance', '群聊随机接茬概率 (%)', 0, 100, '未命中 @/唤醒词时的开口概率，默认 20', 1, 20),
    SW('napcatFileProtocol', 'NapCat 共享文件系统', '本机/同容器开（发图语音走 file:// 省内存）；bot 与 NapCat 异容器且未共享目录必须关'),
    F('selfieRequestKeywords', '自拍触发关键词', '逗号分隔，默认：自拍,照片,看看你,你的样子...'),
    S('persona', '当前人设', [
        { v: 'tsundere', l: '傲娇女仆（系统预设）' },
        { v: 'cold', l: '高冷管家（系统预设）' },
        { v: 'custom', l: '自定义人设（需在服务器编写 custom.md）' }
    ], 'PromptAssembler 兜底读 tsundere', 'tsundere')
]);
const ACC_PACE = collect([
    SL('quietStart', '免打扰开始（时）', 0, 23, '该时段不主动搭话，默认 23', 1, 23),
    SL('quietEnd', '免打扰结束（时）', 0, 23, '默认 8', 1, 8),
    ST('proactiveDailyLimit', '每日主动消息上限（条）', 0, 99, '默认 6', 1, 6),
    ST('activeChatTtlSeconds', '活跃锁时长（秒）', 0, 3600, '用户发言后此时间内不插嘴，默认 300', 30, 300),
    ST('randomDelayMaxMinutes', '主动延迟上限（分钟）', 0, 120, '默认 20，0 表示立即发送', 1, 20)
]);
const ACC_AFF = collect([
    R(
        F('initialAffectionMaster', '初始好感度：主人', '默认 2000（2 级）'),
        F('initialAffectionOther', '初始好感度：其他人', '默认 1000（1 级）')
    ),
    R(
        F('affectionStepLimit', '单次日常幅度', '默认 ±5'),
        F('affectionDailyNormalLimit', '日常每日上限', '默认 ±100')
    ),
    R(
        F('affectionExtremeBonusMin', '暴击奖励下限', '默认 300'),
        F('affectionExtremeBonusMax', '暴击奖励上限', '默认 500'),
        F('affectionExtremePenalty', '暴击惩罚（每日限 1 次正向）', '默认 300')
    ),
    F('affectionLevelJumpLimit', '每日越级锁（等级线数）', '默认 1，一天最多升降 1 级')
]);
const ACC_MEMW = collect([
    ST('memoryWeightInit', '记忆初始权重', 0, 100, '默认 50', 1, 50),
    ST('memoryBoost', '召回强化步长', 0, 100, '默认 10', 1, 10),
    ST('memoryWeightMax', '权重上限', 0, 100, '默认 100', 1, 100),
    ST('memoryDecay', '记忆衰减步长', 0, 100, '默认 5，每日 4 点执行', 1, 5),
    ST('memoryDecayDays', '衰减阈值天数', 1, 90, '默认 7 天未访问', 1, 7)
]);

window.YYPages.account = {
    data() {
        return {
            base: ACC_BASE,
            pace: ACC_PACE,
            aff: ACC_AFF,
            memw: ACC_MEMW
        };
    },
    template: `
      <div class="yy-card">
        <yy-form :fields="base"/>
        <el-collapse class="yy-collapse">
          <el-collapse-item title="⏰ 主动消息节奏（免打扰/上限/活跃锁）" name="pace">
            <yy-form :fields="pace"/>
          </el-collapse-item>
          <el-collapse-item title="💗 好感度规则（万级状态机 R1~R4）" name="aff">
            <yy-form :fields="aff"/>
          </el-collapse-item>
          <el-collapse-item title="🧠 记忆权重（用进废退 P2）" name="memw">
            <yy-form :fields="memw"/>
          </el-collapse-item>
        </el-collapse>
      </div>`
};

/* 语音选配：按引擎模式分组，只显示当前模式相关的字段 */
const VOICE_CLOUD = collect([
    P('ttsKey', 'TTS 语音 API Key', '填入云端 TTS 的 Key，不填则只发文字'),
    F('ttsUrl', '云端接口地址 (ttsUrl)', '如 https://unifiedtts.com/api/v1/common/tts-sync'),
    F('ttsVoice', '云端默认音色 (ttsVoice)', '如 zh-CN-XiaoyiNeural'),
    F('ttsModel', '云端模型名 (ttsModel)', '如 edge-tts')
]);
const VOICE_LOCAL = collect([
    F('ttsLocalUrl', '本地接口地址 (ttsLocalUrl)', '如 http://127.0.0.1:9880', '填到端口即可，自动拼 /tts'),
    F('ttsLocalVoice', '参考音频路径 (ttsLocalVoice)', '如 <LOCAL_PATH>\\output\\ref.wav', 'GPT-SoVITS 的 ref_audio_path，绝对路径'),
    TA('ttsLocalPrompt', '本地参考文本 (ttsLocalPrompt)', '如：今天天气不错，出门记得带伞。', '必须与参考音频里说的原话一致，GPT-SoVITS 的 prompt_text')
]);
const VOICE_PRESET = collect([
    S('ttsPresetDelegate', 'preset 委派目标 (ttsPresetDelegate)', [
        { v: 'cloud', l: 'cloud —— 映射后走云端引擎' },
        { v: 'local', l: 'local —— 映射后走本地引擎' }
    ], '按情绪映射完音色/语速/音调后，交给谁执行')
]);
/* 音色预设列表（字符串化的 JSON 数组，每项 {name, voice, prompt}）：
 * 进白名单保证 load/save 往返不丢；存字符串是因为 /save 接口签名是 Map<String,String>，
 * 真数组会导致保存请求 400。 */
window.YYConfigKeys.push('ttsLocalPresets');
window.YYPages.voice = {
    computed: {
        mode() { return YYState.cfg.ttsMode || 'cloud'; },
        modeInferred() { return !!YYState.ttsModeInferred; },
        /* 音色预设：bot-config.json 的 ttsLocalPresets（字符串化 JSON 数组），解析失败静默为空 */
        presets() {
            try {
                const raw = JSON.parse(YYState.cfg.ttsLocalPresets || '[]');
                return Array.isArray(raw) ? raw.filter(p => p && p.name && p.voice) : [];
            } catch (e) { return []; }
        }
    },
    methods: {
        /* 选中预设只是替用户填表，仍要点右上角「保存并应用」才落盘+热生效 */
        applyPreset(name) {
            const p = this.presets.find(x => x.name === name);
            if (!p) return;
            YYState.cfg.ttsLocalVoice = p.voice;
            YYState.cfg.ttsLocalPrompt = p.prompt || '';
            ElementPlus.ElMessage.success('已填入音色「' + p.name + '」，点右上角「保存并应用」后生效');
        },
        /* 试听：走已保存的配置合成一句返回音频字节（backend /api/admin/tts/preview）。
         * emotion 给预设的第一个情绪标签 → local 模式下正好命中该预设的参考音频，听到的就是映射后的效果。
         * 台词可用输入框自定义，空则用默认人设句。 */
        async preview(emotion) {
            if (this.previewing) return;
            this.previewing = true;
            try {
                const text = (this.previewText || '').trim()
                    || '哼，才不是特意等你的呢。不过……你来了的话，也不是不可以陪我聊聊天啦。';
                const url = '/api/admin/tts/preview?text=' + encodeURIComponent(text.slice(0, 200))
                    + (emotion ? '&emotion=' + encodeURIComponent(emotion) : '');
                const res = await adminFetch(url, { method: 'POST' });
                if (!res.ok) {
                    const d = await res.json().catch(() => ({}));
                    throw new Error(d.msg || ('HTTP ' + res.status));
                }
                const blob = await res.blob();
                if (!this.__audio) this.__audio = new Audio();
                if (this.__src) URL.revokeObjectURL(this.__src);
                this.__src = URL.createObjectURL(blob);
                this.__audio.src = this.__src;
                await this.__audio.play();
            } catch (e) {
                ElementPlus.ElMessage.error('试听失败：' + e.message);
            } finally {
                this.previewing = false;
            }
        },
        previewPreset(p) {
            const emo = String(p.emotions || '').split(/[,，;；]/).map(s => s.trim()).filter(Boolean)[0] || '';
            if (!emo) {
                ElementPlus.ElMessage.info('这条预设还没配 emotions，试听会走默认参考音频；想听它本尊先给它加个情绪标签');
            }
            this.preview(emo);
        },
        /* 预设池编辑：解析 cfg 字符串到工作副本，应用时过滤掉没路径的行再 stringify 回写。
         * 回写只动表单（cfg.ttsLocalPresets），仍需右上角「保存并应用」才落盘+热生效。 */
        startEdit() {
            let rows = [];
            try {
                const raw = JSON.parse(YYState.cfg.ttsLocalPresets || '[]');
                if (Array.isArray(raw)) rows = raw;
            } catch (e) { /* 坏 JSON 就从空白开始编 */ }
            this.editRows = rows.map(p => ({
                name: (p && p.name) || '', voice: (p && p.voice) || '',
                prompt: (p && p.prompt) || '', emotions: (p && p.emotions) || ''
            }));
            if (!this.editRows.length) this.editRows.push({ name: '', voice: '', prompt: '', emotions: '' });
            this.editing = true;
        },
        saveEdit() {
            const rows = (this.editRows || [])
                .filter(p => p.voice && p.voice.trim())
                .map(p => ({
                    name: (p.name || '').trim(), voice: p.voice.trim(),
                    prompt: (p.prompt || '').trim(), emotions: (p.emotions || '').trim()
                }));
            YYState.cfg.ttsLocalPresets = JSON.stringify(rows);
            this.editing = false;
            ElementPlus.ElMessage.success('预设池已更新（' + rows.length + ' 条），点右上角「保存并应用」后生效');
        },
        /* 预设池体检：解析 + 参考音频文件存在性 + 未映射情绪清单（后端 /api/admin/tts/presets/check） */
        async checkPresets() {
            this.checking = true;
            try {
                const res = await adminFetch('/api/admin/tts/presets/check');
                const d = await res.json();
                if (!d.success) throw new Error(d.msg || ('HTTP ' + res.status));
                this.checkRows = d;
                this.checkDlg = true;
            } catch (e) {
                ElementPlus.ElMessage.error('体检失败：' + e.message);
            } finally {
                this.checking = false;
            }
        }
    },
    template: `
      <div class="yy-card">
        <yy-form :fields="[{ k: 'ttsMode', l: 'TTS 引擎模式', t: 'select', h: '切模式会只显示对应引擎要填的项，已填的值不会丢', o: [
          { v: 'cloud', l: 'cloud —— 云端聚合 API' },
          { v: 'local', l: 'local —— 本地 Gradio / GPT-SoVITS' },
          { v: 'preset', l: 'preset —— 按情绪映射音色/语速/音调' }
        ] }]"/>
        <div v-if="modeInferred" class="yy-hint" style="margin-top:-8px;">
          ⚠️ 配置里原本没设置 ttsMode——已按你填的配置预填为「{{ mode }}」，点右上角「保存并应用」后正式生效
        </div>
      </div>
      <div class="yy-card" v-if="mode === 'local' && (presets.length || true)">
        <div class="yy-card-title">⚡ 音色快捷切换
          <el-button size="small" style="margin-left:10px;" @click="editing ? editing = false : startEdit()">{{ editing ? '✖ 收起编辑' : '✏️ 编辑预设池' }}</el-button>
          <el-button size="small" :loading="checking" @click="checkPresets">🔍 体检</el-button>
        </div>
        <el-select v-if="presets.length" v-model="chosenPreset" placeholder="选一个预设音色，自动填好参考音频与台词" style="width:100%" @change="applyPreset" clearable>
          <el-option v-for="p in presets" :key="p.name" :label="p.name" :value="p.name"/>
        </el-select>
        <div v-if="presets.length" style="display:flex;flex-wrap:wrap;gap:8px;margin-top:10px;">
          <el-tag v-for="p in presets" :key="'pv-' + p.name" effect="plain" size="large"
                  style="cursor:pointer;" @click="previewPreset(p)">
            {{ p.name }}
            <el-tag v-if="p.emotions" size="small" type="warning" style="margin-left:4px;">{{ p.emotions }}</el-tag>
            <span style="margin-left:6px;color:var(--yy-blue);">{{ previewing ? '⏳' : '▶' }}</span>
          </el-tag>
        </div>
        <div v-if="editing" style="margin-top:12px;border-top:1px dashed var(--yy-border);padding-top:10px;">
          <div v-for="(row, i) in editRows" :key="'er-' + i"
               style="display:flex;gap:6px;align-items:flex-start;margin-bottom:8px;flex-wrap:wrap;">
            <el-input v-model="row.name" placeholder="名称" style="width:150px;flex-shrink:0;"/>
            <el-input v-model="row.voice" placeholder="参考音频绝对路径（必填）" style="flex:1;min-width:260px;"/>
            <el-input v-model="row.emotions" placeholder="emotions" style="width:170px;flex-shrink:0;"/>
            <el-button size="small" type="danger" plain @click="editRows.splice(i,1)">删</el-button>
            <el-input v-model="row.prompt" placeholder="参考音频里说的原话（prompt_text）" style="width:100%;"/>
          </div>
          <div style="display:flex;gap:8px;">
            <el-button size="small" @click="editRows.push({ name:'', voice:'', prompt:'', emotions:'' })">➕ 加一条</el-button>
            <el-button size="small" type="primary" @click="saveEdit">✔ 应用到表单</el-button>
            <span class="yy-hint" style="align-self:center;">emotions 留空 = 不参与情绪匹配（只是快捷切换候选）；保存后可点上方标签试听</span>
          </div>
        </div>
        <div class="yy-hint" style="margin-top:10px;">
          点预设标签 = 用该预设的第一个情绪试听（听到的就是聊天里情绪命中后的效果）。试听走<b>已保存</b>的配置，
          改完表单先点右上角「保存并应用」。<br>
          预设存于 bot-config.json 的 ttsLocalPresets（字符串化 JSON 数组，每项 {name, voice, prompt, emotions}）。<br>
          💡 <b>情绪自动换音频</b>：给预设加 <code>"emotions":"happy,veryhappy"</code>（逗号分隔，大小写随意），
          回复带对应情绪标签时自动改用这条参考音频和台词；没命中的情绪仍走上方默认参考音频（ttsLocalVoice）。
        </div>
      </div>
      <div class="yy-card" v-if="mode === 'cloud'">
        <div class="yy-card-title">☁️ 云端引擎配置</div>
        <yy-form :fields="cloudFields"/>
      </div>
      <div class="yy-card" v-if="mode === 'local'">
        <div class="yy-card-title">🔊 本地引擎配置（GPT-SoVITS）
          <el-button size="small" type="primary" plain style="margin-left:10px;" :loading="previewing" @click="preview('')">▶️ 试听默认音色</el-button>
        </div>
        <el-input v-model="previewText" placeholder="试听台词（留空用默认人设句）" style="margin-bottom:10px;" maxlength="200" clearable/>
        <yy-form :fields="localFields"/>
        <div class="yy-hint">试听走已保存的配置与参考音频；引擎（9880）没启动或参考音频路径无效会报错</div>
      </div>
      <div class="yy-card" v-if="mode === 'preset'">
        <div class="yy-card-title">🎭 情绪预设配置</div>
        <yy-form :fields="presetFields"/>
        <div class="yy-hint">提示：preset 需要委派目标引擎也已配置好才能出声</div>
      </div>
      <el-dialog v-model="checkDlg" title="🔍 预设池体检" width="540px">
        <div v-if="checkRows">
          <div class="yy-hint" style="margin-bottom:8px;">
            默认参考音频（ttsLocalVoice）：{{ checkRows.defaultVoiceExists === null ? '远程路径（由本机 TTS 服务解析，不在服务器校验）' : (checkRows.defaultVoiceExists ? '✅ 文件存在' : '❌ 文件不存在（本机路径写错？）') }}
          </div>
          <div v-for="it in checkRows.items" :key="'ck-' + it.name" style="display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin:6px 0;">
            <el-tag :type="it.exists === null ? 'info' : (it.exists ? 'success' : 'danger')" size="small">{{ it.exists === null ? '远程路径' : (it.exists ? '✅' : '❌ 缺文件') }}</el-tag>
            <b style="width:170px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">{{ it.name }}</b>
            <el-tag v-if="it.emotions && it.emotions.length" size="small" type="warning">{{ it.emotions.join(', ') }}</el-tag>
            <el-tag v-if="it.promptBlank" size="small" type="info">台词空 → 走默认台词</el-tag>
          </div>
          <div v-if="!checkRows.items.length" class="yy-hint">预设池是空的——点「✏️ 编辑预设池」加第一条吧</div>
          <div style="margin-top:12px;">
            未映射情绪：<el-tag v-for="e in checkRows.unmappedEmotions" :key="'um-' + e" size="small" style="margin:0 4px 4px 0;">{{ e }}</el-tag>
            <div class="yy-hint" style="margin-top:4px;">未映射的情绪走默认参考音频；新参考音频录好后给它加 emotions 映射即可</div>
          </div>
        </div>
      </el-dialog>`,
    data() {
        return { cloudFields: VOICE_CLOUD, localFields: VOICE_LOCAL, presetFields: VOICE_PRESET, chosenPreset: '', previewing: false, previewText: '', editing: false, editRows: [], checking: false, checkDlg: false, checkRows: null };
    }
};

window.YYPages.pet = simplePage([
    SW('petEnabled', '桌宠推送开关', 'true', '关闭时桌宠无法连接 /ws/pet，聊天功能不受影响'),
    SW('petScreenWatchEnabled', '桌宠自动偷看屏幕', 'false', '默认关；开启后每 N 分钟截图给视觉模型吐槽，截图会上传云端'),
    ST('petScreenWatchIntervalMinutes', '自动偷看间隔(分钟)', 1, 120, '默认 10', 1, 10),
    ST('petScreenMinIntervalSeconds', '最小吐槽间隔(秒)', 10, 1200, '默认 120，手动可越过', 10, 120),
    ST('petScreenDailyLimit', '每日偷看上限(次)', 0, 200, '默认 30', 1, 30)
]);

window.YYPages.zone = simplePage([
    SW('qzoneEnabled', '说说/朋友圈总开关', 'true', '关闭时定时任务、聊天自决、主人指令全部短路'),
    ST('qzoneDailyLimit', '自决发表日上限(条)', 0, 50, '默认 1；定时任务 + 聊天中自决共用，主人指令不受限', 1, 1),
    { sep: true, title: '🌅 早晚问候（锚点附近随机，不是固定整点）' },
    SW('greetingEnabled', '早晚问候开关', 'false', '关闭后不再发送定时问候'),
    F('greetingTargets', '问候目标', 'friend:100000000 或 group:12345'),
    TA('greetingSchedule', '问候锚点与兜底文案', '09:00=早安呀|23:00=晚安', '格式 HH:mm=文案；实际发送时间每天在锚点 ±60 分钟内随机，文案优先按人设现生成，这里是模型失败时的兜底'),
]);

window.YYPages.imagegen = simplePage([
    SW('imageGenEnabled', '实时生图总开关', 'false', '关闭时 [img:selfie] 用静态库存图、[meme] 不生效；ComfyUI 没启动时即使开着也会自动降级'),
    F('comfyuiUrl', 'ComfyUI API 地址', 'http://127.0.0.1:8188', '默认 8188；重启后端口可能落到 9188，以实际为准'),
    F('comfyuiDir', 'ComfyUI 工作目录 (main.py 所在)', '如 <LOCAL_PATH>\\comfyUI\\ComfyUI-v3.2\\ComfyUI', '崩溃自愈拉起用，留空=不自愈'),
    SW('comfyuiAutostart', 'ComfyUI 崩溃自愈', '生图连不上时自动拉起 ComfyUI（2 分钟冷却）；服务器部署建议关'),
    F('imageWorkflowDir', '工作流模板目录', './data/workflows', '内含 selfie.json / meme.json，改模板无需改代码'),
    ST('imageGenTimeoutMs', '生图超时(毫秒)', 10000, 600000, '低显存出图约 60s；超时自动回退库存图，默认 150000', 5000, 150000)
]);

window.YYPages.media = simplePage([
    SW('mediaEnabled', '媒体通道总开关', 'false', '关闭时 /ws/media 拒绝连接、摘要转述整体短路'),
    F('mediaAgentToken', 'agent 鉴权 Token', '<MEDIA_AGENT_TOKEN>', '与 media-agent config.json 的 token 一致；留空=不校验仅限同机调试'),
    F('mediaMasterDouyinId', '主人抖音号 sec_uid', 'MS4wLjABAAAA...', '主动分享/@ 的目标；留空=不主动发'),
    F('mediaDmWhitelist', '私信回复白名单', '留空=只回主人号', '逗号分隔 sec_uid；安全红线，绝不回陌生人'),
    SL('mediaFeedStartHour', '观看时段-起（时）', 0, 23, '起>止=跨零点；起=止=全天放开，默认 10', 1, 10),
    SL('mediaFeedEndHour', '观看时段-止（时）', 0, 23, '默认 23', 1, 23),
    SL('mediaWatchDailyMinutes', '每日观看分钟配额', 0, 360, '按真实观看秒数计，重启不清零；0=今日不看，默认 60', 10, 60),
    ST('mediaWatchDailyCount', '每日观看条数配额(条)', 0, 500, '三把闸之三：时段+时长+条数；0=今日不看，默认 30', 1, 30),
    ST('mediaShareDailyLimit', '每日分享配额(次)', 0, 50, 'bot 侧闸门，0=禁用分享，默认 5', 1, 5),
    ST('mediaShareIntervalMinutes', '分享最小间隔(分钟)', 0, 240, '默认 30', 5, 30),
    ST('mediaCommentDailyLimit', '每日评论配额(次)', 0, 50, 'P3 评论功能预留闸门，默认 0（禁用）', 1, 0),
    ST('mediaReadDelayMinSec', '已读拟人化延迟-最小(秒)', 0, 120, '治"秒已读"，默认 4', 1, 4),
    ST('mediaReadDelayMaxSec', '已读拟人化延迟-最大(秒)', 0, 120, '默认 12', 1, 12),
    F('mediaSkipKeywords', '内容闸-跳过关键词', '如：擦边,带货,营销号,卖惨', '逗号分隔；标题/文案命中就快滑——不抽帧不占配额不进记忆'),
    ST('mediaWatchMinDurationSec', '内容闸-最短时长(秒)', 0, 120, '短于该值视为垃圾快滑；0=不按时长筛，默认 8', 1, 8)
]);

/* 微信页：配置 + 扫码登录流程（字段表同样在定义期 collect） */
const WX_BASE = collect([
    SW('wechatEnabled', '微信通道开关', 'false', '关闭时轮询/发送/朋友圈全部短路'),
    F('wechatApiUrl', 'WeChatPadPro 服务地址', 'http://127.0.0.1:38849', 'Docker 默认映射 38849；收消息走轮询，无需回调地址'),
    R(
        F('wechatAdminKey', '管理密钥 (adminKey)', 'WeChatPadPro 管理密钥'),
        F('wechatToken', '设备 Token', '留空自动生成')
    )
]);
const WX_IDS = collect([
    R(
        F('wechatSelfWxid', 'bot 自己的 wxid', '登录成功自动回填'),
        F('wechatMasterWxid', '主人的 wxid', '微信侧指令只认它')
    )
]);
window.YYPages.wechat = {
    data() {
        return {
            base: WX_BASE,
            ids: WX_IDS,
            qrShow: false, qrSrc: '', qrLink: '', status: '', polling: null
        };
    },
    unmounted() { if (this.polling) { clearInterval(this.polling); this.polling = null; } },
    methods: {
        loginStart() {
            this.status = '正在获取二维码…';
            this.qrShow = false; this.qrLink = '';
            adminFetch('/api/wechat/login/start', { method: 'POST' })
                .then(res => res.json()).then(data => {
                    if (!data.success) { this.status = '❌ ' + (data.msg || '获取失败'); return; }
                    if (data.token) YYState.cfg.wechatToken = data.token;
                    if (data.selfWxid) YYState.cfg.wechatSelfWxid = data.selfWxid;
                    const b64 = data.qrBase64 || '', url = data.qrUrl || '';
                    if (b64) {
                        this.qrSrc = b64.startsWith('data:') ? b64 : 'data:image/jpg;base64,' + b64;
                        this.qrShow = true;
                    } else if (url) {
                        this.qrSrc = url; this.qrLink = url; this.qrShow = true;
                    }
                    this.status = '📱 请用手机微信扫码，并一定在手机上点【确认登录】！（每 3 秒自动查询，二维码约 4 分钟有效）';
                    if (this.polling) clearInterval(this.polling);
                    this.polling = setInterval(this.loginCheck, 3000);
                })
                .catch(e => { this.status = '❌ 请求失败：' + e; });
        },
        loginCheck() {
            adminFetch('/api/wechat/login/check', { method: 'POST' })
                .then(res => res.json()).then(data => {
                    if (!data.success) return;
                    if (data.selfWxid) YYState.cfg.wechatSelfWxid = data.selfWxid;
                    if (data.verified === true || data.code === 300) {
                        clearInterval(this.polling); this.polling = null;
                    }
                    this.status = data.msg || '';
                }).catch(() => {});
        }
    },
    template: `
      <div class="yy-card">
        <div class="yy-card-title">💬 常规配置</div>
        <yy-form :fields="base"/>
      </div>
      <div class="yy-card">
        <div class="yy-card-title">📲 微信登录（扫码）</div>
        <div class="yy-hint" style="margin-bottom:10px;">先保存配置再点获取二维码，手机微信扫码后一定要在手机上点确认</div>
        <el-button type="primary" plain @click="loginStart">获取登录二维码</el-button>
        <div v-if="status" class="yy-hint" style="margin-top:10px;">{{ status }}</div>
        <img v-if="qrShow" :src="qrSrc" style="margin-top:10px;max-width:220px;border-radius:8px;display:block;">
        <a v-if="qrLink && !qrShow" :href="qrLink" target="_blank"
           style="color:var(--yy-blue);font-size:13px;">点此打开二维码图片（图片加载失败时备用）</a>
      </div>
      <div class="yy-card">
        <div class="yy-card-title">🪪 微信身份</div>
        <yy-form :fields="ids"/>
      </div>`
};

/* 趣味小指令页（§15，2026-11-06）：今日运势 + 今天吃什么 + 骰子/猜拳 */
window.YYPages.fun = simplePage([
    SW('fortuneEnabled', '趣味指令总开关', 'false', '管今日运势/今天吃什么/掷骰子/石头剪刀布；关闭时这些消息不消费、自然走 AI 聊天回复'),
    TA('foodList', '「今天吃什么」候选名单', '麻辣烫,火锅,拉面,饺子', '逗号/顿号/分号分隔；留空=指令不触发自然回落 AI；同人同天答案恒定，"换一个"重摇换一家'),
    { sep: true, title: '📖 回忆杀（时光回忆，§16）' },
    SW('flashbackEnabled', '回忆杀开关', 'false', '开启后"回忆杀/那年今日/时光机"从历史聊天挖 N 天前的旧消息'),
    TA('flashbackDays', '回看天数列表', '30,100,365', '逗号分隔的"N 天前"；留空=指令不触发自然回落 AI；同天同人结果恒定'),
    R(
        ST('flashbackMaxPick', '最多挑几条', 1, 10, '每次回忆杀展示的旧消息条数'),
        ST('flashbackMinLength', '最短长度', 1, 500, '比这短的消息不入选'),
        ST('flashbackMaxLength', '最长长度', 1, 500, '比这长的消息不入选')
    )
]);

/* RAG 知识库页：bot 侧开关 + 检索参数 + 重排/召回模式（per-request 传给 RAG 服务） */
const RAG_FIELDS = collect([
    SW('ragEnabled', 'RAG 总开关', 'false', '关闭后 bot 完全不调知识库，所有消息走普通对话'),
    F('ragBaseUrl', 'RAG 服务地址', 'http://127.0.0.1:8100', '本机全本地部署走 Tailscale；留空=不启用'),
    P('ragToken', 'RAG 鉴权 Token', 'dev-token', '与 RAG 服务 .env.b 的 RAG_TOKEN 一致'),
    ST('ragTimeoutMs', '检索超时 (ms)', 200, 10000, '超时算失败，计入熔断；默认 2500', 100, 2500),
    ST('ragTopK', '返回条数', 1, 20, '注入 system 的知识库 chunk 数；默认 5', 1, 5),
    ST('ragMaxChars', '上下文最大字符', 200, 4000, '注入 system 的总字符上限；默认 1500', 100, 1500),
    ST('ragCircuitFailures', '熔断阈值 (次)', 1, 20, '连续失败 N 次后熔断；默认 3', 1, 3),
    ST('ragCircuitCooldownMs', '熔断冷却 (ms)', 1000, 600000, '熔断持续时间；默认 60000', 1000, 60000),
    { sep: true, title: '🧠 检索模式（per-request 传给 RAG 服务）' },
    S('ragRerank', '重排开关', [
        { v: 'default', l: 'default — 用 RAG 服务端配置' },
        { v: 'on', l: 'on — 强制开重排' },
        { v: 'off', l: 'off — 强制关重排（省 ~1s 延迟）' }
    ], '重排提升排序质量但加 ~800ms 延迟；生产建议 off', 'default'),
    S('ragRecallMode', '召回模式', [
        { v: 'both', l: 'both — 向量 + FTS 双路（默认）' },
        { v: 'vector', l: 'vector — 只向量路' },
        { v: 'fts', l: 'fts — 只词面路' }
    ], 'FTS 在精确串查询（IP/端口/配置键）上有不可替代价值', 'both')
]);

window.YYPages.rag = simplePage(RAG_FIELDS);
