const mode=Number(document.body.dataset.id), ink=document.body.style.getPropertyValue('--ink')
const canvas=document.querySelector('canvas'), ctx=canvas.getContext('2d')
canvas.width=canvas.height=1000
const controls=document.querySelector('#controls'), out=document.querySelector('output')
let phase=0
function draw(ms){
 const t=ms/1200+phase
 ctx.setTransform(1,0,0,1,500,500)
 ctx.clearRect(-500,-500,1000,1000)
 ctx.strokeStyle=ink;ctx.fillStyle=ink
 const ring=(r,y=1)=>{ctx.beginPath();ctx.ellipse(0,0,r,r*y,0,0,7);ctx.stroke()}
 for(let i=0;i<90;i++){
  ctx.save()
  ctx.globalAlpha=.16+.76*(i%11)/10
  ctx.lineWidth=1.6
  if(mode===0){
   ctx.rotate(Math.PI/4);ctx.scale(1,.73)
   const s=100+i*3
   ctx.translate(25*Math.sin(i/19+t),25*Math.cos(i/19+t))
   ctx.strokeRect(-s,-s,s*2,s*2)
  }else if(mode===1||mode===4){
   ctx.rotate(i*.035+t*.14)
   ring(330+50*Math.sin(i*.1+t),mode===1?.24+.15*Math.cos(t+i/12):.68+.2*Math.sin(i/11+t))
  }else if(mode===2){
   ctx.rotate(i*Math.PI/45);ctx.fillRect(0,-340,8,60+120*Math.pow(Math.sin(i*.13+t),6))
  }else if(mode===3){
   ctx.translate(0,i*8-360)
   const x=245*Math.cos(i/11+t)
   ctx.fillRect(-Math.abs(x),0,Math.abs(x)*2,2)
   ctx.beginPath();ctx.arc(x,0,8,0,7);ctx.fill()
  }else{
   ctx.rotate(t*.36)
   ctx.strokeStyle=i%9===0?ink:'#a0a1b3'
   ctx.globalAlpha=.38+.24*Math.sin(i/4)
   ring(120+3.4*i)
  }
  ctx.restore()
 }
 if(mode===5){ctx.fillStyle=ink;ctx.beginPath();ctx.arc(0,0,115,0,7);ctx.fill();ctx.fillStyle='#131219';ctx.rotate(t*.36);ctx.font='bold 40px system-ui';ctx.fillText('ZOR',-42,-34);ctx.fillRect(-11,-11,22,22)}
}
const motion=matchMedia('(prefers-reduced-motion: reduce)')
let last=-100
function animate(t){if(t-last>40){draw(t);last=t}if(!motion.matches)requestAnimationFrame(animate)}
animate(0)
motion.onchange=()=>{if(!motion.matches)requestAnimationFrame(animate)}
function button(title,action){
 const el=document.createElement('button');el.textContent=title
 el.onclick=()=>{phase+=.6;draw(0);controls.querySelectorAll('button').forEach(b=>b.classList.toggle('active',el===b));action()}
 controls.append(el);return el
}
function pick(handler){

 const input=document.createElement('input');input.type='file';input.setAttribute('aria-label','Choose local file')
 async function load(file){if(!file)return;stopReplay();try{await handler(file)}catch{out.textContent='Cannot read this file. Check the format and try again.'}}
 input.onchange=()=>load(input.files[0]);controls.append(input)
 const area=document.querySelector('#lab')
 area.ondragover=e=>e.preventDefault()
 area.ondrop=e=>{e.preventDefault();load(e.dataTransfer.files[0])}
}
let stopReplay=()=>{}
function replay(lines){
 stopReplay()
 if(!lines.length)throw Error()
 controls.querySelectorAll('.replay').forEach(el=>el.remove())
 const range=document.createElement('input');range.type='range';range.className='replay'
 range.min=0;range.max=lines.length-1;range.value=0;range.setAttribute('aria-label','Replay position')
 controls.append(range)
 let timer
 const play=button('Play',()=>{
  if(timer){pause();return}
  if(+range.value===lines.length-1)range.value=0
  play.textContent='Pause'
  timer=setInterval(()=>{range.value=+range.value+1;range.oninput();if(+range.value===lines.length-1)pause()},700)
 })
 function pause(){clearInterval(timer);timer=null;play.textContent='Play'}
 stopReplay=pause;play.className='replay';play.disabled=lines.length===1
 range.oninput=()=>{out.textContent=(+range.value+1)+' / '+lines.length+'\n'+lines[range.value]}
 range.oninput()
}
const choices=mode===4?[['Flashlight','“Turn on flashlight”\nLocal command → flashlight on'],['Volume','“Volume down”\nLocal command → one step down'],['Explain','“Why is the sky blue?”\nOptional online text request → consent required']]:[['Lyrics','00:03   Pause the track.\n00:03   The lyric stays in place.\n00:04   Resume and follow the next line.'],['Sessions','Save the queue, playback position and shuffle order. Return to your mix later.'],['Library','Browse albums and playlists while the current song keeps playing.']]
 choices.forEach(([title,text],i)=>{const b=button(title,()=>out.textContent=text);if(!i)b.click()})
