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
  // Scan for the strong blue/red score-bar colors rather than fixed phone coordinates.
  // The PC window may include a title bar, emulator toolbar or letterboxing.
  function scoreBand(image) {
    const { width:w,height:h,data }=image;
    const rows=[];
    for(let y=Math.floor(h*.04);y<Math.floor(h*.45);y++){
      let blue=0,red=0,firstBlue=w,lastBlue=-1,firstRed=w,lastRed=-1,blueRun=0,redRun=0;
      for(let x=Math.floor(w*.04);x<Math.ceil(w*.98);x++){
        const i=(y*w+x)*4,r=data[i],g=data[i+1],b=data[i+2];
        if(b>=45&&b-r>=Math.max(28,b*.48)&&b-g>=Math.max(12,b*.15)){
          blue++;blueRun++;redRun=0;if(blueRun>=3){firstBlue=Math.min(firstBlue,x-blueRun+1);lastBlue=x;}
        }else if(r>=55&&r-g>=Math.max(30,r*.53)&&r-b>=Math.max(22,r*.46)){
          red++;redRun++;blueRun=0;if(redRun>=3){firstRed=Math.min(firstRed,x-redRun+1);lastRed=x;}
        }else{blueRun=0;redRun=0;}
      }
      const span=lastRed-firstBlue+1;
      if(blue>=w*.025&&red>=w*.025&&blue+red>=w*.20&&span>=w*.38&&lastBlue<firstRed+w*.06)
        rows.push({y,firstBlue,lastRed,weight:blue+red});
    }
    let best=null;
    for(let i=0;i<rows.length;){
      const first=i++;while(i<rows.length&&rows[i].y-rows[i-1].y<=2)i++;
      const group=rows.slice(first,i),start=group[0].y,size=group.at(-1).y-start+1;
      const score=group.reduce((sum,r)=>sum+r.weight,0);
      if(size<Math.max(5,w*.025)||size>w*.11||group.length<size*.7)continue;
      if(!best||score>best.score){
        const median=values=>values.sort((a,b)=>a-b)[Math.floor(values.length/2)];
        best={start,size,x0:median(group.map(r=>r.firstBlue)),x1:median(group.map(r=>r.lastRed)),score};
      }
    }
    if(!best)return null;
    const {start,size,x0,x1}=best,span=x1-x0+1;
    return [(start+size*.08)/h,size*.84/h,x0/w,span/w];
  }
  function scoreRegions(image,band){
    if(!band)return null;
    const [y,h,x,w]=band;
    return [[x+w*.015,y,w*.46,h],[x+w*.525,y,w*.46,h]];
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
  // Additional low-resolution exemplars: digit-only intensity measurements from
  // a small PC capture, used only for local recognition, never rendered as artwork.
  const smallSamples = [[9, "0rts0kv2uekx0vo0rwvn004wc0lpj0"], [2, "htt7000qw000xs00tw00ks000onlp0"], [7, "tuus013nq000x900iw0q0si0c0n000"], [4, "03wm00xtr0vmjs0ycos4mnrvc00am0"], [4, "00vv00yvx0vv7z0xflw5oquxf009r0"], [0, "0mwxl8x5bzhw00ylu00x7v23v0epoc"], [3, "0pvxp090cxh0ruqh0dpt0b07v0hpph"], [4, "00wr00xpv0or9t0vhgudsssun004r0"], [0, "0uvu0so0tdw90enw90dorn0rf0ptr0"], [0, "0cvws0wi0v0w00r3x00r0yc0w09urk"], [8, "00xyy98x0nl0wnxm6wiu9lw0h00qss"], [6, "0syx0kx000vsuu0yp4wmsq0sk0ptr1"], [8, "0vyx76x0qw0xnxf0zdup8w0qx0rtue"], [9, "0bxve0xhcv0wldx0dxsu000kt0grr3"]];
  function resample(values,w,h,tw,th){
    const result=[];
    for(let yy=0;yy<th;yy++)for(let xx=0;xx<tw;xx++){
      const a=xx*w/tw,b=(xx+1)*w/tw,c=yy*h/th,d=(yy+1)*h/th;
      let value=0;
      for(let y=Math.floor(c);y<Math.ceil(d);y++)for(let x=Math.floor(a);x<Math.ceil(b);x++){
        if(x<0||x>=w||y<0||y>=h)continue;
        const area=Math.max(0,Math.min(b,x+1)-Math.max(a,x))*Math.max(0,Math.min(d,y+1)-Math.max(c,y));
        value+=area*values[y*w+x];
      }
      result.push(value/((b-a)*(d-c)));
    }
    return result;
  }
  // The first glyph of a tightly packed cluster can occupy six source pixels.
  const wideSmallSamples = [[8,6,"00xyyb98x0nrl0wnxim6wiun9lw0hw00qssf"]];
  const smallModels=smallSamples.map(([digit,bits])=>[digit,normalize(Array.from(bits,c=>parseInt(c,36)))]);
  for(const [d,w,bits] of wideSmallSamples)smallModels.push([d,normalize(resample(Array.from(bits,c=>parseInt(c,36)),w,6,5,6))]);
  for(let d=0;d<10;d++){
    const raw=Array.from(rawShapes[d],c=>parseInt(c,36));
    smallModels.push([d,normalize(resample(raw,10,14,5,6))]);
  }
  function readSmallNumber(image,rect){
    const {width:iw,height:ih,data}=image;
    const x0=Math.max(0,Math.floor(rect[0]*iw)),x1=Math.min(iw,Math.ceil((rect[0]+rect[2])*iw));
    const y0=Math.max(0,Math.floor(rect[1]*ih)),y1=Math.min(ih,Math.ceil((rect[1]+rect[3])*ih));
    const w=x1-x0,h=y1-y0;
    if(w<8||h<6||h>27||w*h>16000)return null;
    const pixels=new Float32Array(w*h),rows=new Array(h).fill(0);
    for(let y=0;y<h;y++)for(let x=0;x<w;x++){
      const i=((y+y0)*iw+x+x0)*4;
      const v=Math.min(data[i],data[i+1],data[i+2]);
      pixels[y*w+x]=Math.max(0,(v-90)/165);
      if(v>=183)rows[y]++;
    }
    // Digits occupy a common baseline. The punctuation descenders are lower.
    const peak=Math.max(...rows);if(peak<3)return null;
    let top=rows.findIndex(n=>n>=Math.max(2,peak*.22)),bottom=rows.findLastIndex(n=>n>=Math.max(2,peak*.22));
    const dh=bottom-top+1;
    if(dh<5||dh>16)return null;
    let lo=w,hi=-1;
    for(let x=0;x<w;x++)for(let y=top;y<=bottom;y++)if(pixels[y*w+x]>.53){lo=Math.min(lo,x);hi=Math.max(hi,x);}
    if(hi<lo)return null;
    // Evaluate every plausible formatted integer. Digits use variable widths;
    // commas must have ink in the bottom half, and no tall glyph.
    const minD=Math.max(2,Math.floor(dh*.61)),maxD=Math.ceil(dh*1.02);
    const minC=Math.max(1,Math.floor(dh*.25)),maxC=Math.ceil(dh*.53);
    const memo=new Map();
    function glyph(x,width){
      const key=x+':'+width;if(memo.has(key))return memo.get(key);
      if(x<0||x+width>w)return [];
      const a=[];for(let y=top;y<=bottom;y++)for(let xx=x;xx<x+width;xx++)a.push(pixels[y*w+xx]);
      const v=normalize(resample(a,width,dh,5,6));if(!v)return [];
      const rank=Array(10).fill(-1);
      for(const [digit,model] of smallModels){const c=model.reduce((sum,n,i)=>sum+n*v[i],0);rank[digit]=Math.max(c,rank[digit]);}
      const out=rank.map((c,d)=>({c,d})).sort((a,b)=>b.c-a.c).slice(0,2);
      memo.set(key,out);return out;
    }
    function comma(x,width){
      if(x<0||x+width>w)return -1;
      let upper=0,lower=0;
      for(let y=top;y<=Math.min(h-1,bottom+Math.ceil(dh*.3));y++)for(let xx=x;xx<x+width;xx++){
        const v=pixels[y*w+xx];if(y<top+dh*.58)upper+=v;else lower+=v;
      }
      return lower>=.20&&upper<Math.max(.38,lower*.45)? .95-Math.min(.23,upper*.15): -1;
    }
    const results=[];
    for(let n=1;n<=10;n++){
      const count=Math.floor((n-1)/3),span=hi-lo+1;
      if(span+3<n*minD+count*minC||span-2>n*maxD+count*maxC)continue;
      const pattern=[];for(let i=0;i<n;i++){if(i&&(n-i)%3===0)pattern.push('c');pattern.push('d');}
      let states=[];
      for(let x=Math.max(0,lo-1);x<=lo;x++)states.push({x,value:'',sum:0,min:1});
      for(const kind of pattern){
        const next=new Map();
        for(const st of states)for(let width=kind==='d'?minD:minC;width<=(kind==='d'?maxD:maxC);width++){
          if(st.x+width>Math.min(w,hi+3))continue;
          const matches=kind==='d'?glyph(st.x,width):[{c:comma(st.x,width),d:''}];
          for(const {c,d} of matches){
            if(c<.60||(!st.value&&d===0&&n>1))continue;
            const penalty=kind==='d'?Math.abs(width-dh*.86)*.018:Math.abs(width-dh*.45)*.015;
            const a={x:st.x+width,value:st.value+d,sum:st.sum+c-penalty,min:Math.min(st.min,c)};
            const list=next.get(a.x)||[];
            list.push(a);list.sort((u,v)=>v.sum-u.sum);
            // Keep a few different candidates so ambiguity is not hidden.
            next.set(a.x,list.filter((u,i)=>list.findIndex(v=>v.value===u.value)===i).slice(0,5));
          }
        }
        states=[...next.values()].flat();
      }
      for(const st of states)if(Math.abs(st.x-(hi+1))<=2&&st.value.length===n){
        results.push({...st,quality:(st.sum-Math.abs(st.x-hi-1)*.04)/pattern.length});
      }
    }
    results.sort((a,b)=>b.quality-a.quality);
    const best=results[0],second=results.find(r=>r.value!==best?.value);
    if(!best||best.quality<.82||best.min<.78||second&&best.quality-second.quality<.016)return null;
    return {value:Number(best.value),confidence:Math.min(.99,.8+(best.quality-.8)*.8)};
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
  function cropResize(image,rect,w,dx,dy){
    const sw=rect[2]*image.width,sh=rect[3]*image.height,h=Math.round(sh*w/sw);
    if(h<6||h>27)return null;
    const data=new Uint8ClampedArray(w*h*4);
    function pixel(x,y,c){
      return image.data[(clamp(y,0,image.height-1)*image.width+clamp(x,0,image.width-1))*4+c];
    }
    for(let y=0;y<h;y++)for(let x=0;x<w;x++){
      const fx=(x+.5+dx)*sw/w+rect[0]*image.width-.5,fy=(y+.5+dy)*sh/h+rect[1]*image.height-.5;
      const a=Math.floor(fx),b=Math.floor(fy),tx=fx-a,ty=fy-b;
      for(let c=0;c<4;c++)data[(y*w+x)*4+c]=pixel(a,b,c)*(1-tx)*(1-ty)+pixel(a+1,b,c)*tx*(1-ty)+pixel(a,b+1,c)*(1-tx)*ty+pixel(a+1,b+1,c)*tx*ty;
    }
    return {width:w,height:h,data};
  }
  function readScore(image,rect,config){
    if(!rect)return null;
    // Preserve the original high-resolution template path. For tiny UI text use
    // the low-resolution recognizer; nonmatching values must remain rejected.
    const h=rect[3]*image.height,w=rect[2]*image.width;
    const normal=readNumber(image,rect,config);
    if(config.invert===false)return normal;
    const small=readSmallNumber(image,rect);
    if(normal&&small&&normal.value!==small.value)return null;
    if(normal&&h>=22)return normal;
    if(small&&small.confidence>=.93)return small;
    if(w<=106||h/w<.075||h/w>.24)return small||normal;
    const hits=small?[small]:[];
    // Normalize the width of an automatic score region and account for fractional
    // pixel alignment across Windows display scaling. Contradictory reads fail closed.
    for(const dx of [-.35,0,.35])for(const dy of [-.35,0,.35]){
      const crop=cropResize(image,rect,102,dx,dy);
      const hit=crop&&readSmallNumber(crop,[0,0,1,1]);
      if(hit)hits.push(hit);
    }
    if(normal)hits.push(normal);
    if(!hits.length||hits.some(hit=>hit.value!==hits[0].value))return null;
    return hits.reduce((best,hit)=>hit.confidence>best.confidence?hit:best,hits[0]);
  }
  function inspect(image,regions,config={}){
    if(!regions||regions.length!==2)return {left:null,right:null,confidence:0,result:null};
    const L=readScore(image,regions[0],config),R=readScore(image,regions[1],config);
    const confidence=L&&R?Math.min(L.confidence,R.confidence):0;
    const result=L&&R&&confidence>=Math.max(.8,config.confidence||.8)?
      {left:L.value,right:R.value,confidence}:null;
    return {left:L,right:R,confidence,result};
  }
  function recognize(image,regions,config={}){
    return inspect(image,regions,config).result;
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
  const api={scoreBand,scoreRegions,readNumber,readSmallNumber,inspect,recognize,Stabilizer};
  if(typeof module!=='undefined'&&module.exports)module.exports=api;else root.ForgeSenderOCR=api;
})(typeof window!=='undefined'?window:globalThis);
