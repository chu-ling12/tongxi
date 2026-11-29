const API = '';
const S = {
  agents: [], topic: null, sessionId: null,
  busy: false, ended: false, userChars: 0, mentionedSilent: false,
  replayTopic: null,
};

const $ = (id) => document.getElementById(id);
const el = (tag, cls, html) => {
  const n = document.createElement(tag);
  if (cls) n.className = cls;
  if (html !== undefined) n.innerHTML = html;
  return n;
};
const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/* 访问者自己的模型凭证：只存在本机浏览器，随请求头发送，服务端不落盘、不记录 */
let LLM_STORE = 'tongxi.portable.pending';
const LLM = {
  data: { mode: 'local', base: 'https://api.deepseek.com', model: 'deepseek-flash', key: '', timeout: 60 },
  load() {
    try { const raw = localStorage.getItem(LLM_STORE); if (raw) Object.assign(this.data, JSON.parse(raw)); } catch (_) {}
    if (!['local', 'ai', 'demo'].includes(this.data.mode)) this.data.mode = 'local';
    return this.data;
  },
  save(patch) {
    Object.assign(this.data, patch);
    try { localStorage.setItem(LLM_STORE, JSON.stringify(this.data)); } catch (_) {}
  },
  clearKey() {
    this.data.key = '';
    try { localStorage.setItem(LLM_STORE, JSON.stringify(this.data)); } catch (_) {}
  },
  ready() { return this.data.mode !== 'ai' || !!this.data.key; },
  modeHeader() { return { 'X-LLM-Mode': this.data.mode }; },
  /* 只有真正要花模型额度的接口才带密钥，health/history 之类的请求不碰它 */
  keyHeaders() {
    if (this.data.mode !== 'ai' || !this.data.key) return {};
    return { 'X-LLM-Key': this.data.key, 'X-LLM-Base': this.data.base, 'X-LLM-Model': this.data.model };
  },
};
/* 会消耗模型额度的接口：只有这些请求携带密钥 */
const NEEDS_KEY = /^\/api\/(session(\/|$)|settings\/test)/;

function show(view) {
  document.querySelectorAll('.view').forEach((v) => v.classList.remove('active'));
  $(view).classList.add('active');
}

/* 结果提示：内联位置不可见时（例如复盘页开局失败）改用浮层，避免错误被藏起来 */
function toast(message, kind) {
  let box = $('toast-box');
  if (!box) { box = el('div'); box.id = 'toast-box'; document.body.appendChild(box); }
  const item = el('div', 'toast' + (kind ? ' ' + kind : ''));
  item.textContent = message;
  box.appendChild(item);
  setTimeout(() => { item.classList.add('out'); setTimeout(() => item.remove(), 320); }, 7000);
}
function notice(id, message, kind) {
  const node = id ? $(id) : null;
  if (node) node.textContent = message;
  const visible = node && node.closest('.view') && node.closest('.view').classList.contains('active');
  if (!visible) toast(message, kind);
}

/* ---------------- 首页 ---------------- */
async function boot() {
  const initial = await (await fetch('/api/health')).json();
  LLM_STORE = 'tongxi.portable.' + initial.instance_id;
  if (['local', 'ai', 'demo'].includes(initial.llm_mode)) LLM.data.mode = initial.llm_mode;
  LLM.load();
  if (['local', 'ai', 'demo'].includes(initial.launch_mode)) LLM.save({ mode: initial.launch_mode });
  await refreshHealth();
  const data = await apiRequest('/api/topics');
  S.agents = data.agents;
  $('custom-first').innerHTML = '';
  data.agents.forEach(a => { const option = document.createElement('option'); option.value = a.id; option.textContent = `${a.name} · ${a.title}`; $('custom-first').appendChild(option); });

  const strip = $('agents-strip');
  strip.innerHTML = '';
  data.agents.forEach((a) => {
    const c = el('div', 'agent-card');
    c.innerHTML = `
      <div class="agent-top">
        <span class="agent-dot" style="background:${a.color}"></span>
        <span class="agent-name">${esc(a.name)}</span>
        <span class="agent-title">${esc(a.title)}</span>
      </div>
      <div class="agent-flaw">${esc(a.persona)}<br><b>毛病：${esc(a.flaw)}</b></div>`;
    strip.appendChild(c);
  });

  const grid = $('topic-grid');
  grid.innerHTML = '';
  data.topics.forEach((t) => {
    const c = el('div', 'topic-card');
    c.innerHTML = `
      <div class="topic-tag">${esc(t.tag)} · ${t.minutes} 分钟</div>
      <div class="topic-name">${esc(t.title)}</div>
      <div class="topic-brief">${esc(t.brief)}</div>
      <div class="topic-go">进入这场讨论 →</div>`;
    c.onclick = () => startSession(t.id);
    grid.appendChild(c);
  });

  loadHistory();
}

