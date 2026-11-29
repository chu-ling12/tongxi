// Run from a freshly extracted release. Node + Playwright are developer-only QA tools.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const {spawn} = require('node:child_process');
const {chromium} = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const root = path.resolve(__dirname, '..');
const out = path.join(root, 'target/portable-qa');
fs.mkdirSync(out, {recursive:true});
const delay = ms => new Promise(resolve => setTimeout(resolve,ms));
async function run(mode, browser) {
  const blocker=http.createServer((req,res)=>res.end('other app'));
  await new Promise(resolve=>blocker.listen(0,'127.0.0.1',resolve));
  const preferred=blocker.address().port;
  const env={...process.env, JAVA_HOME:'Z:\\invalid', JAVA_TOOL_OPTIONS:'-bad-global-option',
    LLM_MODE:'local', LLM_API_KEY:'poison-global-key', LOCAL_PYTHON:'Z:\\bad.exe',
    DATABASE_URL:'not-supported', REDIS_URL:'not-supported', SPRING_DATASOURCE_URL:'invalid',
    HTTP_PROXY:'http://127.0.0.1:1', PATH:'C:\\Windows\\System32'};
  const log=fs.openSync(path.join(out,mode+'.log'),'w');
  const app=spawn('C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe',[
    '-NoProfile','-ExecutionPolicy','Bypass','-File',path.join(root,'portable.ps1'),
    '-Mode',mode,'-Port',String(preferred),'-NoBrowser'],{cwd:root,env,windowsHide:true,stdio:['ignore',log,log]});
  let page,base;
  try {
    let health;
    for(let i=0;i<180&&!health;i++) {
      assert.equal(app.exitCode,null,'launcher exited early');
      const text=fs.readFileSync(path.join(out,mode+'.log'),'utf8');
      const match=text.match(/Starting Tongxi at (http:\/\/127\.0\.0\.1:\d+)/);
      if(match) {
        base=match[1];
        try {health=await(await fetch(base+'/api/health')).json();}catch{}
      }
      if(!health)await delay(250);
    }
    assert.ok(health,'health ready');
    assert.notEqual(new URL(base).port,String(preferred),'occupied port must be skipped');
    assert.equal(await(await fetch(`http://127.0.0.1:${preferred}`)).text(),'other app');
    assert.equal(health.launch_mode,mode);assert.equal(health.llm_mode,mode);
    assert.equal(health.local_available,false,'test intentionally hides local weights');
    assert.equal(health.db_backend,'sqlite');assert.equal(health.cache_backend,'memory');
    page=await browser.newPage({viewport:{width:1440,height:1000}});
    const errors=[];page.on('pageerror',e=>errors.push(e.message));
    const secretRequests=[];
    await page.route('**/*',async route=>{
      if(!route.request().url().startsWith(base+'/'))throw Error('unexpected external browser request');
      if(route.request().headers()['x-llm-key'])secretRequests.push(route.request().url());
      return route.continue();
    });
    // Deliberately persist another mode: an explicit launcher must win even when opening settings.
    await page.goto(base);
    await page.locator('.topic-card').first().waitFor();
    await page.evaluate(()=>LLM.save({mode:LLM.data.mode==='local'?'demo':'local'}));
    await page.reload();await page.locator('.topic-card').first().waitFor();
    await page.locator('#view-home .settings-open').click();
    assert.equal(await page.locator('#setting-mode').inputValue(),mode);
    await page.locator('#settings-back').click();
    if(mode==='demo') {
      await page.locator('#custom-open').click();
      await page.locator('#custom-title').fill('便携演示自定义场景');
      await page.locator('#custom-brief').fill('另一台电脑无本地模型时验证演示模式。');
      await page.locator('#custom-task').fill('讨论图书馆开放时间。');
      await page.locator('#custom-start').click();
      await page.locator('#view-play.active').waitFor();
      const sid=await page.evaluate(()=>S.sessionId);
      const data=await(await fetch(base+'/api/session/'+sid)).json();
      assert.equal(data.turns[1].source,'template');
      await page.locator('#btn-end').click();await page.locator('#view-review.active').waitFor();
    } else {
      assert.match(await page.locator('#mode-notice').innerText(),/密钥/);
      await page.locator('.topic-card').first().click();
      await page.locator('#view-settings.active').waitFor();
      assert.equal(await page.locator('#setting-mode').inputValue(),'ai');
      const response=await fetch(base+'/api/session',{method:'POST',headers:{'Content-Type':'application/json','X-LLM-Mode':'ai'},
        body:JSON.stringify({topic_id:'invalid'})});
      assert.ok(!response.ok);
      const test=await(await fetch(base+'/api/settings/test',{method:'POST',headers:{'Content-Type':'application/json','X-Tongxi-Settings':'1','X-LLM-Mode':'ai'},body:'{}'})).json();
      assert.equal(test.ok,false);assert.match(test.detail,/密钥/);
    }
    assert.deepEqual(errors,[]);assert.deepEqual(secretRequests,[]);
    await page.screenshot({path:path.join(out,mode+'.png'),fullPage:true});
    return {mode,ok:true,occupied_port_skipped:true,missing_model_does_not_block:true,global_environment_ignored:true};
  } finally {
    if(page)await page.close();
    if(app.exitCode===null){app.kill();await new Promise(resolve=>app.once('exit',resolve));}
    if(base) {
      let stopped=false;
      for(let i=0;i<80;i++){try{await fetch(base+'/api/health');}catch{stopped=true;break;}await delay(250);}
      assert.ok(stopped,'server must follow launcher shutdown');
    }
    await new Promise(resolve=>blocker.close(resolve));fs.closeSync(log);
  }
}
(async()=>{
  const model=path.join(root,'models/Qwen3-4B-Instruct-2507-Q4_K_M.gguf');
  const hidden=model+'.qa-hidden';
  assert.ok(fs.existsSync(model)&&!fs.existsSync(hidden));
  const browser=await chromium.launch({headless:true,executablePath:process.env.BROWSER_EXECUTABLE});
  const results=[];
  fs.renameSync(model,hidden);
  try {for(const mode of ['demo','ai'])results.push(await run(mode,browser));}
  finally {fs.renameSync(hidden,model);await browser.close();}
  fs.writeFileSync(path.join(out,'results.json'),JSON.stringify(results,null,2));
  console.log('PORTABLE DEMO/CLOUD LAUNCHERS PASS',JSON.stringify(results));
})().catch(e=>{console.error(e);process.exitCode=1;});
