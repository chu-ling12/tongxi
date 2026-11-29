// Real-model integration/UI smoke. All browser traffic must remain loopback.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { spawn } = require('node:child_process');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const root = path.resolve(__dirname, '..');
const output = path.join(root, 'target', 'local-qa');
fs.mkdirSync(output, { recursive: true });

(async () => {
  const reservation = http.createServer();
  await new Promise(resolve => reservation.listen(0, '127.0.0.1', resolve));
  const port = reservation.address().port;
  await new Promise(resolve => reservation.close(resolve));
  const base = `http://127.0.0.1:${port}`;
  const env = { ...process.env, LLM_MODE: 'local', HOST: '127.0.0.1', PORT: String(port),
    JDBC_URL: `jdbc:sqlite:${path.join(output, 'smoke-' + Date.now() + '.db')}`, REDIS_URL: '',
    LLM_API_KEY: '', LLM_BASE_URL: 'http://127.0.0.1:1', RATE_LIMIT_MS: '0' };
  delete env.TONGXI_ENV_FILE;
  const portable = process.env.TONGXI_USE_PORTABLE === '1';
  if (portable) Object.assign(env, { JAVA_HOME: 'Z:\\missing-java', PYTHONHOME: 'Z:\\missing-python',
    PYTHONPATH: 'Z:\\missing-python', PATH: 'C:\\Windows\\System32', JAVA_TOOL_OPTIONS: '-invalid-poison-option',
    DATABASE_URL: 'not-a-database', JDBC_URL: 'invalid-jdbc', REDIS_URL: 'invalid-redis',
    LLM_MODE: 'ai', LLM_API_KEY: 'must-not-leak-from-global-environment', LOCAL_PYTHON: 'Z:\\missing.exe' });
  const log = fs.openSync(path.join(output, 'java.log'), 'a');
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', 'java.exe') : 'java';
  const app = portable
    ? spawn('C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass',
      '-File', path.join(root, 'portable.ps1'), '-Mode', 'local', '-Port', String(port), '-NoBrowser'],
      { cwd: root, env, windowsHide: true, stdio: ['ignore', log, log] })
    : spawn(java, [`-Dtongxi.home=${root}`, '-Dfile.encoding=UTF-8', '-jar', path.join(root, 'app/tongxi-web.jar')],
      { cwd: root, env, windowsHide: true, stdio: ['ignore', log, log] });
  let browser;
  const results = { model: 'Qwen3-4B-Instruct-2507-Q4_K_M', timings_ms: {}, turns: [], browser_external_requests: [] };
  try {
    let ready = false;
    for (let i = 0; i < 160; i++) {
      if (app.exitCode !== null) throw Error('Java exited before ready');
      try { ready = (await fetch(base + '/api/health')).ok; } catch {}
      if (ready) break;
      await new Promise(resolve => setTimeout(resolve, 250));
    }
    assert.ok(ready);
    const health = await (await fetch(base + '/api/health')).json();
    assert.equal(health.llm_mode, 'local'); assert.equal(health.llm_enabled, true);
    if (portable) {assert.equal(health.launch_mode, 'local');assert.equal(health.db_backend, 'sqlite');assert.equal(health.cache_backend, 'memory');}
    browser = await chromium.launch({ headless: true, executablePath: process.env.BROWSER_EXECUTABLE });
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    page.setDefaultTimeout(620000);
    const pageErrors = [], secretHeaders = [];
    page.on('pageerror', error => pageErrors.push(error.message));
    await page.route('**/*', async route => {
      const request = route.request();
      const url = new URL(request.url());
      if (url.protocol === 'http:' && url.hostname === '127.0.0.1' && url.port === String(port)) {
        if (request.headers()['x-llm-key']) secretHeaders.push(request.url());
        return route.continue();
      }
      results.browser_external_requests.push(request.url());
      return route.abort();
    });
    await page.goto(base);
    await page.locator('.topic-card').first().waitFor();
    assert.match(await page.locator('#mode-notice').innerText(), /本地 AI 生成/);
    await page.locator('#view-home .settings-open').click();
    assert.equal(await page.locator('#setting-mode').inputValue(), 'local');
    assert.equal(await page.locator('#setting-key').isDisabled(), true);
    assert.equal(await page.locator('#cloud-settings').isHidden(), true);
    await page.locator('#setting-mode').selectOption('ai');
    assert.equal(await page.locator('#setting-key').isDisabled(), false);
    assert.equal(await page.locator('#cloud-settings').isVisible(), true);
    await page.locator('#setting-mode').selectOption('local');
    await page.screenshot({ path: path.join(output, 'settings-desktop.png'), fullPage: true });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.screenshot({ path: path.join(output, 'settings-mobile.png'), fullPage: true });
    await page.setViewportSize({ width: 1440, height: 1000 });
    let start = Date.now();
    await page.locator('#settings-test').click();
    await page.locator('#settings-result').filter({ hasText: '连接成功' }).waitFor();
    results.timings_ms.cold_test = Date.now() - start;
    results.test_reply = await page.locator('#settings-result').innerText();
    console.log('Cold model test passed:', results.timings_ms.cold_test);
    await page.locator('#settings-back').click();
    await page.locator('#custom-open').click();
    await page.locator('#custom-title').fill('社区共享书屋如何运营？');
    await page.locator('#custom-brief').fill('社区闲置活动室希望改造成共享书屋。');
    await page.locator('#custom-task').fill('提出三个月试点方案，明确预算、人员分工和衡量指标。');
    await page.locator('#custom-options summary').click();
    await page.locator('#custom-rounds').fill('4');
    await page.locator('#custom-first').selectOption('analyst');
    await page.locator('#custom-context').fill('预算123456元；服务500人；房间2间；试点3个月。');
    await page.locator('#custom-keywords').fill('书屋，预算，运维');
    start = Date.now();
    await page.locator('#custom-start').click();
    await page.locator('#view-play.active').waitFor();
    results.timings_ms.custom_first_turn = Date.now() - start;
    const sid = await page.evaluate(() => S.sessionId);
    let snapshot = await (await fetch(base + '/api/session/' + sid)).json();
    assert.equal(snapshot.turns[1].speaker, 'analyst');
    assert.equal(snapshot.turns[1].source, 'local_llm');
    assert.match(snapshot.turns[1].text, /书屋|预算|123456|12.3456/);
    await page.screenshot({ path: path.join(output, 'dialogue-first.png'), fullPage: true });
    start = Date.now();
    await page.locator('#input').fill('陈默，请具体说明如何在123456元预算内分配运维费用，不要把额外经费当成既定条件。');
    await page.locator('#btn-send').click();
    await page.waitForFunction(() => !S.busy);
    results.timings_ms.two_turn_reply = Date.now() - start;
    snapshot = await (await fetch(base + '/api/session/' + sid)).json();
    assert.equal(snapshot.state.round, 3);
    const actual = snapshot.turns.filter(turn => turn.source === 'local_llm');
    assert.equal(actual.length, 3);
    assert.equal(actual[1].speaker, 'silent');
    assert.notEqual(actual[0].text, actual[1].text);
    await page.screenshot({ path: path.join(output, 'dialogue-multi.png'), fullPage: true });
    start = Date.now();
    await page.locator('#btn-pass').click();
    await page.locator('#view-review.active').waitFor();
    results.timings_ms.final_turn = Date.now() - start;
    snapshot = await (await fetch(base + '/api/session/' + sid)).json();
    assert.equal(snapshot.state.round, 4);
    assert.equal(snapshot.state.status, 'ended');
    results.turns = snapshot.turns.filter(turn => turn.source === 'local_llm');
    assert.equal(results.turns.length, 4);
    assert.ok(results.turns.every(turn => turn.text.length >= 6 && turn.text.length <= 180));
    assert.ok(results.turns.every(turn => /[。！？!?][”’」』]?$/.test(turn.text)));
    assert.ok(!results.turns.some(turn => /<think>|<\|im_start/.test(turn.text)));
    await page.screenshot({ path: path.join(output, 'review.png'), fullPage: true });
    assert.deepEqual(pageErrors, []);
    assert.deepEqual(secretHeaders, []);
    assert.deepEqual(results.browser_external_requests, []);
    results.ok = true;
    fs.writeFileSync(path.join(output, 'results.json'), JSON.stringify(results, null, 2));
    console.log('REAL LOCAL MODEL UI SMOKE PASS', JSON.stringify(results.timings_ms));
  } finally {
    if (browser) await browser.close();
    if (app.exitCode === null) { app.kill(); await new Promise(resolve => app.once('exit', resolve)); }
    if (portable) {
      let stopped = false;
      for (let i=0;i<80;i++) {
        try { await fetch(base + '/api/health'); } catch { stopped=true;break; }
        await new Promise(resolve=>setTimeout(resolve,250));
      }
      assert.ok(stopped, 'Java must stop after portable launcher exits');
      console.log('PORTABLE LAUNCHER SHUTDOWN PASS');
    }
    fs.closeSync(log);
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