async function apiRequest(path, body, method) {
  const options = { method: method || (body === undefined ? 'GET' : 'POST'), headers: {} };
  Object.assign(options.headers, LLM.modeHeader());
  if (NEEDS_KEY.test(path)) Object.assign(options.headers, LLM.keyHeaders());
  if (body !== undefined) { options.headers['Content-Type'] = 'application/json'; options.body = JSON.stringify(body); }
  if (path.startsWith('/api/settings')) options.headers['X-Tongxi-Settings'] = '1';
  // 模型请求可能排队较久，但也不能无限等待，否则界面会一直停在“生成中”。
  const limit = body === undefined ? 20000 : LLM.data.mode === 'local' ? 620000 : 180000;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), limit);
  try {
    const response = await fetch(API + path, Object.assign(options, { signal: controller.signal }));
    const text = await response.text();
    let data = null;
    if (text) { try { data = JSON.parse(text); } catch (_) { data = null; } }
    if (!response.ok) {
      const detail = data && typeof data.detail === 'string' ? data.detail : `服务返回 ${response.status}，请稍后重试`;
      throw new Error(data && data.trace ? `${detail}（参考编号 ${data.trace}）` : detail);
    }
    if (data === null) throw new Error('服务返回了无法解析的内容，请刷新页面后重试');
    return data;
  } catch (e) {
    if (e.name === 'AbortError') throw new Error('请求超时未收到响应，请稍后重试');
    if (e instanceof TypeError) throw new Error('连接不到本地服务，请确认启动窗口仍然开启');
    throw e;
  } finally { clearTimeout(timer); }
}

async function refreshHealth() {
  try {
    const h = await apiRequest('/api/health');
    S.mode = h.llm_mode;
    S.ready = h.llm_mode === 'ai' ? !!LLM.data.key || h.llm_enabled : h.llm_enabled;
    const mine = LLM.ready();
    $('health-note').textContent =
      `缓存：${h.cache_backend}　数据库：${h.db_backend}　生成模式：${h.llm_mode === 'demo' ? '离线演示（预设台词）' : S.ready ? (LLM.data.key ? LLM.data.model : h.llm_model) + (mine ? '（你的密钥）' : '') : 'AI 模式，待填密钥'}`;
    $('mode-notice').textContent = h.llm_mode === 'demo'
      ? '当前为预设台词演示。要体验真正的 AI 对话，请打开生成设置，选择本地 AI 或云端 API。'
      : S.ready
        ? `云端 API 已配置：${LLM.data.key ? LLM.data.model : h.llm_model}。实际可用性请点击“保存并测试连接”确认。`
        : '请先打开右上角「生成设置」，填入模型密钥。密钥保存在本机浏览器，并由后端转发到你配置的模型服务商。';
    if (h.llm_mode === 'local') {
      $('health-note').textContent = `缓存：${h.cache_backend}　数据库：${h.db_backend}　本地模型：${h.llm_model}`;
      $('mode-notice').textContent = h.llm_enabled
        ? '本地 AI 生成：无需密钥，不调用模型 API，不使用预设台词。首次加载稍慢；场景和对话仅在本机处理。模型数值与事实需人工核对。'
        : `本地 AI 暂不可用：${h.local_detail || '请检查运行环境与完整解压'}。可在生成设置手动选择云端 API 或演示模式。`;
    }
  } catch (e) {
    $('health-note').textContent = '服务未连接';
    $('mode-notice').textContent = '服务未连接，请稍后刷新页面。';
  }
}

