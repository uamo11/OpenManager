// The Satin icons (3.8.4): rose copper folders, slate files and the app's own icons on slate tiles.
// Drawn by hand in a 96x96 space, colours included, so each goes to a VectorDrawable as it is.
// The small drawings on them are Phosphor's (MIT, PHOSPHOR_LICENSE), kept in phosphor.json.
//   node vectors.js            writes the drawables
//   node preview.js <folder>   pictures of all of them, on dark and on light (needs @resvg/resvg-js)
const fs=require('fs'),path=require('path');
const USED=JSON.parse(fs.readFileSync(path.join(__dirname,'phosphor.json'),'utf8'));
const glyph=(n,w='fill')=>{const d=USED[n+'-'+w];if(!d)throw Error('not in phosphor.json: '+n+'-'+w);return d};
const L=(x1,y1,x2,y2,...s)=>({t:'l',x1,y1,x2,y2,s});            // s: [offset, colour, alpha]
const R=(cx,cy,r,...s)=>({t:'r',cx,cy,r,s});
const p=(d,fill,o={})=>({d,fill,...o});
// ---- folder
const back='M9 23.5C9 18.8 12.3 15.5 17 15.500H33.6C36.3 15.5 38.4 16.4 40.2 18.2L44.4 22.4C45.7 23.7 47.2 24.3 49 24.3H79C83.7 24.3 87 27.6 87 32.3V60H9Z';
const front='M8 45.2C8 40.5 11.3 37.2 16 37.2H80C84.7 37.2 88 40.5 88 45.2V72C88 77 84.7 80.5 79.7 80.5H16.3C11.3 80.5 8 77 8 72Z';
const frontIn='M8.75 45.2C8.75 40.9 11.7 37.95 16 37.95H80C84.3 37.95 87.25 40.9 87.25 45.2V72C87.25 76.6 84.3 79.75 79.7 79.75H16.3C11.7 79.75 8.75 76.6 8.75 72Z';
const cBack=L(12,15,34,62,[0,'#C98A7B'],[.5,'#A5655A'],[1,'#7B433B']);
const cFront=L(20,37,66,82,[0,'#F2C8BB'],[.35,'#E0A595'],[.72,'#C67F71'],[1,'#AB6255']);
const cSheen=R(24,36,46,[0,'#FFFFFF',.34],[.6,'#FFFFFF',.07],[1,'#FFFFFF',0]);
const cRim=L(0,37.2,0,80.5,[0,'#FFF1EB',.95],[.2,'#FFE1D8',.28],[.7,'#FFD8CC',0],[1,'#FFD8CC',.2]);
const folderBack=[p(back,cBack),
 p('M9.7 38V23.7C9.7 19.3 12.7 16.2 17 16.2H33.5C36 16.2 37.9 17 39.6 18.7L43.8 22.9C45.3 24.4 47 25 49 25H79C83.2 25 86.3 28 86.3 32.3V38',null,{stroke:L(10,16,86,30,[0,'#F6CDC2',.85],[1,'#F3C6BA',.15]),sw:1.3})];
const sheets=[p('M17.5 32.6C17.5 30.6 18.8 29.3 20.8 29.3H75.2C77.2 29.3 78.5 30.6 78.5 32.6V50H17.5Z',L(0,29,0,38,[0,'#F0E2DD'],[1,'#CBB3AB'])),
 p('M14 37C14 34.7 15.6 33.2 17.8 33.2H78.2C80.4 33.2 82 34.7 82 37V54H14Z',L(0,33,0,40,[0,'#FFFFFF'],[1,'#DCCBC5']))];
