(() => {
  'use strict';
  const $ = id => document.getElementById(id), video=$('video'),canvas=$('frame');
  const ctx=canvas.getContext('2d'), source=document.createElement('canvas');
  const readCtx=source.getContext('2d',{willReadFrequently:true});
  const OCR=window.ForgeSenderOCR, stable=new OCR.Stabilizer();
  let stream=null, ws=null, token='', connected=false, clockReady=false, offset=0,rtt=0, seq=0;
  let armed=false, picking=false, preview=null, lastFrame=0,lastVideoTime=-1,lastSent=0,lastAck=0,lastCapture=0;
  let retry=0,pinger=0,frameTimer=0,regions=[null,null],manual=[false,false],selection=-1,drag=null;
  let config={},pending=new Map(),hadReport=false, lastPair='',session=0, lastAckSeq=0;
  const supports=Boolean(navigator.mediaDevices?.getDisplayMedia && window.isSecureContext);
  const now=()=>performance.now();
  function label(id,text,state=''){const e=$(id);e.textContent=text;e.dataset.state=state;}
  function send(m){if(ws?.readyState!==1||ws.bufferedAmount>4096)return false;try{ws.send(JSON.stringify(m));return true;}catch{return false;}}
  function hint(text,state=''){label('health',text,state);}
  function buttons(){
    const active=!!stream, fresh=preview&&now()-lastFrame<700;
    $('pick').disabled=!supports||picking||active;
    $('end').disabled=!active;
    ['auto','leftRegion','rightRegion'].forEach(id=>$(id).disabled=!active||armed);
    $('confirm').disabled=!active||armed||!fresh||selection!==-1;
    $('start').disabled=!active||armed||!fresh||!connected||!clockReady||!$('confirm').checked||selection!==-1;
    $('stop').disabled=!armed;
  }
  function invalidatePreview(){
    preview=null;stable.reset();$('confirm').checked=false;
    $('leftScore').textContent=$('rightScore').textContent=$('confidence').textContent='—';
    label('ocr','인식 대기','warn');buttons();
  }
  function lost(){
    if(hadReport){send({type:'lost'});hadReport=false;}
    lastAck=0;pending.clear();lastPair='';
  }
  function disarm(message='송신 중지. 다시 시작하려면 점수를 확인하세요.',state='warn'){
    armed=false;lost();send({type:'mode',tx:false,rx:false});
    $('confirm').checked=false;hint(message,state);buttons();
  }
  function resetAreas(){
    regions=[null,null];manual=[false,false];selection=-1;drag=null;
    canvas.classList.remove('selecting');$('leftRegion').classList.remove('selected');$('rightRegion').classList.remove('selected');
    invalidatePreview();
  }
  async function connect(){
    const generation=++session;
    clearTimeout(retry);clearInterval(pinger);
    if(ws){ws.onclose=null;ws.close();ws=null;}
    connected=false;clockReady=false;label('conn','서버 연결 중','warn');buttons();
    try{
      if(!token){
        const res=await fetch('/api/guest',{method:'POST',headers:{'Content-Type':'application/json'},body:'{}'});
        if(!res.ok)throw Error('게스트 인증 실패');
        const data=await res.json();token=data.token;
        if(typeof token!=='string'||!token)throw Error('게스트 인증 실패');
      }
      if(generation!==session)return;
      const proto=location.protocol==='https:'?'wss:':'ws:';
      const socket=new WebSocket(proto+'//'+location.host+'/ws');ws=socket;seq=0;lastCapture=0;lastAckSeq=0;
      let hello=false;
      socket.onopen=()=>{send({type:'auth',token,tx:false,rx:false});};
      socket.onmessage=e=>{
        if(ws!==socket)return;let m;try{m=JSON.parse(e.data);}catch{return;}
        if(m.type==='hello'){
          hello=true;connected=true;config=m.config||{};resetAreas();
          label('conn','서버 연결됨','good');
          ping();pinger=setInterval(ping,2000);buttons();
        }
        if(m.type==='pong'&&hello&&Number.isFinite(m.at)&&Number.isFinite(m.serverAt)){
          const t=Date.now();rtt=Math.min(60000,Math.max(0,t-m.at));
          offset=m.serverAt-(t+m.at)/2;clockReady=true;$('rtt').textContent=Math.round(rtt)+' ms';buttons();
        }
        if(m.type==='config'){
          if(armed)disarm('서버 인식 설정이 변경되었습니다. 영역을 다시 확인하세요.');
          config=m.config||{};resetAreas();
        }
        if(m.type==='ack'){
          const record=pending.get(m.seq);pending.delete(m.seq);
          if(!armed||!record||m.seq<lastAckSeq)return;
          lastAckSeq=m.seq;
          if(m.ok&&now()-record<1000){lastAck=now();$('lastAck').textContent=new Date().toLocaleTimeString('ko-KR');hint('● 점수 전송 중 · 서버 확인 완료','good');}
          else{lastAck=0;hint(m.reason||'서버 확인 중','warn');}
        }
        if(m.type==='error'){
          if(armed)disarm(m.reason||'서버 오류로 송신 중지','bad');else hint(m.reason||'서버 오류','bad');
        }
      };
      socket.onclose=e=>{
        if(ws!==socket)return;
        ws=null;connected=false;clockReady=false;clearInterval(pinger);
        if(e.code===4401)token='';
        label('conn','서버 연결 끊김','bad');disarm('서버 연결이 끊겨 송신을 중지했습니다. 재연결 후 시작하세요.','bad');
        retry=setTimeout(connect,2200);
      };
      socket.onerror=()=>{if(ws===socket)label('conn','연결 오류','bad');};
    }catch{
      if(generation!==session)return;
      label('conn','서버 연결 실패','bad');hint('서버 연결을 다시 시도합니다.','bad');retry=setTimeout(connect,3000);buttons();
    }
  }
  function ping(){send({type:'ping',at:Date.now(),rtt});}
  function endCapture(message='화면 공유가 종료되었습니다.'){
    disarm(message);clearInterval(frameTimer);frameTimer=0;
    const old=stream;stream=null;if(old)old.getTracks().forEach(t=>t.stop());
    video.srcObject=null;canvas.hidden=true;$('empty').hidden=false;$('size').textContent='선택 전';
    lastFrame=0;lastVideoTime=-1;resetAreas();buttons();
  }
  async function pick(){
    if(!supports||picking||stream)return;
    picking=true;buttons();
    let next=null;
    try{
      next=await navigator.mediaDevices.getDisplayMedia({
        video:{frameRate:{ideal:15,max:20},displaySurface:'window'},
        audio:false, selfBrowserSurface:'exclude', surfaceSwitching:'exclude',monitorTypeSurfaces:'exclude'
      });
      const track=next.getVideoTracks()[0];
      if(!track)throw Error('화면을 선택하지 않았습니다.');
      const surface=track.getSettings().displaySurface;
      if(surface==='monitor')throw Error('전체 화면이 아닌 게임 창을 선택하세요.');
      stream=next;video.srcObject=next;track.addEventListener('ended',()=>{if(stream===next)endCapture();},{once:true});
      track.addEventListener('mute',()=>{if(stream===next&&armed)disarm('게임 창을 볼 수 없어 송신을 중지했습니다.','bad');});
      await video.play();
      if(stream!==next)return;
      canvas.hidden=false;$('empty').hidden=true;resetAreas();hint('숫자 인식 결과를 확인하세요.');
      lastVideoTime=-1;lastFrame=0;clearInterval(frameTimer);frameTimer=setInterval(tick,80);
    }catch(e){
      if(stream===next&&next)endCapture();
      else next?.getTracks().forEach(t=>t.stop());
      hint(e.name==='NotAllowedError'?'화면 공유가 취소되었습니다.':e.message||'화면 공유 실패','warn');
    }finally{picking=false;buttons();}
  }
  function draw(image){
    ctx.putImageData(image,0,0);
    function rect(r,color,dashed=false){
      if(!r)return;const [x,y,w,h]=r.map((v,i)=>v*(i%2===0?canvas.width:canvas.height));
      ctx.strokeStyle=color;ctx.lineWidth=Math.max(2,canvas.width*.003);
      ctx.setLineDash(dashed?[8,5]:[]);ctx.strokeRect(x,y,w,h);ctx.setLineDash([]);
    }
    rect(regions[0],'#60e4eb');rect(regions[1],'#ff616b');
    if(drag)rect(rectFrom(drag.start,drag.end),selection===0?'#60e4eb':'#ff616b',true);
  }
  function tick(){
    if(!stream)return;
    const track=stream.getVideoTracks()[0],t=now();
    if(!track||track.readyState!=='live'){endCapture();return;}
    if(track.muted||video.readyState<2||!/^[0-9.]+$/.test(String(video.currentTime))||video.currentTime===lastVideoTime){
      if(t-lastFrame>700&&(preview||armed)){if(armed)disarm('새 화면이 들어오지 않아 송신을 중지했습니다.','bad');invalidatePreview();}
      buttons();return;
    }
    if(armed&&lastFrame&&t-lastFrame>700)disarm('화면 갱신이 느려 송신을 중지했습니다. 송신 창을 표시해 주세요.','bad');
    lastVideoTime=video.currentTime;lastFrame=t;
    const w=video.videoWidth,h=video.videoHeight;if(!w||!h)return;
    if(source.width!==w||source.height!==h){
      if(armed)disarm('게임 창 크기가 변경되어 송신을 중지했습니다.');
      source.width=canvas.width=w;source.height=canvas.height=h;resetAreas();
    }
    $('size').textContent=w+' × '+h;
    try{
      const captured=Date.now(), cs=now();readCtx.drawImage(video,0,0,w,h);
      const image=readCtx.getImageData(0,0,w,h), captureMs=Math.round(now()-cs),os=now();
      const band=OCR.scoreBand(image),autoRegions=OCR.scoreRegions(image,band);
      for(let i=0;i<2;i++){
        if(!manual[i]){
          // Only automatic detection on a matching game score bar. No unguarded fallback.
          regions[i]=autoRegions?.[i]||null;
        }
      }
      draw(image);
      const detail=selection===-1&&regions.every(Boolean)?OCR.inspect(image,regions,config):null;
      const read=detail?.result||null;
      const accepted=stable.feed(read,config);
      if(!read){
        if(armed)disarm('점수 화면을 잃어 송신을 중지했습니다. 다시 확인하세요.','warn');
        if(preview)invalidatePreview();
        if(selection!==-1){label('ocr','영역 지정 중','warn');}
        else if(!regions.every(Boolean)){
          label('ocr','점수 막대 미탐지','warn');
          if(!armed)hint('점수 막대를 찾지 못했습니다. 전쟁 점수 화면을 확인하거나 아군·적군 영역을 직접 지정하세요.','warn');
        }else{
          const missing=!detail?.left&&!detail?.right?'양쪽':!detail?.left?'아군':!detail?.right?'적군':'점수';
          label('ocr',missing+' 인식 실패','warn');
          if(!armed)hint(missing+' 숫자가 선명하지 않거나 신뢰도가 낮습니다. 게임 창을 크게 한 뒤 다시 시도하세요.','warn');
        }
        buttons();return;
      }
      if(!accepted){
        // Do not transmit unconfirmed jumps. Previously acknowledged score is no longer current.
        if(armed){lost();hint('점수 변경 확인 중','warn');}
        else if(preview){preview=null;$('confirm').checked=false;}
        label('ocr','숫자 확인 중','warn');buttons();return;
      }
      const pair=accepted.left+':'+accepted.right;
      if(!armed&&preview&&(preview.left!==accepted.left||preview.right!==accepted.right))$('confirm').checked=false;
      preview=accepted;
      $('leftScore').textContent=accepted.left.toLocaleString('en-US');$('rightScore').textContent=accepted.right.toLocaleString('en-US');
      $('confidence').textContent=Math.round(accepted.confidence*100)+'%';
      label('ocr','인식 완료','good');if(!armed)hint('게임 화면과 인식 점수가 같으면 아래 확인란을 체크하세요.','good');buttons();
      if(!armed||!connected||!clockReady)return;
      if(!lastAck||t-lastAck>1000)hint('서버 수신 확인 중','warn');
      if(pair!==lastPair||t-lastSent>=Math.min(250,config.unchangedHeartbeatMs||200)){
        const stamp=Math.round(captured+offset);
        if(stamp<=lastCapture)return; // preserve monotonic capture time after clock adjustment
        const id=++seq;
        if(send({type:'score',seq:id,left:accepted.left,right:accepted.right,confidence:accepted.confidence,capturedAt:stamp,ocrMs:Math.min(5000,Math.round(now()-os)),captureMs:Math.min(5000,captureMs)})){
          lastCapture=stamp;lastSent=t;lastPair=pair;hadReport=true;pending.set(id,t);
          for(const [key,time] of pending)if(t-time>2000)pending.delete(key);
        }else disarm('서버 전송이 지연되어 중지했습니다.','bad');
      }
    }catch(error){
      if(armed)disarm('화면 처리 오류로 송신을 중지했습니다.','bad');
      invalidatePreview();label('ocr','화면 처리 오류','bad');hint('화면을 처리하지 못했습니다. 공유를 종료하고 게임 창을 다시 선택하세요.','bad');console.warn('Forge War PC capture processing:',error?.name||'error');
    }
  }
  function point(e){
    const r=canvas.getBoundingClientRect();
    return [Math.max(0,Math.min(1,(e.clientX-r.left)/r.width)),Math.max(0,Math.min(1,(e.clientY-r.top)/r.height))];
  }
  function rectFrom(a,b){return [Math.min(a[0],b[0]),Math.min(a[1],b[1]),Math.abs(a[0]-b[0]),Math.abs(a[1]-b[1])];}
  function choose(i){
    if(armed||!stream)return;
    selection=i;drag=null;invalidatePreview();canvas.classList.add('selecting');
    $('leftRegion').classList.toggle('selected',i===0);$('rightRegion').classList.toggle('selected',i===1);
    $('regionHint').textContent=(i===0?'아군':'적군')+' 숫자 전체에 꼭 맞게 드래그하세요.';
  }
  canvas.addEventListener('pointerdown',e=>{
    if(selection===-1||armed)return;canvas.setPointerCapture(e.pointerId);drag={start:point(e),end:point(e),id:e.pointerId};
  });
  canvas.addEventListener('pointermove',e=>{if(drag?.id===e.pointerId)drag.end=point(e);});
  canvas.addEventListener('pointerup',e=>{
    if(!drag||drag.id!==e.pointerId||selection===-1)return;
    const r=rectFrom(drag.start,point(e));drag=null;
    if(r[2]*canvas.width<12||r[3]*canvas.height<8){hint('숫자를 포함하는 조금 더 큰 영역을 선택하세요.','warn');return;}
    const other=regions[1-selection];
    if(other&&r[0]<other[0]+other[2]&&r[0]+r[2]>other[0]&&r[1]<other[1]+other[3]&&r[1]+r[3]>other[1]){
      hint('아군과 적군 영역은 겹치지 않게 선택하세요.','warn');return;
    }
    regions[selection]=r;manual[selection]=true;selection=-1;stable.reset();
    canvas.classList.remove('selecting');$('leftRegion').classList.remove('selected');$('rightRegion').classList.remove('selected');
    $('regionHint').textContent='양쪽 인식 숫자가 화면과 같은지 확인하세요.';buttons();
  });
  canvas.addEventListener('pointercancel',()=>{drag=null;});
  $('pick').onclick=pick;$('end').onclick=()=>endCapture();
  $('auto').onclick=()=>{resetAreas();$('regionHint').textContent='게임 점수 막대를 자동으로 찾습니다.';};
  $('leftRegion').onclick=()=>choose(0);$('rightRegion').onclick=()=>choose(1);
  $('confirm').onchange=buttons;
  $('start').onclick=()=>{
    if(!stream||!preview||!connected||!clockReady||!$('confirm').checked||now()-lastFrame>=700||selection!==-1)return;
    if(!send({type:'mode',tx:true,rx:false})){hint('서버 연결을 확인하세요.','bad');return;}
    armed=true;lastSent=lastAck=0;lastPair='';pending.clear();hint('송신 시작 · 서버 확인 중','warn');buttons();
  };
  $('stop').onclick=()=>disarm();
  window.addEventListener('pagehide',()=>{clearTimeout(retry);clearInterval(pinger);endCapture();if(ws){ws.onclose=null;ws.close();}});
  if(!supports)$('unsupported').hidden=false;
  buttons();if(supports)connect();
})();
