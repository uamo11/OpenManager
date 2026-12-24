// SVG path -> absolute segments, to place and split drawings.
const N={M:2,L:2,H:1,V:1,C:6,S:4,Q:4,T:2,A:7,Z:0};
function parse(d){const o=[];let i=0;const ws=()=>{while(i<d.length&&/[\s,]/.test(d[i]))i++};
 const num=()=>{ws();const m=/^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?/i.exec(d.slice(i));if(!m)throw Error('num at '+d.slice(i,i+20));i+=m[0].length;return +m[0]};
 const flag=()=>{ws();return +d[i++]};let c='';
 while(ws(),i<d.length){if(/[a-z]/i.test(d[i]))c=d[i++];else if(c=='M')c='L';else if(c=='m')c='l';
  const U=c.toUpperCase(),a=[];for(let k=0;k<N[U];k++)a.push(U=='A'&&(k==3||k==4)?flag():num());o.push([c,a])}return o}
function abs(d){let x=0,y=0,sx=0,sy=0;return parse(d).map(([c,a])=>{const U=c.toUpperCase(),r=c!=U;a=[...a];
  if(U=='H'){x=(r?x:0)+a[0];return['L',[x,y]]}if(U=='V'){y=(r?y:0)+a[0];return['L',[x,y]]}if(U=='Z'){x=sx;y=sy;return['Z',[]]}
  if(U=='A'){if(r){a[5]+=x;a[6]+=y}}else if(r)for(let k=0;k<a.length;k+=2){a[k]+=x;a[k+1]+=y}
  x=a[a.length-2];y=a[a.length-1];if(U=='M'){sx=x;sy=y}return[U,a]})}
const map=(seg,s,tx,ty)=>seg.map(([c,a])=>c=='A'?[c,[a[0]*s,a[1]*s,a[2],a[3],a[4],a[5]*s+tx,a[6]*s+ty]]:[c,a.map((v,k)=>v*s+(k%2?ty:tx))]);
const f=v=>String(+v.toFixed(2)).replace(/^(-?)0\./,'$1.');
const str=seg=>seg.map(([c,a])=>c+a.map(f).join(',')).join('');
const subs=seg=>{const o=[];for(const s of seg){if(s[0]=='M')o.push([]);o[o.length-1].push(s)}return o};
const box=seg=>{let b=[1e9,1e9,-1e9,-1e9];for(const[c,a]of seg)if(a.length){const pts=c=='A'?[a[5],a[6]]:a;for(let k=0;k<pts.length;k+=2){b=[Math.min(b[0],pts[k]),Math.min(b[1],pts[k+1]),Math.max(b[2],pts[k]),Math.max(b[3],pts[k+1])]}}return b};
module.exports={abs,map,str,subs,box};
