const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const zlib = require('node:zlib');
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
const regions=frame=>OCR.scoreRegions(frame,OCR.scoreBand(frame));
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
// Isolated score-bar regression (RGB only; no player/desktop/window details).
const scoreStrip=zlib.inflateSync(Buffer.from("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","base64"));
function smallPCFrame(offsetX=0,offsetY=0,width=332,height=549){
  const data=new Uint8ClampedArray(width*height*4);
  for(let i=0;i<data.length;i+=4){data[i]=data[i+1]=data[i+2]=12;data[i+3]=255;}
  for(let y=0;y<17;y++)for(let x=0;x<223;x++){
    const a=(y*223+x)*3,b=((y+71+offsetY)*width+x+72+offsetX)*4;
    data[b]=scoreStrip[a];data[b+1]=scoreStrip[a+1];data[b+2]=scoreStrip[a+2];
  }
  return {width,height,data};
}
function resizeFrame(frame,scale){
  const width=Math.round(frame.width*scale),height=Math.round(frame.height*scale),data=new Uint8ClampedArray(width*height*4);
  const sample=(x,y,c)=>frame.data[(Math.max(0,Math.min(frame.height-1,y))*frame.width+Math.max(0,Math.min(frame.width-1,x)))*4+c];
  for(let y=0;y<height;y++)for(let x=0;x<width;x++){
    const fx=(x+.5)*frame.width/width-.5,fy=(y+.5)*frame.height/height-.5;
    const a=Math.floor(fx),b=Math.floor(fy),tx=fx-a,ty=fy-b;
    for(let c=0;c<4;c++)data[(y*width+x)*4+c]=sample(a,b,c)*(1-tx)*(1-ty)+sample(a+1,b,c)*tx*(1-ty)+sample(a,b+1,c)*(1-tx)*ty+sample(a+1,b+1,c)*tx*ty;
  }
  return {width,height,data};
}
test('small PC score bar with commas, window chrome and changed scale',()=>{
  for(const frame of [smallPCFrame(),smallPCFrame(15,22,350,590)]){
    const read=OCR.recognize(frame,regions(frame),{confidence:.8});
    assert.equal(read?.left,9274403);assert.equal(read?.right,4008689);
    assert.ok(read.confidence>=.8);
  }
  for(const scale of [.85,1.15,1.25,1.5,2,2.5,3]){
    const resized=resizeFrame(smallPCFrame(),scale);
    const read=OCR.recognize(resized,regions(resized),{confidence:.8});
    // Resampling can blur text. Reject ambiguous images, never accept another value.
    if(read)assert.deepEqual([read.left,read.right],[9274403,4008689]);
  }
  const blank=smallPCFrame();
  // Cover the right score without altering the bar; the reader must fail closed.
  for(let y=72;y<=85;y++)for(let x=234;x<294;x++){
    const i=(y*blank.width+x)*4;blank.data[i]=240;blank.data[i+1]=70;blank.data[i+2]=90;
  }
  assert.equal(OCR.recognize(blank,regions(blank),{}),null);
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
  assert.equal(element('ocr').textContent,'점수 막대 미탐지');
  assert.equal(element('stop').disabled,true);
  assert.equal(element('confirm').checked,false);
  assert.equal(messages.some(m=>m.type==='lost'),true);
  assert.equal(messages.filter(m=>m.type==='mode').at(-1).tx,false);
  frame=smallPCFrame();element('video').videoWidth=332;element('video').videoHeight=549;step();step();step();
  assert.equal(element('leftScore').textContent,'9,274,403');
  assert.equal(element('rightScore').textContent,'4,008,689');
  assert.equal(element('start').disabled,true);
  element('end').onclick();
  assert.equal(track.readyState,'ended');
});
