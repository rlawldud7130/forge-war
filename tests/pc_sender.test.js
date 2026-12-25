const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const OCR = require('../web/sender-ocr');
const ocrSource=fs.readFileSync(path.join(__dirname,'../web/sender-ocr.js'),'utf8');
const js=fs.readFileSync(path.join(__dirname,'../web/sender.js'),'utf8');
const shapes=JSON.parse(ocrSource.match(/const rawShapes = (.*);/)[1]);
function image(left='12345',right='67890',dim=1){
  const width=600,height=900,data=new Uint8ClampedArray(width*height*4);
  const paint=(x,y,r,g,b)=>{const i=(y*width+x)*4;data[i]=r;data[i+1]=g;data[i+2]=b;data[i+3]=255;};
  for(let y=0;y<height;y++)for(let x=0;x<width;x++)paint(x,y,10,10,10);
  if(left===null)return {width,height,data};
  for(let y=130;y<170;y++)for(let x=102;x<510;x++){
    if(x<290)paint(x,y,4,25,100*dim);else if(x>320)paint(x,y,100*dim,8,8);
  }
  function digits(value,start){
    for(let n=0;n<value.length;n++)for(let y=0;y<28;y++)for(let x=0;x<20;x++){
      const v=parseInt(shapes[Number(value[n])][Math.floor(y/2)*10+Math.floor(x/2)],36)*255/35*dim;
      paint(start+24*n+x,136+y,v,v,v);
    }
  }
  digits(left,124);digits(right,357);
  return {width,height,data};
}
const regions=frame=>{
  const band=OCR.scoreBand(frame);
  return [[.194,band[0],.235,band[1]],[.583,band[0],.231,band[1]]];
};
test('Android game-font synthetic glyphs, regular and dimmed',()=>{
  for(const [l,r] of [['12345','67890'],['00000','88888'],['98765','43210']]){
    for(const dim of [1,.65]){
      const frame=image(l,r,dim);
      const read=OCR.recognize(frame,regions(frame),{confidence:.8});
      assert.equal(read?.left,Number(l));assert.equal(read?.right,Number(r));assert.ok(read.confidence>=.8);
    }
  }
  const blank=image(null);
  assert.equal(OCR.scoreBand(blank),null);
  assert.equal(OCR.recognize(blank,[[.2,.1,.2,.05],[.6,.1,.2,.05]],{}),null);
});
test('stable frame gate and big jump rejection',()=>{
  const stable=new OCR.Stabilizer(),a={left:1,right:2,confidence:1},b={left:1000000,right:2,confidence:1};
  assert.equal(stable.feed(a),null);assert.deepEqual(stable.feed(a),a);
  for(let i=0;i<3;i++)assert.equal(stable.feed(b),null);
  assert.deepEqual(stable.feed(b),b);
  assert.equal(stable.feed(null),null);assert.equal(stable.feed(b),null);
});
test('mock PC capture and socket: never send before confirmation, ACK, stop on recognition loss',async()=>{
  let frame=image(),time=10000,intervals=new Map(),timer=0,socket;
  const messages=[],elements=new Map(),listeners={};
  const track={readyState:'live',muted:false,getSettings:()=>({displaySurface:'window'}),addEventListener(){},stop(){this.readyState='ended';}};
  const stream={getVideoTracks:()=>[track],getTracks:()=>[track]};
  const context={drawImage(){},getImageData(){return frame;},putImageData(){},setLineDash(){},strokeRect(){}};
  function element(id){
    if(!elements.has(id))elements.set(id,{id,dataset:{},classList:{add(){},remove(){},toggle(){}},textContent:'',checked:false,disabled:false,hidden:false,
      width:300,height:150,videoWidth:600,videoHeight:900,readyState:4,currentTime:0,play:async()=>{},getContext:()=>context,addEventListener(){},setPointerCapture(){}});
    return elements.get(id);
  }
  class WS {
    constructor(){socket=this;this.readyState=1;this.bufferedAmount=0;}
    send(data){messages.push(JSON.parse(data));}
    close(){this.readyState=3;}
    emit(data){this.onmessage({data:JSON.stringify(data)});}
  }
  const window={ForgeSenderOCR:OCR,isSecureContext:true,addEventListener:(n,f)=>listeners[n]=f};
  const sandbox={window,navigator:{mediaDevices:{getDisplayMedia:async()=>stream}},document:{getElementById:element,createElement:()=>element('source')},
    location:{protocol:'https:',host:'mock.invalid'},fetch:async()=>({ok:true,json:async()=>({token:'mock-token-not-production'})}),WebSocket:WS,
    performance:{now:()=>time},Date,console,setInterval:(f,n)=>{intervals.set(++timer,{f,n});return timer;},clearInterval:i=>intervals.delete(i),setTimeout:()=>++timer,clearTimeout(){}};
  vm.runInNewContext(js,sandbox);
  await new Promise(resolve=>setImmediate(resolve));
  socket.onopen();assert.equal(messages[0].type,'auth');assert.equal(messages[0].tx,false);
  socket.emit({type:'hello',config:{confidence:.8,stableFrames:2}});
  socket.emit({type:'pong',at:Date.now(),serverAt:Date.now()});
  await element('pick').onclick();
  const tick=[...intervals.values()].find(i=>i.n===80).f;
  const step=()=>{time+=100;element('video').currentTime+=.1;tick();};
  step();step();step();
  assert.equal(element('leftScore').textContent,'12,345');
  assert.equal(element('rightScore').textContent,'67,890');
  assert.equal(element('start').disabled,true);
  assert.equal(messages.filter(m=>m.type==='score').length,0);
  element('confirm').checked=true;element('confirm').onchange();
  assert.equal(element('start').disabled,false);
  element('start').onclick();step();
  const score=messages.find(m=>m.type==='score');
  assert.equal(score.left,12345);assert.equal(score.right,67890);
  assert.deepEqual(Object.keys(score).sort(),['captureMs','capturedAt','confidence','left','ocrMs','right','seq','type'].sort());
  socket.emit({type:'ack',seq:score.seq,ok:true});
  assert.equal(element('health').dataset.state,'good');
  frame=image(null);step();
  assert.equal(element('stop').disabled,true);
  assert.equal(element('confirm').checked,false);
  assert.equal(messages.some(m=>m.type==='lost'),true);
  assert.equal(messages.filter(m=>m.type==='mode').at(-1).tx,false);
  element('end').onclick();
  assert.equal(track.readyState,'ended');
});