/* ---------------- 历史记录 ---------------- */
async function loadHistory() {
  const section = $('history-section');
  if (!section) return;
  try {
    const data = await apiRequest('/api/history?limit=6');
    const items = data.items || [];
    if (!items.length) { section.hidden = true; return; }
    const list = $('history-list');
    list.innerHTML = '';
    items.forEach((it) => {
      const row = el('button', 'history-item');
      row.type = 'button';
      const when = it.ended_at ? new Date(it.ended_at * 1000).toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' }) : '';
      row.innerHTML = `
        <span class="history-title">${esc(it.topic_title || it.topic_id || '未命名场次')}</span>
        <span class="history-meta">${esc(when)} · ${it.rounds || 0} 轮 · ${esc(it.player || '体验者')}</span>
        <span class="history-score">${it.overall} <em>${esc(it.grade || '')}</em></span>`;
      row.onclick = () => openHistory(it.id);
      list.appendChild(row);
    });
    section.hidden = false;
  } catch (e) {
    section.hidden = true;
  }
}

async function openHistory(sid) {
  try {
    const d = await apiRequest(`/api/history/${sid}`);
    if (!d.review) { toast('这场对局还没结束，无法查看复盘'); return; }
    S.topic = d.topic || d.review.topic;
    S.customTopic = null;
    // 从历史打开也要能“再打一局”：内置题用 id，自定义话题用完整快照
    S.replayTopic = S.topic ? (S.topic.custom ? { custom: S.topic } : (S.topic.id ? { id: S.topic.id } : null)) : null;
    renderReview(d.review);
  } catch (e) { toast(e.message); }
}

/* ---------------- 开局 ---------------- */
async function startSession(topicId, customTopic) {
  if (S.busy && !S.ended) return;
  if (S.mode !== 'demo' && !S.ready) { await openSettings(); return; }
  const message = customTopic ? 'custom-result' : 'mode-notice';
  if (customTopic && !$('custom-form').reportValidity()) return;
  setBusy(true);
  notice(message, '正在生成首位角色发言，请稍候…');
  let d;
  try { d = await apiRequest('/api/session', customTopic ? { custom_topic: customTopic } : { topic_id: topicId }); }
  catch (e) { setBusy(false); notice(message, '开局失败：' + e.message); return; }

  S.sessionId = d.session_id;
  S.topic = d.topic;
  S.customTopic = d.topic.custom ? { ...d.topic } : null;
  S.replayTopic = customTopic ? { custom: customTopic } : { id: topicId };
  S.ended = false;
  setBusy(false);
  S.userChars = 0;
  S.mentionedSilent = false;

  $('play-title').textContent = d.topic.title;
  $('play-sub').textContent = `${d.topic.tag} · ${d.state.total_rounds} 轮 · 建议 ${d.topic.minutes} 分钟 · ${d.topic.framework_hint}`;
  $('chat').innerHTML = '';
  $('input').value = '';
  $('generation-notice').textContent = '';
  $(message).textContent = '';

  d.turns.forEach((t) => appendTurn(t, false));
  renderIntent(d.intent);
  renderPoke();
  renderMenu();
  updateClock(d.state);
  updateMini(d.state);

  show('view-play');
  if (d.cache_backend === 'memory') console.info('缓存后端为内存，上云后切换为 Redis');
}

/* ---------------- 渲染一条消息 ---------------- */
function nearBottom(node) {
  return node.scrollHeight - node.scrollTop - node.clientHeight < 140;
}

function appendTurn(t, animate = true) {
  const chat = $('chat');
  const follow = nearBottom(chat);
  const isUser = t.speaker === 'user';
  const wrap = el('div', 'msg' + (isUser ? ' user' : '') + (t.speaker === 'interviewer' ? ' interviewer' : ''));
  if (!animate) wrap.style.animation = 'none';

  const av = el('div', 'avatar', isUser ? '你' : esc((t.name || '?')[0]));
  av.style.background = t.color || '#8C8880';
  av.style.color = isUser ? '#0E1512' : '#131311';

  const body = el('div', 'msg-body');
  const meta = el('div', 'msg-meta');
  meta.innerHTML = isUser
    ? `<span>你</span>`
    : `<span>${esc(t.name)}</span>${t.title ? `<span>${esc(t.title)}</span>` : ''}`;
  if (!isUser && t.category && t.category !== 'opening' && t.category !== 'closing') {
    const b = el('span', 'badge', CATEGORY_LABEL[t.category] || t.category);
    meta.appendChild(b);
    meta.appendChild(el('span', 'badge', t.source === 'local_llm' ? '本地 AI 生成' : t.source === 'llm' ? '云端 AI 生成' : '离线预设台词'));
  }

  const bubble = el('div', 'bubble', esc(t.text));
  body.appendChild(meta);
  body.appendChild(bubble);
  wrap.appendChild(av);
  wrap.appendChild(body);
  chat.appendChild(wrap);
  // 用户往上翻看时不抢滚动位置。
  if (follow || !animate) chat.scrollTop = chat.scrollHeight;
}

