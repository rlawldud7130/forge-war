const fs = require("node:fs");
const {renderToString} = require(process.env.ANTV_SSR || 'D:/AI factory/Factory/infographics/node_modules/@antv/infographic/lib/ssr');
const stats = JSON.parse(fs.readFileSync('docs/load-final.json','utf8').replace(/^\uFEFF/,''));
const scores=stats.scoreSocketMs, orders=stats.commandSocketMs;
const values = [['평균','avg'],['P95','p95'],['P99','p99']].flatMap(([label,metric])=>[
  {label:'점수 '+label,value:scores[metric]},{label:'명령 '+label,value:orders[metric]}
]);
(async()=>{
const svg=await renderToString({template:'chart-bar-plain-text',width:394,height:326,padding:0,
design:{structure:{type:'chart-bar',barAreaWidth:190,padding:3,barHeight:21,barGap:18,labelGap:8}},
themeConfig:{palette:['#127065','#ad5126','#127065','#ad5126','#127065','#ad5126']},
data:{items:values}});
fs.writeFileSync("docs/latency.html",`<!doctype html><html lang="ko"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>포지마스터 · PC 전송 시험</title>
<style>*{box-sizing:border-box}body{background:#f4f6f5;font:16px/1.65 system-ui,sans-serif;color:#172930;margin:0;word-break:keep-all}main{max-width:660px;margin:auto;padding:clamp(10px,4vw,32px)}section{padding:8px;background:white;border:1px solid #d4dfdc;border-radius:12px}h1{font-size:clamp(20px,5vw,29px);margin:8px 0}b{color:#127065}svg{max-width:100%;display:block;margin:auto;height:auto}p{margin:.75em 0}footer{font-size:14px;color:#506267}</style>
<main><b>포지마스터 · PC 부하 시험</b><h1>점수와 명령의 수신 지연</h1><p>송신 4명과 수신 20명을 한 PC에서 모의했습니다. 숫자가 작을수록 빨리 도착했습니다.</p><section><div style="text-align:right;padding-right:12px">단위 ms</div>${svg.replace(/<\?xml[^>]*>/g,"")}</section>
<p>점수 ${scores.n.toLocaleString()}건과 명령 ${orders.n}건 모두 도착했습니다. 우선 송신자가 전송을 멈춘 뒤 대체 송신자로 바뀌기까지 ${stats.failoverMsAfterSilence}ms가 걸렸습니다.</p>
<footer>P95와 P99는 각각 전체 표본의 95%, 99%가 해당 시간 안에 도착했다는 뜻입니다. 모의 송신 시각부터 파이썬 WebSocket 수신까지 측정했습니다. 실제 게임, 스마트폰 캡처와 OCR, 외부 통신, NAS, 화면 표시는 포함하지 않았습니다.</footer></main></html>`);
})();