const slot=p('M9 31.500H87V48H9Z',L(0,31.5,0,39,[0,'#451D16',0],[1,'#451D16',.5]));
const folderFront=[p(front,cFront),p(front,cSheen),p(frontIn,null,{stroke:cRim,sw:1.5})];
const cream=L(0,46,0,74,[0,'#FFFFFF'],[1,'#FFEAE2']);
const shadow=(g,c,a)=>[[2.6,.35],[1.5,.6]].map(([dy,k])=>p(g.d,c,{...g.o,ty:(g.o.ty||0)+dy,alpha:a*k}));
const ph=(n,w,size,cx,cy)=>({d:glyph(n,w),o:{s:size/256,tx:cx-size/2,ty:cy-size/2}});
const arrow={d:'M48 47L36.5 58.5M48 47L59.5 58.5M48 48V71.5',o:{}};
const lined=(g,stroke,sw,dy=0,alpha=1)=>p(g.d,null,{stroke,sw,round:1,ty:dy,alpha});
const folder=(g)=>[...folderBack,...sheets,slot,...folderFront,...(g?[...shadow(g,'#5E2A20',.5),p(g.d,cream,g.o)]:[])];
const icons={};
icons.directory=folder();
icons.parent_directory=[...folderBack,slot,...folderFront,lined(arrow,'#5E2A20',7,2.6,.17),lined(arrow,'#5E2A20',7,1.5,.3),lined(arrow,cream,7)];
for(const [k,g] of Object.entries({download:'download-simple',music:'music-notes',video:'film-strip',image:'image',document:'file-text',android:'android-logo'}))icons['folder_'+k]=folder(ph(g,k=='download'?'bold':'fill',32,48,59));
// ---- file
const sheet='M15 18C15 12.7 18.7 9 24 9H58.5L81 31.5V78C81 83.3 77.3 87 72 87H24C18.7 87 15 83.3 15 78Z';
const file=[p(sheet,L(20,9,72,88,[0,'#5B6375'],[.45,'#424959'],[1,'#2A2F3B'])),
 p('M58.5 31.5H81V46Z',L(70,31,63,44,[0,'#12151C',.5],[1,'#12151C',0])),
 p('M15.75 18C15.75 13.1 19.1 9.75 24 9.75H58.2L80.25 31.8V78C80.25 82.9 76.900 86.25 72 86.25H24C19.1 86.25 15.75 82.9 15.75 78Z',null,{stroke:L(16,9,46,87,[0,'#C6CFE2',.8],[.35,'#9AA5BC',.24],[1,'#8D98B0',.32]),sw:1.5}),
 p('M58.5 9L81 31.500H65C60.9 31.5 58.5 29.1 58.5 25Z',L(58,32,72,18,[0,'#9AA6BE'],[.6,'#6F7A92'],[1,'#5B657C'])),
 p('M59.3 11.5V25C59.3 28.7 61.3 30.7 65 30.7H78.5',null,{stroke:[ '#DCE3F0',.45],sw:1})];
const line=(y,w)=>`M29.3 ${y}H${27+w-2.3}A2.3 2.3 0 0 1 ${27+w-2.3} ${y+4.6}H29.3A2.3 2.3 0 0 1 29.3 ${y}Z`;
const C={green:['#BDEBB4','#5DB368'],amber:['#F8DBA2','#D09640'],violet:['#CDC6F5','#8478D6'],pink:['#F9BECF','#D8658C'],coral:['#F7BBAD','#D66C58'],gold:['#F5DFA5','#CDA246'],sky:['#B1DDF7','#4A98CA'],copper:['#F4CDB0','#CB8A5A'],teal:['#ACE4DD','#46A499'],lime:['#CAE8AE','#78AE4A'],blue:['#BBD2F8','#5A86CE'],mint:['#B0E6C4','#409F67'],cyan:['#A6E3E9','#3E98AA'],red:['#FAB5AC','#D55344'],orange:['#FBC6A9','#D96F3A'],steel:['#D3DAE7','#8793AB'],purple:['#D9C4F7','#8B62CB'],navy:['#B5CFFB','#4777CD']};
const grad=([a,b],x,y,s)=>L(x-s*.3,y-s*.45,x+s*.25,y+s*.45,[0,a],[1,b]);
const onFile=(g,c,x=48,y=60,s=46)=>[...file,...shadow(g,'#0C0F15',.6),p(g.d,grad(C[c],x,y,s),g.o)];
const G=(n,c,s=44,w='fill')=>onFile(ph(n,w,s,48,60),c,48,60,s);
// The letters of Phosphor's file-xxx, without the document they come with.
const {abs,map,str,subs,box}=require('./path.js');
const letters=(n,w,cx,cy)=>{const all=subs(abs(glyph('file-'+n,'bold'))).filter(q=>box(q)[1]>=130).flat();const b=box(all),s=Math.min(w/(b[2]-b[0]),19/(b[3]-b[1]));
 return {d:str(map(all,s,cx-s*(b[0]+b[2])/2,cy-s*(b[1]+b[3])/2)),o:{}}};