const CATEGORY_LABEL = {
  react: '回应你', called: '被点名', push: '推进', challenge: '质疑',
  summary: '收敛', hurry: '催时间', opening: '开场', closing: '结束',
};

function showTyping(name, color) {
  const chat = $('chat');
  const follow = nearBottom(chat);
  const wrap = el('div', 'msg');
  wrap.id = 'typing-row';
  const av = el('div', 'avatar', esc(name[0]));
  av.style.background = color;
  av.style.color = '#131311';
  const body = el('div', 'msg-body');
  body.innerHTML = `<div class="msg-meta"><span>${esc(name)}</span></div>
    <div class="bubble typing"><i></i><i></i><i></i></div>`;
  wrap.appendChild(av);
  wrap.appendChild(body);
  chat.appendChild(wrap);
  if (follow) chat.scrollTop = chat.scrollHeight;
}
function hideTyping() {
  const n = $('typing-row');
  if (n) n.remove();
}

/* ---------------- 意愿分 ---------------- */
function renderIntent(list, animate = true) {
  if (!list || !list.length) return;
  const box = $('intent-list');
  const max = Math.max(...list.map((x) => x.score), 1);
  const first = !box.childElementCount;

  if (first) {
    box.innerHTML = '';
    list.forEach((x) => {
      const agent = S.agents.find((a) => a.id === x.id) || {};
      const item = el('div', 'intent-item');
      item.dataset.id = x.id;
      item.innerHTML = `
        <div class="intent-top">
          <span class="intent-name">${esc(x.name)}</span>
          <span class="intent-title">${esc(x.title)}</span>
          <span class="intent-score">0</span>
        </div>
        <div class="intent-track"><div class="intent-fill" style="background:${agent.color}"></div></div>
        <div class="intent-why"></div>`;
      box.appendChild(item);
    });
  }

  const sorted = [...list].sort((a, b) => b.score - a.score);
  sorted.forEach((x, idx) => {
    const item = box.querySelector(`.intent-item[data-id="${x.id}"]`);
    if (!item) return;
    const pct = Math.max(2, (x.score / max) * 100);
    item.querySelector('.intent-fill').style.width = pct + '%';
    item.querySelector('.intent-score').textContent = x.score.toFixed(1);
    item.querySelector('.intent-why').textContent = idx === 0 && x.score > 0 ? '本轮拿到麦克风' : (x.reasons || []).join(' · ');
    box.appendChild(item); // 按分数重排
  });
}

/* ---------------- 侧栏 ---------------- */
function silentName() {
  const agent = S.agents.find((a) => a.id === 'silent');
  return agent && agent.name ? agent.name : '沉默的那位';
}

function renderPoke() {
  const row = $('poke-row');
  row.innerHTML = '';
  S.agents.forEach((a) => {
    const b = el('button', 'poke', `@${esc(a.name)}`);
    b.onclick = () => {
      const v = $('input').value.trim();
      $('input').value = (v ? v + ' ' : '') + `${a.name}，你怎么看？`;
      $('input').focus();
    };
    row.appendChild(b);
  });
}

function renderMenu() {
  const row = $('menu-row');
  row.innerHTML = '';
  const chips = [];
  if (!S.mentionedSilent) chips.push(`${silentName()}，你怎么看？`);
  chips.push('我建议先定个框架：从三个维度看');
  chips.push('我们时间不多了，把结论收一下');
  chips.forEach((c) => {
    const b = el('button', 'chip', esc(c));
    b.onclick = () => { $('input').value = c; $('input').focus(); };
    row.appendChild(b);
  });
}

