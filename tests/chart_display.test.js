const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const code = fs.readFileSync(require('node:path').join(__dirname, '../web/app.js'), 'utf8');
const online = code.slice(code.indexOf('  function chartPalette('), code.indexOf('  function ago('));
const score = code.slice(code.indexOf('  function drawChart('), code.indexOf('  // Uses the server clock'));
function render(w,h,chart,onlineSamples,white=false) {
  const positions = [], labels = [], colors = [], weights = [];
  const ctx = {
    setTransform(){}, clearRect(){}, setLineDash(){}, beginPath(){}, stroke(){}, fill(){},
    moveTo(x,y){positions.push([x,y]);}, lineTo(x,y){positions.push([x,y]);},
    arc(x,y){positions.push([x,y]);}, fillText(text,x,y){labels.push({text,x,y,font:this.font});},
    set strokeStyle(value){colors.push(value);}, set lineWidth(value){weights.push(value);}
  };
  const canvas={getContext:()=>ctx,getBoundingClientRect:()=>({width:w,height:h})};
  const env={chart,onlineSamples,onlineView:{current:true},devicePixelRatio:2,document:{body:{classList:{contains:x=>white&&x==='iphone'}}},$:id=>id==='onlinePanel'?{open:true}:canvas};
  vm.runInNewContext(online+score+'drawChart();drawOnlineChart();',env);
  for(const [x,y] of positions) assert.ok(Number.isFinite(x)&&Number.isFinite(y)&&x>=0&&x<=w&&y>=0&&y<=h);
  for(const {x,y,font} of labels) assert.ok(x>=0&&x<=w&&y>=0&&y<=h&&font.includes('px'));
  return {labels,colors,weights};
}
const a=Date.now()-3600000,b=Date.now();
test('desktop readable text, robust time labels and score strokes',()=>{
  const r=render(680,200,[{at:a,left:9206107,right:3840938},{at:b,left:9999999,right:5400000}],
    [{at:a,online:4},{at:b,online:1}]);
  assert.ok(r.labels.some(l=>l.font.includes('12px')));
  assert.ok(r.weights.includes(3));
  assert.ok(r.colors.includes('#414141')&&r.colors.includes('#60e4eb')&&r.colors.includes('#ff616b'));
});
test('no invalid coordinates in single-point, zero-score, or compact charts',()=>{
  for(const [w,h] of [[360,150],[160,48],[110,42]]){
    render(w,h,[{at:a,left:0,right:0}],[{at:a,online:0}]);
    render(w,h,[{at:a,left:1,right:2},{at:a,left:2,right:3}],[{at:a,online:1},{at:a,online:1}]);
  }
});

test('iPhone light theme retains legible chart strokes and score labels',()=>{
  const r=render(331,190,[{at:a,left:9274403,right:4008689},{at:b,left:9500000,right:4100000}],[{at:a,online:1},{at:b,online:2}],true);
  assert.ok(r.colors.includes('#dce3ed')&&r.colors.includes('#1456d9')&&r.colors.includes('#c92543')&&r.colors.includes('#167347'));
  assert.ok(!r.colors.includes('#60e4eb'));
});
test('iPhone home screen app has its own id, icon, guest session and start URL',()=>{
  const path=require('node:path');
  const html=fs.readFileSync(path.join(__dirname,'../web/iphone.html'),'utf8');
  const manifest=JSON.parse(fs.readFileSync(path.join(__dirname,'../web/iphone-manifest.json'),'utf8'));
  assert.equal(manifest.start_url,'/static/iphone.html');
  assert.equal(manifest.display,'standalone');
  assert.ok(html.includes('class="iphone"')&&html.includes('apple-mobile-web-app-capable')&&html.includes('수신 전용'));
  assert.ok(code.includes("'forgewar.iphone.guest'")&&code.includes('!phone && sessionStorage.getItem(adminKey)'));
});
