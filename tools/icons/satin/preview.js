const A=require('./art.js');const {icons,ui,bars}=A;const fs=require('fs'),path=require('path');const {Resvg}=require('@resvg/resvg-js');
let id=0;function paint(f,defs,at){if(f==null)return `${at}="none"`;if(typeof f=='string')return `${at}="${f}"`;if(Array.isArray(f))return `${at}="${f[0]}" ${at}-opacity="${f[1]}"`;
 const k='g'+(id++);const st=f.s.map(([o,c,a=1])=>`<stop offset="${o}" stop-color="${c}" stop-opacity="${a}"/>`).join('');
 defs.push(f.t=='l'?`<linearGradient id="${k}" gradientUnits="userSpaceOnUse" x1="${f.x1}" y1="${f.y1}" x2="${f.x2}" y2="${f.y2}">${st}</linearGradient>`:`<radialGradient id="${k}" gradientUnits="userSpaceOnUse" cx="${f.cx}" cy="${f.cy}" r="${f.r}">${st}</radialGradient>`);return `${at}="url(#${k})"`}
// Everything placed in the 96x96 space already, as the VectorDrawable will have it.
const place=e=>e.s||e.tx||e.ty?A.str(A.map(A.abs(e.d),e.s||1,e.tx||0,e.ty||0)):A.str(A.abs(e.d));
function svg(list){const defs=[];const b=list.map(e=>`<path d="${place(e)}" ${paint(e.fill,defs,'fill')} ${e.stroke?paint(e.stroke,defs,'stroke')+` stroke-width="${e.sw}"`+(e.round?' stroke-linecap="round" stroke-linejoin="round"':''):''} opacity="${e.alpha??1}"/>`).join('');return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96"><defs>${defs.join('')}</defs>${b}</svg>`}
const png=(s,w)=>new Resvg(s,{fitTo:{mode:'width',value:w}}).render().asPng();
function sheet(set,out,bg,cols,size,cell){const n=Object.keys(set),rows=Math.ceil(n.length/cols);let o=`<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="${cols*cell}" height="${rows*cell}"><rect width="100%" height="100%" fill="${bg}"/>`;
 n.forEach((k,i)=>{o+=`<image x="${(i%cols)*cell+(cell-size)/2}" y="${Math.floor(i/cols)*cell+(cell-size)/2}" width="${size}" height="${size}" href="data:image/png;base64,${png(svg(set[k]),size).toString('base64')}"/>`});fs.writeFileSync(out,new Resvg(o+'</svg>').render().asPng())}
module.exports={svg,png,sheet,place};
if(require.main===module){const to=n=>path.join(process.argv[2]||'.',n);
 for(const[t,b]of[['dark','#000'],['light','#FAFAFA']]){sheet(icons,to(`satin_files_${t}.png`),b,10,96,116);sheet({...ui,...bars},to(`satin_app_${t}.png`),b,9,96,124)}}