function updateClock(state) {
  const pct = Math.round((state.time_ratio || 0) * 100);
  $('clock-val').textContent = pct + '%　剩 ' + state.rounds_left + ' 轮';
  const f = $('clock-fill');
  f.style.width = pct + '%';
  f.classList.toggle('warn', pct >= 70);
}

function updateMini(state) {
  const live = state.live || { user_chars: 0, points: 0, adopted: 0 };
  $('mini-stats').innerHTML = `
    <div class="mini"><div class="mini-k">你的发言字数</div><div class="mini-v">${live.user_chars}</div></div>
    <div class="mini"><div class="mini-k">被接住的观点</div><div class="mini-v">${live.adopted}<small>/ ${live.points}</small></div></div>`;
}

/* ---------------- 交互 ---------------- */
function setBusy(b) {
  S.busy = b;
  ['btn-send', 'btn-pass', 'btn-end'].forEach(id => { const n = $(id); if (n) n.disabled = b; });
  document.querySelectorAll('.settings-open').forEach(n => { n.disabled = b; });
  ['custom-open', 'custom-start', 'custom-back'].forEach(id => { const n = $(id); if (n) n.disabled = b; });
  $('custom-form').querySelectorAll('input,textarea,select,.custom-preset').forEach(n => { n.disabled = b; });
}

async function send() {
  if (S.busy || S.ended) return;
  const text = $('input').value.trim();
  if (!text) return;
  setBusy(true);
  $('generation-notice').textContent = 'AI 正在根据本场讨论生成发言…';
  let d;
  try { d = await apiRequest(`/api/session/${S.sessionId}/say`, { text }); }
  catch (e) { setBusy(false); $('generation-notice').textContent = e.message + '。网络中断时请先查看现有对局再决定是否重发。'; return; }
  $('input').value = '';
  appendTurn({ speaker: 'user', name: '你', text: d.user.text, color: '#4FBF9F' });
  if (d.user.truncated) toast(`发言超过 300 字，已截断到前 300 字参与讨论`, 'warn');
  if ((d.user.analysis.mentions || []).includes('silent')) S.mentionedSilent = true;

  await playAiTurns(d.ai);
  updateClock(d.state);
  updateMini(d.state);
  $('generation-notice').textContent = d.generation_error ? `${d.generation_error}。你的发言已保存；修正设置后点击“让他们继续”，无需重复发送。` : '';

  if (d.ended) {
    if (d.closing) appendTurn(d.closing);
    await sleep(500);
    renderReview(d.review);
  } else {
    setBusy(false);
    renderMenu();
  }
}

async function playAiTurns(list) {
  for (const t of list) {
    showTyping(t.name, t.color);
    await sleep(520);
    hideTyping();
    appendTurn(t);
    renderIntent(t.intent);
    await sleep(180);
  }
}

async function passTurn() {
  if (S.busy || S.ended) return;
  setBusy(true);
  $('generation-notice').textContent = 'AI 正在生成发言…';
  let d;
  try { d = await apiRequest(`/api/session/${S.sessionId}/pass`, {}, 'POST'); }
  catch (e) { setBusy(false); $('generation-notice').textContent = e.message; return; }
  await playAiTurns(d.ai);
  updateClock(d.state);
  updateMini(d.state);
  $('generation-notice').textContent = d.generation_error ? `${d.generation_error}。可调整API设置后继续，不会替换成预设台词。` : '';
  if (d.ended) {
    await sleep(400);
    renderReview(d.review);
  } else {
    setBusy(false);
    renderMenu();
  }
}

async function endGame() {
  if (S.ended) return;
  setBusy(true);
  try { const d = await apiRequest(`/api/session/${S.sessionId}/end`, {}, 'POST'); renderReview(d.review); }
  catch (e) { setBusy(false); $('generation-notice').textContent = e.message; }
}

/* ---------------- 复盘 ---------------- */
const DIM = [
  ['structure', '结构力', '#C9A44C'],
  ['influence', '影响力', '#4FBF9F'],
  ['empathy', '共情力', '#E0714E'],
  ['timing', '时间感', '#5B9BC4'],
  ['resilience', '抗压', '#A489C4'],
];

