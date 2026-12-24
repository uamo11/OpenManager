// Writes the Satin icons as VectorDrawables: with their gradients in drawable-v24 and, since Android
// 6 has no gradients in vectors, with flat colours in drawable. No bitmaps: sharp at every size, and
// Android keeps each one in memory at the size it is shown.
const fs=require('fs'),path=require('path');const A=require('./art.js');
const RES=path.join(__dirname,'../../../app/src/main/res');
const hex=(c,a=1)=>'#'+(a<1?Math.round(a*255).toString(16).padStart(2,'0').toUpperCase():'')+c.slice(1).toUpperCase();
const place=e=>e.s||e.tx||e.ty?A.str(A.map(A.abs(e.d),e.s||1,e.tx||0,e.ty||0)):A.str(A.abs(e.d));
const gradient=(at,f)=>`        <aapt:attr name="android:${at}">
            <gradient ${f.t=='l'?`android:type="linear" android:startX="${f.x1}" android:startY="${f.y1}" android:endX="${f.x2}" android:endY="${f.y2}"`:`android:type="radial" android:centerX="${f.cx}" android:centerY="${f.cy}" android:gradientRadius="${f.r}"`}>
${f.s.map(([o,c,a])=>`                <item android:offset="${o}" android:color="${hex(c,a)}" />`).join('\n')}
            </gradient>
        </aapt:attr>`;
// The colour in the middle of a gradient, mixing its two nearest stops.
function middle(f){const s=f.s;let i=1;while(i<s.length-1&&s[i][0]<.5)i++;const[a,b]=[s[i-1],s[i]],k=(.5-a[0])/(b[0]-a[0]);
 const ch=(c,n)=>parseInt(c.slice(1+2*n,3+2*n),16);const c='#'+[0,1,2].map(n=>Math.round(ch(a[1],n)*(1-k)+ch(b[1],n)*k).toString(16).padStart(2,'0')).join('');
 return[c,(a[2]??1)*(1-k)+(b[2]??1)*k]}
function element(e,flat){const attrs=[`android:pathData="${place(e)}"`],inner=[];
 for(const[at,f]of[['fillColor',e.fill],['strokeColor',e.stroke]]){if(!f)continue;
  if(typeof f=='string')attrs.push(`android:${at}="${hex(f)}"`);else if(Array.isArray(f))attrs.push(`android:${at}="${hex(...f)}"`);
  else if(flat){if(f.t=='r')return'';const[c,a]=middle(f);if(a<.06)return'';attrs.push(`android:${at}="${hex(c,a)}"`)}else inner.push(gradient(at,f))}
 if(e.stroke){attrs.push(`android:strokeWidth="${e.sw}"`);if(e.round)attrs.push('android:strokeLineCap="round"','android:strokeLineJoin="round"')}
 if(e.alpha!=null)attrs.push(`android:${e.fill?'fill':'stroke'}Alpha="${+e.alpha.toFixed(2)}"`);
 const head='    <path '+attrs.join('\n        ');return inner.length?head+'>\n'+inner.join('\n')+'\n    </path>':head+' />'}
function vector(list,flat,dp,box=[96,96]){return`<?xml version="1.0" encoding="utf-8"?>
<!-- Made by tools/icons/satin/vectors.js from art.js, with drawings of Phosphor (MIT): edit those, not this file. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"${flat?'':'\n    xmlns:aapt="http://schemas.android.com/aapt"'}
    android:width="${dp}dp"
    android:height="${dp*box[1]/box[0]}dp"
    android:viewportWidth="${box[0]}"
    android:viewportHeight="${box[1]}">
${list.map(e=>element(e,flat)).filter(Boolean).join('\n')}
</vector>
`}
const files={};
for(const[k,v]of Object.entries(A.icons))files[`filesatin_${k}_icon`]=[v,40];
for(const[k,v]of Object.entries(A.ui))files[`uisatin_${k}`]=[v,36];
for(const[k,v]of Object.entries(A.bars))files[`uisatin_${k}`]=[v,28];
for(const[k,v]of Object.entries(A.empty))files[`filesatin_empty_${k}`]=[v,96];
for(const d of['drawable','drawable-v24'])for(const f of fs.readdirSync(path.join(RES,d)))if(/^(file|ui)satin_/.test(f))fs.unlinkSync(path.join(RES,d,f));
for(const[k,[list,dp]]of Object.entries(files)){const full=vector(list,false,dp);fs.writeFileSync(path.join(RES,'drawable',k+'.xml'),vector(list,true,dp));
 if(full.includes('<gradient'))fs.writeFileSync(path.join(RES,'drawable-v24',k+'.xml'),full)}
console.log(Object.keys(files).length+' icons');
