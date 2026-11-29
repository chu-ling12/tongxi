// Optional UI regression: JAVA_HOME + Playwright (PLAYWRIGHT_MODULE may point to its package).
// Uses a temporary home and a local fake model only; never consumes real API credits.
const assert = require('node:assert/strict');
const http = require('node:http');
const https = require('node:https');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn, execFileSync } = require('node:child_process');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');

(async () => {
  const home = fs.mkdtempSync(path.join(process.env.TONGXI_QA_HOME || os.tmpdir(), 'tongxi-settings-ui-'));
  const javaHome = process.env.JAVA_HOME || path.resolve(__dirname, '../.tools/jdk21');
  const store = path.join(home, 'mock.p12');
  const hosts = path.join(home, 'hosts');
  fs.writeFileSync(hosts, '127.0.0.1 api.portable.test\n');
  execFileSync(path.join(javaHome, 'bin/keytool.exe'), ['-genkeypair', '-alias', 'mock', '-keyalg', 'RSA', '-keysize', '2048',
    '-validity', '2', '-dname', 'CN=api.portable.test', '-ext', 'SAN=dns:api.portable.test', '-storetype', 'PKCS12',
    '-keystore', store, '-storepass', 'test-only-password', '-noprompt'], { windowsHide: true, stdio: 'pipe' });
  const requests = [];
  let fail = false, browser, app;
  const model = https.createServer({ pfx: fs.readFileSync(store), passphrase: 'test-only-password' }, async (req, res) => {
    let text = ''; for await (const chunk of req) text += chunk;
    requests.push({ auth: req.headers.authorization, payload: JSON.parse(text) });
    res.writeHead(fail ? 401 : 200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(fail ? { error: 'fake unauthorized' } : {
      choices: [{ message: { content: `这是模拟接口实时生成的角色观点，建议明确错峰安排、试行范围和责任人。请求编号${requests.length}。` } }],
      usage: { total_tokens: 20 }
    }));
  });
  await new Promise(resolve => model.listen(0, '127.0.0.1', resolve));
  const reservation = http.createServer();
  await new Promise(resolve => reservation.listen(0, '127.0.0.1', resolve));
  const port = reservation.address().port;
  await new Promise(resolve => reservation.close(resolve));
  const base = `http://127.0.0.1:${port}`;
  const env = { ...process.env };
  for (const key of Object.keys(env)) if (/^(LLM_|DATABASE_URL$|JDBC_URL$|DB_USER$|DB_PASSWORD$|REDIS_URL$|TONGXI_ENV_FILE$|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)/.test(key)) delete env[key];
  Object.assign(env, { HOST: '127.0.0.1', PORT: String(port), LLM_MODE: 'ai', RATE_LIMIT_MS: '0' });
  const log = fs.openSync(path.join(home, 'java.log'), 'a');
  const java = path.join(javaHome, 'bin', 'java.exe');
  try {
    app = spawn(java, [`-Dtongxi.home=${home}`, `-Djdk.net.hosts.file=${hosts}`, `-Djavax.net.ssl.trustStore=${store}`,
      '-Djavax.net.ssl.trustStorePassword=test-only-password', '-Dfile.encoding=UTF-8', '-jar', path.resolve(__dirname, '../app/tongxi-web.jar')], { cwd: home, env, windowsHide: true, stdio: ['ignore', log, log] });
    let ready = false;
    for (let i = 0; i < 120; i++) {
      if (app.exitCode !== null) throw Error(`Java exited; logs: ${home}`);
      try { ready = (await fetch(`${base}/api/health`)).ok; } catch {}
      if (ready) break;
      await new Promise(resolve => setTimeout(resolve, 250));
    }
    assert.ok(ready, 'Java ready');
    browser = await chromium.launch({ headless: true, ...(process.env.BROWSER_EXECUTABLE ? { executablePath: process.env.BROWSER_EXECUTABLE } : {}) });
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    await page.goto(base);
    await page.locator('.topic-card').first().waitFor();
    assert.match(await page.locator('#mode-notice').innerText(), /密钥/);
    await page.locator('#view-home .settings-open').click();
    await page.waitForFunction(() => document.querySelector('#setting-base').value !== '');
    const fakeBase = `https://api.portable.test:${model.address().port}/v1`;
    await page.locator('#setting-base').fill(fakeBase);
    await page.locator('#setting-key').fill('fake-first-ui-key');
    await page.locator('#settings-test').click();
    await page.locator('#settings-result').filter({ hasText: '连接成功' }).waitFor();
    assert.equal(requests.at(-1).auth, 'Bearer fake-first-ui-key');
    assert.equal(await page.locator('#setting-key').inputValue(), '');
    const settings = await (await fetch(`${base}/api/settings`)).text();
    assert.ok(!settings.includes('fake-first-ui-key'));
    await page.screenshot({ path: path.join(home, 'settings-desktop.png'), fullPage: true });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'No mobile horizontal overflow');
    await page.screenshot({ path: path.join(home, 'settings-mobile.png'), fullPage: true });
    await page.setViewportSize({ width: 1440, height: 1000 });
    await page.locator('#setting-key').fill('fake-second-ui-key');
    await page.locator('#settings-test').click();
    await page.locator('#settings-result').filter({ hasText: '连接成功' }).waitFor();
    assert.equal(requests.at(-1).auth, 'Bearer fake-second-ui-key');
    await page.locator('#settings-back').click();
    await page.locator('.topic-card').first().click();
    await page.locator('#view-play.active').waitFor();
    assert.ok((await page.locator('#chat').innerText()).includes('云端 AI 生成'));
    assert.equal(requests.at(-1).payload.model, 'deepseek-flash');
    await page.locator('#input').fill('陈默，你怎么看错峰的执行成本？');
    fail = true;
    await page.locator('#btn-send').click();
    await page.locator('#generation-notice').filter({ hasText: '你的发言已保存' }).waitFor();
    assert.equal(await page.locator('#chat .msg.user').count(), 1);
    await page.locator('#view-play .settings-open').click();
    await page.locator('#setting-key-status').filter({ hasText: '已保存在本机浏览器' }).waitFor();
    fail = false;
    await page.locator('#settings-back').click();
    await page.locator('#btn-pass').click();
    await page.waitForFunction(() => !document.querySelector('#btn-pass').disabled);
    assert.equal(await page.locator('#generation-notice').innerText(), '');
    assert.ok(!(await page.locator('#chat').innerText()).includes('离线预设台词'));
    await page.screenshot({ path: path.join(home, 'ai-dialogue.png'), fullPage: true });
    await page.locator('#view-play .settings-open').click();
    await page.locator('#setting-clear-key').check();
    await page.locator('#setting-mode').selectOption('demo');
    await page.locator('#settings-save').click();
    await page.locator('#settings-result').filter({ hasText: '已切换到离线演示' }).waitFor();
    assert.match(await page.locator('#setting-key-status').innerText(), /未填写/);
    await page.locator('#settings-back').click();
    const callsBeforeDemo = requests.length;
    await page.locator('#btn-pass').click();
    await page.waitForFunction(() => !document.querySelector('#btn-pass').disabled);
    assert.equal(requests.length, callsBeforeDemo);
    assert.ok((await page.locator('#chat').innerText()).includes('离线预设台词'));
    await page.locator('#btn-end').click();
    await page.locator('#view-review.active').waitFor();
    await page.locator('#btn-again').click();
    await page.locator('#view-play.active').waitFor();
    assert.equal(await page.locator('#btn-send').isEnabled(), true, 'Replay input remains enabled');
    await page.locator('#btn-end').click();
    await page.locator('#view-review.active').waitFor();
    await page.locator('#btn-home').click();
    await page.locator('.topic-card').first().waitFor();
    await page.locator('#custom-open').click();
    await page.locator('#custom-title').fill('社区共享书屋如何运营？');
    await page.locator('#custom-brief').fill('社区活动室空闲，希望改造成共享书屋。');
    await page.locator('#custom-task').fill('给出三个月内的试点方案与衡量指标。');
    await page.locator('#custom-options summary').click();
    await page.locator('[data-preset="quick"]').click();
    assert.equal(await page.locator('#custom-minutes').inputValue(), '10');
    assert.equal(await page.locator('#custom-rounds').inputValue(), '8');
    await page.locator('[data-preset="deep"]').click();
    assert.equal(await page.locator('#custom-rounds').inputValue(), '24');
    await page.locator('[data-preset="standard"]').click();
    assert.equal(await page.locator('#custom-rounds').inputValue(), '16');
    await page.locator('#custom-rounds').fill('4');
    await page.locator('#custom-minutes').fill('15');
    await page.locator('#custom-first').selectOption('analyst');
    await page.locator('#custom-player').fill('小王');
    await page.locator('#custom-context').fill('预算123456元；服务500人；可用房间2间。');
    await page.locator('#custom-keywords').fill('书屋，运维责任，预算');
    await page.locator('#custom-framework').fill('需求与运维双维度');
    await page.screenshot({ path: path.join(home, 'custom-desktop.png'), fullPage: true });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Custom form fits mobile');
    await page.screenshot({ path: path.join(home, 'custom-mobile.png'), fullPage: true });
    await page.setViewportSize({ width: 1440, height: 1000 });
    await page.locator('#view-custom .settings-open').click();
    await page.locator('#setting-mode').selectOption('ai');
    await page.locator('#setting-key-status').filter({ hasText: '未填写' }).waitFor();
    await page.locator('#setting-key').fill('fake-custom-ui-key');
    await page.locator('#settings-save').click();
    await page.locator('#settings-result').filter({ hasText: '已保存在本机浏览器' }).waitFor();
    await page.locator('#settings-back').click();
    assert.equal(await page.locator('#custom-title').inputValue(), '社区共享书屋如何运营？');
    await page.locator('#custom-start').click();
    await page.locator('#view-play.active').waitFor();
    assert.equal(await page.locator('#play-title').innerText(), '社区共享书屋如何运营？');
    assert.match(await page.locator('#play-sub').innerText(), /4 轮/);
    assert.match(await page.locator('#chat').innerText(), /预算123456元/);
    const customSession = await page.evaluate(() => S.sessionId);
    const customData = await (await fetch(`${base}/api/session/${customSession}`)).json();
    assert.equal(customData.turns[1].speaker, 'analyst');
    assert.equal(customData.topic.player, '小王');
    assert.match(JSON.stringify(requests.at(-1).payload), /预算123456元/);
    assert.match(JSON.stringify(requests.at(-1).payload), /需求与运维双维度/);
    await page.locator('#btn-pass').click();
    await page.waitForFunction(() => !document.querySelector('#btn-pass').disabled);
    await page.locator('#btn-pass').click();
    await page.locator('#view-review.active').waitFor();
    assert.match(await page.locator('#review-wrap').innerText(), /社区共享书屋如何运营/);
    await page.locator('#btn-again').click();
    await page.locator('#view-play.active').waitFor();
    assert.equal(await page.locator('#play-title').innerText(), '社区共享书屋如何运营？');
    const replaySession = await page.evaluate(() => S.sessionId);
    assert.notEqual(replaySession, customSession);
    const replayData = await (await fetch(`${base}/api/session/${replaySession}`)).json();
    assert.equal(replayData.state.total_rounds, 4);
    assert.equal(replayData.turns[1].speaker, 'analyst');
    assert.equal(replayData.topic.initial_context, customData.topic.initial_context);
    assert.equal((await (await fetch(`${base}/api/topics`)).json()).topics.length, 6);
    assert.deepEqual(errors, []);
    console.log(`UI SMOKE PASS: settings, key replacement, AI, recovery, demo, custom topic, presets, draft, custom replay, mobile. Artifacts: ${home}`);
  } finally {
    if (browser) await browser.close();
    if (app && app.exitCode === null) { app.kill(); await new Promise(resolve => app.once('exit', resolve)); }
    model.close(); fs.closeSync(log);
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