function renderReview(rv) {
  S.ended = true;
  setBusy(true);
  const m = rv.metrics;
  const w = $('review-wrap');

  const dims = DIM.map(([k, label, color]) => `
    <div class="dim-row">
      <div class="dim-top"><span class="dim-name">${label}</span><span class="dim-val">${rv.scores[k]}</span></div>
      <div class="dim-track"><div class="dim-fill" style="width:${rv.scores[k]}%;background:${color}"></div></div>
    </div>`).join('');

  const metrics = `
    <div class="metric"><div class="metric-k">发言字数占比</div><div class="metric-v">${m.speak_share}%</div></div>
    <div class="metric"><div class="metric-k">被接住的观点</div><div class="metric-v">${m.adopted} / ${m.total_points}</div></div>
    <div class="metric"><div class="metric-k">被多人引用</div><div class="metric-v">${m.multi_adopted}</div></div>
    <div class="metric"><div class="metric-k">${esc(silentName())}发言次数</div><div class="metric-v">${m.silent_count}</div></div>
    <div class="metric"><div class="metric-k">首次提出框架</div><div class="metric-v">${m.first_frame_round ? '第 ' + m.first_frame_round + ' 轮' : '未提出'}</div></div>
    <div class="metric"><div class="metric-k">打断次数</div><div class="metric-v">${m.interrupts}</div></div>`;

  const hl = rv.highlights.map((h) => `
    <div class="hl"><b>${esc(h.type)}</b>${esc(h.text)}</div>`).join('');

  const adv = rv.advice.map((a) => `
    <div class="adv"><h4>${esc(a.title)}</h4><p>${esc(a.body)}</p></div>`).join('');

  const canReplay = !!S.replayTopic;
  w.innerHTML = `
    <div class="rv-top">
      <div class="rv-score">${rv.overall}<span class="rv-grade">${rv.grade}</span></div>
      <div>
        <div class="rv-title">${esc(rv.topic.title)}</div>
        <div class="rv-sub">这一场的复盘 · 所有指标均由确定性算法算出，同一份记录算两次结果一致</div>
      </div>
    </div>
    <div class="rv-grid">
      <div class="rv-card"><h3>能力画像</h3>${dims}</div>
      <div class="rv-card"><h3>关键指标</h3><div class="metric-grid">${metrics}</div></div>
      <div class="rv-card"><h3>关键时刻</h3><div class="hl-list">${hl || '<div class="hl">这一场没有留下特别的关键动作。</div>'}</div></div>
      <div class="rv-card"><h3>如果再来一次</h3><div class="adv-list">${adv}</div></div>
    </div>
    <div class="rv-foot">
      ${canReplay ? '<button class="btn primary" id="btn-again">再打一局</button>' : ''}
      <button class="btn ghost" id="btn-home">换个题目</button>
    </div>`;

  if (canReplay) $('btn-again').onclick = () => startSession(S.replayTopic.id, S.replayTopic.custom);
  $('btn-home').onclick = () => location.reload();
  show('view-review');
  window.scrollTo(0, 0);
}

/* ---------------- 事件绑定 ---------------- */
$('custom-open').onclick = () => { if (!S.busy || S.ended) { $('custom-result').textContent = ''; show('view-custom'); } };
$('custom-back').onclick = () => show('view-home');
$('custom-form').addEventListener('invalid', event => { if ($('custom-options').contains(event.target)) $('custom-options').open = true; }, true);
['custom-minutes', 'custom-rounds'].forEach(id => { $(id).addEventListener('input', () => { $('custom-result').textContent = ''; }); });
document.querySelectorAll('.custom-preset').forEach(button => { button.onclick = () => {
  const values = { quick: [10, 8], standard: [20, 16], deep: [30, 24] }[button.dataset.preset];
  $('custom-minutes').value = values[0]; $('custom-rounds').value = values[1];
  $('custom-result').textContent = `已应用预设：建议 ${values[0]} 分钟，AI 发言 ${values[1]} 轮。`;
}; });
$('custom-form').onsubmit = event => {
  event.preventDefault();
  startSession(null, {
    title: $('custom-title').value.trim(), brief: $('custom-brief').value.trim(), task: $('custom-task').value.trim(),
    initial_context: $('custom-context').value.trim(), key_points: $('custom-keywords').value.split(/[,，、;；\n]+/).map(s => s.trim()).filter(Boolean),
    framework_hint: $('custom-framework').value.trim(), minutes: Number($('custom-minutes').value), total_rounds: Number($('custom-rounds').value),
    first_speaker: $('custom-first').value, player: $('custom-player').value.trim()
  });
};
$('btn-send').onclick = send;
$('btn-pass').onclick = passTurn;
$('btn-end').onclick = endGame;
$('input').addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); }
});