const T=(n,c)=>onFile(letters(n,48,48,60),c,48,60,34);
Object.assign(icons,{
 generic:[...file,p(line(46,30),'#8A96AF'),p(line(56,42),'#8A96AF'),p(line(66,22),'#8A96AF')],
 text:[...file,p(line(46,42),'#B3BDD1'),p(line(56,42),'#B3BDD1'),p(line(66,26),'#B3BDD1')],
 apk:G('android-logo','green',42),archive:G('package','amber'),arsc:G('stack','violet'),audio:G('music-notes','pink'),calendar:G('calendar-dots','coral'),
 certificate:G('seal-check','gold'),code:G('code','sky',46,'bold'),contact:G('user','copper'),database:G('database','teal'),dex:G('cpu','lime'),document:G('article','blue'),
 ebook:G('book-open','copper'),email:G('envelope-simple','blue'),excel:G('microsoft-excel-logo','mint'),font:G('text-aa','violet',48,'bold'),image:G('image','cyan'),pdf:T('pdf','red'),
 powerpoint:G('microsoft-powerpoint-logo','orange'),presentation:G('presentation-chart','amber'),sh:G('terminal-window','mint'),so:G('gear-six','steel'),spreadsheet:G('table','mint'),
 video:G('play','purple'),word:G('microsoft-word-logo','navy'),xml_mt:G('code-simple','amber',46,'bold'),elf:G('binary','steel'),
 json:G('brackets-curly','amber',46,'bold'),html:T('html','orange'),css:T('css','sky'),js:T('js','gold'),py:T('py','blue'),java:G('coffee','coral'),kt:G('brackets-angle','purple',46,'bold'),
 c:T('c','navy'),cpp:T('cpp','navy'),ts:T('ts','blue'),rust:T('rs','copper'),smali:G('tree-structure','lime'),md:T('md','steel'),config:G('sliders-horizontal','steel',44,'bold'),log:G('scroll','copper'),exe:G('windows-logo','sky'),
 iso:G('disc','violet'),sql:T('sql','teal'),svg:T('svg','pink'),key:G('key','gold'),dict:G('book-bookmark','teal'),backup:G('clock-counter-clockwise','cyan',46,'bold'),zip:T('zip','amber')
});
// ---- the app's own: the slate of the files as a tile, the drawing in its colour
const tile='M8 31C8 16.500 16.500 8 31 8H65C79.500 8 88 16.500 88 31V65C88 79.500 79.500 88 65 88H31C16.500 88 8 79.500 8 65Z';
const tileIn='M8.900 31C8.900 17 17 8.900 31 8.900H65C79 8.900 87.100 17 87.100 31V65C87.100 79 79 87.100 65 87.100H31C17 87.100 8.900 79 8.900 65Z';
const plate=[p(tile,L(18,8,76,88,[0,'#5B6375'],[.45,'#424959'],[1,'#2A2F3B'])),p(tile,R(26,8,56,[0,'#FFFFFF',.16],[1,'#FFFFFF',0])),
 p(tileIn,null,{stroke:L(20,8,60,88,[0,'#D3DBEA',.8],[.35,'#9AA5BC',.22],[1,'#8D98B0',.34]),sw:1.8})];
const onTile=(n,c,s=52,w='fill')=>{const g=ph(n,w,s,48,48);return [...plate,...shadow(g,'#0C0F15',.6),p(g.d,grad(C[c],48,48,s),g.o)]};
C.rose=['#F6D2C6','#C98072'];
const ui={tile:plate,root:onTile('tree-structure','rose'),internal:onTile('device-mobile','sky'),downloads:onTile('download-simple','mint',52,'bold'),androiddata:onTile('android-logo','green',50),
 addstorage:onTile('plus','rose',50,'bold'),apktool:onTile('wrench','amber'),installedapps:onTile('squares-four','violet'),runningapps:onTile('pulse','coral',54,'bold'),
 texteditor:onTile('note-pencil','blue'),terminal:onTile('terminal-window','teal'),connections:onTile('globe-hemisphere-west','cyan'),recyclebin:onTile('trash','red')};
// The bar: no tile, a copper that reads on black and on white.
const bar=(d,lineOnly)=>{const c=L(16,16,80,82,[0,'#D79A8B'],[1,'#A85D4F']);return [lineOnly?p(d,null,{stroke:c,sw:10,round:1}):p(d,c)]};
const bars={bar_back:bar('M58 20L31 48L58 76',1),bar_forward:bar('M38 20L65 48L38 76',1),bar_add:bar('M48 17V79M17 48H79',1),
 bar_swap:bar('M18 34H78M63 19L78 34L63 49M78 64H18M33 49L18 64L33 79'.replace('L63 49M78 64H18M33 49L18 64L33 79','M78 34L66 45M78 66H18M30 55L18 66L30 78'),1),
 bar_home:bar('M43.200 14.600C46 12 50 12 52.800 14.600L80 39.800C81.300 41 82 42.700 82 44.400V76C82 79.300 79.300 82 76 82H61C58.800 82 57 80.200 57 78V61C57 58.800 55.200 57 53 57H43C40.800 57 39 58.800 39 61V78C39 80.200 37.200 82 35 82H20C16.700 82 14 79.300 14 76V44.400C14 42.700 14.700 41 16 39.800Z')};
module.exports={icons,ui,bars,empty:{back:[...folderBack,p('M9 29H87V60H9Z',L(0,29,0,47,[0,'#451D16',0],[1,'#451D16',.62]))],front:folderFront},abs,map,str};
