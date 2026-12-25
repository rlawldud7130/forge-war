/* Local score-only OCR. Adapted from the repository's Android ScoreRecognizer.kt. */
(function (root) {
  'use strict';
  const rawShapes = ["38nwxywm825qxxyzxym5jxxwnpwywhtxxl13kywpxyv521bwxwxyu3426wxxwyu2644wxxwyv3653wxyxzv3336wxxxyva10eyxtqxyo35qzxogxyyuvzzxa4myxyyzyk326irxxrh42","5djrwyyyworyzzyyyxxwxyxxyyyxywtvsqswyyyx5621jvyxyx3112lwxxyxca22kvxxyxeb21juxxyxc911lwxxyxa911lwxxyx8910lwxxyx7810lwyxyy8810kvxxyxdc30bqxxyx","1ivxxwtj60gzzzzzyyt9kzxvvyzyyq8ma56gxyyx002825tyyxlhmb2hyyyuup71bxyyygg32cxyyyl012hxyyxl303myyyvg211pzzzs82122xzzztqrqqqxyyyyyyzzypxxxxxxyyw","7mvxxwuk71qzzzzzzzu6pxtstxzzzn59000bxzzs100007xzzp35rrsvzzwa2bzzzzzyf029xyyzzzvb31abbhwzzt100000ozzyni401avzzxyzxvvyzzzruzzzzzzzu86itvwvqg41","fe62lwyr33fa1dvwxx81e44qxyyy8171jxwtxx711avyqixx733oyxehxx72fwxo3hyy70qzwe2hxya2vxvnmrxwpkxxxxxxxwxwruvvvwyxvu5abaapyxh701100myx9088871jxx82","hwyyyyyyzkqzyyyyyyzktzyuqqqqpcuyyk434331vyxi675311vyxuvywse2vyxxyxyywgqxxutwyyyt9gha7fuxxw110004oxyyjf622bsyyxxwsppsxyysvyxxxxyytfisvxxwvqf4","52esxxxwn63hyyyyyyzdbwzzvppqt8kyyua11162uyxk7dd911wyxsvxxwk3yxyyzzyyxlyyxwppvyyvxyyk21hyyyvyyh00axzzryyq62kyyxhwyytsxyzr5nyyyyyyuc35jtxwvpb2","vyyxyxxyzuyzzyyyyzzxrtssstxxyx33333cvxyt67612qyyxggf90ayzyt5ge31pzzzi1da09xyyw71a51myyzo13619wyxxd0831nyyyr33c18vyzxf0ad0cxyys62dc27tyyj06fb","3guyyyyvi3ewxxxzwyxesyyuhkuxzquxwk10myzvsxxo46qyyrmwyxqrzyue8ryxxxxyo3atyxwtxyveszxrcbrxyuzyxd00gxzyyvye23fwyywxxtlnvzyvkvxxwwxyyj4kuwxyvtj3","5ivzxyysa2hwxyyyyyq6syyrkmwxxhvywd23kyytxxu900fwxxxyxi65kxyxtyyxrqvyxxiyyxwzyxyx4isvtrpxxx128bb7hyxv47334bqxyogupoqvyxvakzxxyyyxi3bqwyxvsj32"];
  const templates = [[0,"01110111101101111011110111111101110"],[1,"01111111110001100011000110001100011"],[2,"01110100010000100010001000100011111"],[3,"01110111110001101110000111101101110"],[3,"01110111110001101110000111111111110"],[4,"00110001100111011010111111111100010"],[5,"11111111101100011111000111001111110"],[5,"11111111101101011111000111111111110"],[5,"01111111101100011111000110001111110"],[6,"01110111101100011111110111111101110"],[6,"00110011101100011111110111101101110"],[6,"00110011101100011111110111111101110"],[7,"11111111110001100110001100111001100"],[7,"11111011110001000110001100110001100"],[8,"01110111111101101111110011100111111"],[8,"01110110111100111110110111101111111"],[5,"01111111101100011110000110000111110"],[9,"01110011111100111011011110000101110"],[0,"01110111111000110001100011101101110"],[4,"00110001100111001010111111111100010"],[7,"11111111110001100010001100111001100"],[9,"01110111111001111111000110001101110"],[6,"00111011101100011111110011100101111"],[5,"11110111001100011110000111001111110"],[9,"01110110111100111011000110001101110"],[1,"01111111111001100011000110001100011"],[8,"01110110110101001110110011101101110"],[9,"01110011111100111011011110000101110"],[9,"01110110111101111011000110001111110"],[9,"01110110111101111011000110001101110"],[5,"11111111111100011111000110001111111"],[6,"00111011101100011110110010100100110"],[9,"01110110111100111011000110001101110"],[9,"01110110111101111011000110001111110"],[9,"01110110111101111011000110001101110"],[8,"01110100011000101110100011000101110"],[9,"01110100011000101111000010000101110"]];
  const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
  const normalize = (a) => {
    const mean = a.reduce((sum, n) => sum + n, 0) / a.length;
    const centered = a.map(n => n - mean);
    const power = Math.sqrt(centered.reduce((sum, n) => sum + n*n, 0));
    return power < .001 ? null : centered.map(n => n / power);
  };
  const shapes = rawShapes.map(s => normalize(Array.from(s, c => parseInt(c, 36))));
  function scoreBand(image) {
    const { width: w, height: h, data } = image;
    let start = -1;
    for (let y = Math.floor(h*.04); y <= Math.floor(h*.40); y++) {
      const a = (y*w+Math.floor(w*.182))*4, b = (y*w+Math.floor(w*.825))*4;
      const bar = data[a+2] >= 45 && data[a]*3 <= data[a+2] &&
        data[b] >= 55 && data[b+1]*100 <= data[b]*36;
      if (bar && start < 0) start = y;
      if (!bar && start >= 0) {
        const size = y-start;
        if (size >= Math.floor(w*.045) && size <= Math.floor(w*.085))
          return [(start+size*.08)/h,size*.84/h];
        start=-1;
      }
    }
    return null;
  }
  function matchShape(gray, w, x0, x1, top, bottom, invert) {
    const width = x1-x0, height = bottom-top+1, cells = [];
    for (let cy=0;cy<14;cy++) for(let cx=0;cx<10;cx++){
      const a=cx*width/10,b=(cx+1)*width/10,c=cy*height/14,d=(cy+1)*height/14;
      let sum=0;
      for(let y=Math.floor(c);y<=Math.min(height-1,Math.floor(d));y++)
        for(let x=Math.floor(a);x<=Math.min(width-1,Math.floor(b));x++){
          const area=(Math.min(b,x+1)-Math.max(a,x))*(Math.min(d,y+1)-Math.max(c,y));
          if(area>0)sum+=area*(invert?gray[(top+y)*w+x0+x]:255-gray[(top+y)*w+x0+x]);
        }
      cells.push(sum/((b-a)*(d-c)));
    }
    const v=normalize(cells);
    if(!v)return null;
    const rank=shapes.map((s,d)=>[d,s.reduce((sum,n,i)=>sum+n*v[i],0)]).sort((a,b)=>b[1]-a[1]);
    return rank[0][1]>=.84 && rank[0][1]-rank[1][1]>=.035 ?
      [rank[0][0],Math.min(.99,.45+rank[0][1]*.55)] : null;
  }
  function twoLoops(mask,w,x0,x1,top,bottom){
    const width=x1-x0,height=bottom-top+1,seen=new Uint8Array(width*height);
    let upper=false,lower=false;
    for(let start=0;start<seen.length;start++){
      const queue=[];
      function visit(i){
        if(seen[i])return;
        seen[i]=1;
        if(!mask[(top+Math.floor(i/width))*w+x0+i%width])queue.push(i);
      }
      visit(start);let edge=false,sumY=0;
      for(let j=0;j<queue.length;j++){
        const i=queue[j],x=i%width,y=Math.floor(i/width);sumY+=y;
        if(x===0||y===0||x===width-1||y===height-1)edge=true;
        if(x>0)visit(i-1);if(x<width-1)visit(i+1);
        if(y>0)visit(i-width);if(y<height-1)visit(i+width);
      }
      if(!edge&&queue.length>=Math.max(2,Math.floor(seen.length/45))){
        if(sumY*2<queue.length*height)upper=true;else lower=true;
        if(upper&&lower)return true;
      }
    }
    return false;
  }
  function readNumber(image,rect,config={}){
    const {width:iw,height:ih,data}=image;
    if(!rect||rect.length!==4||rect.some(v=>!Number.isFinite(v)||v<0||v>1))return null;
    const x0=clamp(Math.floor(rect[0]*iw),0,iw-1),y0=clamp(Math.floor(rect[1]*ih),0,ih-1);
    const w=clamp(Math.floor((rect[0]+rect[2])*iw),x0+1,iw)-x0;
    const h=clamp(Math.floor((rect[1]+rect[3])*ih),y0+1,ih)-y0;
    if(w<8||h<8||w*h>2000000)return null;
    const gray=new Uint8Array(w*h),hist=new Uint32Array(256);
    for(let y=0;y<h;y++)for(let x=0;x<w;x++){
      const i=((y+y0)*iw+x+x0)*4,g=Math.floor((data[i]*299+data[i+1]*587+data[i+2]*114)/1000);
      gray[y*w+x]=g;hist[g]++;
    }
    const invert=config.invert!==false;
    let bright=255,remaining=Math.max(1,Math.floor(gray.length*.03));
    while(bright>0&&remaining>hist[bright])remaining-=hist[bright--];
    if(bright<12&&invert)return null;
    // Use the Android threshold and dimmed-popup adjustment.
    const limit=config.threshold>0&&config.threshold<255?config.threshold:205;
    const threshold=invert?Math.min(limit,Math.floor((bright*88+50)/100)):limit;
    const active=gray.map(g=>Number(invert?g>=threshold:g<threshold));
    const clean=new Uint8Array(active.length);
    for(let y=0;y<h;y++)for(let x=0;x<w;x++){
      if(!active[y*w+x])continue;let n=0;
      for(let dy=-1;dy<=1;dy++)for(let dx=-1;dx<=1;dx++){
        if((dx||dy)&&x+dx>=0&&x+dx<w&&y+dy>=0&&y+dy<h)n+=active[(y+dy)*w+x+dx];
      }
      clean[y*w+x]=Number(n>=2);
    }
    const bounds=[];
    for(let x=0;x<w;x++){
      let n=0;for(let y=0;y<h;y++)n+=clean[y*w+x];
      bounds[x]=n>=Math.max(1,Math.floor(h/40));
    }
    const spans=[];
    for(let x=0;x<w;){
      if(!bounds[x]){x++;continue;}const a=x;while(x<w&&bounds[x])x++;
      let top=h,bottom=-1;
      for(let yy=0;yy<h;yy++)for(let xx=a;xx<x;xx++)if(clean[yy*w+xx]){
        top=Math.min(top,yy);bottom=Math.max(bottom,yy);
      }
      if(bottom>=top)spans.push({a,b:x,top,bottom,height:bottom-top+1});
    }
    if(!spans.length||spans.length>16)return null;
    const heights=spans.map(s=>s.height).sort((a,b)=>a-b),full=heights[Math.floor(heights.length/2)];
    const digits=spans.filter(s=>s.height>=full*.6);
    if(!digits.length||digits.length>10||full<6)return null;
    let result='',confidence=0;
    for(const {a,b,top,bottom,height} of digits){
      const width=b-a;
      if(width>height*1.4||height<6)return null;
      let match=matchShape(gray,w,a,b,top,bottom,invert);
      if(!match){
        let glyph='';
        for(let gy=0;gy<7;gy++)for(let gx=0;gx<5;gx++){
          const sx0=a+Math.floor(gx*width/5),sx1=Math.min(b,a+Math.max(gx+1,Math.floor((gx+1)*width/5)));
          const sy0=top+Math.floor(gy*height/7),sy1=Math.min(bottom+1,top+Math.max(gy+1,Math.floor((gy+1)*height/7)));
          let count=0,total=0;
          for(let y=sy0;y<Math.max(sy0+1,sy1)&&y<=bottom;y++)
            for(let x=sx0;x<Math.max(sx0+1,sx1)&&x<b;x++){total++;count+=clean[y*w+x];}
          glyph+=total&&count*2>=total?'1':'0';
        }
        const distances=Array(10).fill(36);
        for(const [digit,bits] of templates){
          let d=0;for(let i=0;i<35;i++)d+=Number(bits[i]!==glyph[i]);
          distances[digit]=Math.min(distances[digit],d);
        }
        const ranked=distances.map((d,i)=>[i,d]).sort((a,b)=>a[1]-b[1]);
        let [digit,d]=ranked[0];
        const c=(1-d/35)*(.88+.12*clamp((ranked[1][1]-d)/12,0,1));
        if(c<.82)return null;
        if([0,6,9].includes(digit)&&twoLoops(clean,w,a,b,top,bottom))digit=8;
        match=[digit,c];
      }
      result+=match[0];confidence+=match[1];
    }
    return {value:Number(result),confidence:confidence/digits.length};
  }
  function recognize(image,regions,config){
    const L=readNumber(image,regions[0],config),R=readNumber(image,regions[1],config);
    if(!L||!R)return null;
    const confidence=Math.min(L.confidence,R.confidence);
    if(confidence<Math.max(.8,config.confidence||.8))return null;
    return {left:L.value,right:R.value,confidence};
  }
  // Validate an initial reading before the user can arm. Match Android's extra jump confirmation.
  class Stabilizer {
    constructor(){this.reset();}
    reset(){this.key='';this.count=0;this.last=null;}
    feed(value,config={}){
      if(!value){this.key='';this.count=0;return null;}
      const key=value.left+':'+value.right;
      if(key===this.key)this.count++;else{this.key=key;this.count=1;}
      const jump=this.last&&Math.max(Math.abs(value.left-this.last.left),Math.abs(value.right-this.last.right))>(config.maxJump||50000);
      if(this.count<Math.min(10,Math.max(2,config.stableFrames||2)+(jump?2:0)))return null;
      this.last=value;return value;
    }
  }
  const api={scoreBand,readNumber,recognize,Stabilizer};
  if(typeof module!=='undefined'&&module.exports)module.exports=api;else root.ForgeSenderOCR=api;
})(typeof window!=='undefined'?window:globalThis);