let settingsReturnView = 'view-home';
function applySettings() {
  const d = LLM.load();
  $('setting-mode').value = d.mode;
  $('setting-base').value = d.base;
  $('setting-model').value = d.model;
  $('setting-timeout').value = d.timeout;
  $('setting-key').value = '';
  $('setting-clear-key').checked = false;
  $('setting-key-status').textContent = d.key ? '已保存在本机浏览器' : '未填写';
  updateModeFields();
}
function updateModeFields() {
  const cloud = $('setting-mode').value === 'ai';
  ['setting-base', 'setting-model', 'setting-key', 'setting-clear-key', 'setting-timeout'].forEach(id => { $(id).disabled = !cloud; });
  $('cloud-settings').hidden = !cloud;
  $('local-help').hidden = $('setting-mode').value !== 'local';
}
$('setting-mode').onchange = updateModeFields;
async function openSettings() {
  if (S.busy && !S.ended) return;
  settingsReturnView = document.querySelector('.view.active')?.id || 'view-home';
  applySettings();
  $('settings-result').textContent = '';
  show('view-settings');
}
async function saveSettings(test) {
  const buttons = ['settings-save', 'settings-test', 'settings-deepseek', 'settings-back'];
  buttons.forEach(id => { $(id).disabled = true; });
  $('settings-result').textContent = '正在保存到本机浏览器…';
  try {
    const mode = $('setting-mode').value;
    const base = $('setting-base').value.trim().replace(/\/+$/, '');
    const model = $('setting-model').value.trim();
    const timeout = Math.max(5, Math.min(180, Number($('setting-timeout').value) || 60));
    if (mode === 'ai' && !model) throw new Error('请填写模型名称');
    if (mode === 'ai' && !/^https:\/\//i.test(base))
      throw new Error('接口地址须为 HTTPS 基础地址，不要附加 /chat/completions');
    if ($('setting-clear-key').checked) LLM.clearKey();
    const typed = $('setting-key').value.trim();
    if (typed) LLM.save({ key: typed });
    LLM.save({ mode, base, model, timeout });
    $('setting-key').value = '';
    $('setting-clear-key').checked = false;
    applySettings();
    await refreshHealth();
    $('settings-result').textContent = mode === 'demo'
      ? '已切换到离线演示，角色使用内置台词（不消耗任何密钥）。'
      : mode === 'local' ? '已切换本地 AI：使用本机模型，不调用模型 API，也不回退预设台词。' : LLM.ready() ? '已保存在本机浏览器；生成时由后端转发到模型服务商。' : '已保存基础设置；AI 模式需要填你自己的密钥。';
    if (test) {
      if (!LLM.ready()) { $('settings-result').textContent = '请先填写你自己的 API 密钥，再测试连接。'; return; }
      if (mode === 'demo') { $('settings-result').textContent = '离线演示模式不需要测试连接。'; return; }
      $('settings-result').textContent = '正在请求模型测试连接…';
      const r = await apiRequest('/api/settings/test', {});
      $('settings-result').textContent = r.ok ? `连接成功 · ${r.model} · ${r.latency_ms} ms\n模型回复：${r.reply}` : `测试失败：${r.detail}`;
    }
  } catch (e) { $('settings-result').textContent = e.message; }
  finally { buttons.forEach(id => { $(id).disabled = false; }); }
}
document.querySelectorAll('.settings-open').forEach(button => { button.onclick = openSettings; });
$('settings-back').onclick = () => { $('setting-key').value = ''; show(settingsReturnView); };
$('settings-form').onsubmit = event => { event.preventDefault(); saveSettings(false); };
$('settings-test').onclick = () => { if ($('settings-form').reportValidity()) saveSettings(true); };
$('settings-deepseek').onclick = () => { $('setting-base').value = 'https://api.deepseek.com'; $('setting-model').value = 'deepseek-flash'; $('setting-mode').value = 'ai'; updateModeFields(); $('settings-result').textContent = '已填入 DeepSeek 默认值，请填写密钥后保存。'; };
boot().catch(e => { $('mode-notice').textContent = e.message; });
