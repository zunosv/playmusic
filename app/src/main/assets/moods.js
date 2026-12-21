// Read the active public shelf. Ignore the player, navigation and hidden shelves.
(name,playlist,attempt)=>{
 const norm=s=>String(s||'').normalize('NFD').replace(/[\u0300-\u036f]/g,'').trim().toLowerCase();
 const labels={
  'Actívate':['activate','energize','energia','energia al maximo'],
  'Para sentirte bien':['para sentirte bien','feel good','feel-good','buen humor'],
  'Relajación':['relajacion','relax','chill','relajate'],
  'Entrenamiento':['entrenamiento','entrenar','workout','ejercicio','fitness'],
  'Fiesta':['fiesta','party'],
  'Romance':['romance','romantica','romantico'],
  'Concentración':['concentracion','focus','concentrate'],
  'Viajes':['viajes','commute','viaje','trayectos','en camino'],
  'Sueño':['sueno','sleep','dormir','para dormir']
 };
 if(!labels[name])return null;
 const visible=n=>!n.closest('[hidden],[aria-hidden="true"]')&&n.getClientRects().length;
 const root=Array.from(document.querySelectorAll('ytmusic-browse-response')).find(visible)||document;
 const links=()=>Array.from(root.querySelectorAll('a[href*="watch?"],a[href*="playlist?"]')).filter(visible);
 const signature=()=>links().slice(0,12).map(a=>a.href).join('|');
 if(!playlist){
  const chips=document.querySelectorAll('ytmusic-chip-cloud-chip-renderer,ytmusic-chip-renderer,yt-chip-cloud-chip-renderer,ytmusic-chip-cloud-renderer button,ytmusic-chip-cloud-renderer a,ytmusic-chip-cloud-renderer yt-formatted-string,ytmusic-chip-cloud-renderer button-view-model,yt-chip-cloud-renderer button,[role="tab"],button[aria-pressed]');
  const chip=Array.from(chips).find(c=>visible(c)&&[c.textContent,c.getAttribute('aria-label')].some(t=>labels[name].includes(norm(t))));
  const state=window.__playMusicMood;
  if(!state||state.name!==name){
   if(!chip){
    if(state&&attempt>=4)return 'reload';
    if(!state&&attempt>=9&&chips.length>=4)return 'missing';
    return null
   }
   const active=chip.hasAttribute('selected')||chip.getAttribute('aria-pressed')==='true'||chip.getAttribute('aria-selected')==='true';
   window.__playMusicMood={name,before:signature(),active,at:Date.now()};
   if(!active)(chip.querySelector('button,a,[role="button"]')||chip).click();
   return null
  }
  if(!state.active&&(Date.now()-state.at<350||signature()===state.before))return null;
 }
 const rows=[],seen=new Set();
 let list='';
 for(const a of links()){
  const url=new URL(a.href,location.href);
  if(url.hostname!=='music.youtube.com')continue;
  if(url.pathname==='/playlist'&&!list)list=url.searchParams.get('list')||'';
  const id=url.searchParams.get('v');
  if(!/^[\w-]{11}$/.test(id||'')||seen.has(id))continue;
  const card=a.closest('ytmusic-responsive-list-item-renderer,ytmusic-two-row-item-renderer,ytmusic-list-item-renderer,ytmusic-playlist-panel-video-renderer,ytmusic-multi-row-list-item-renderer');
  if(!card)continue;
  const title=(card.querySelector('.title a,.title-column a,yt-formatted-string.title,#video-title')?.textContent||a.textContent||a.title||'').trim();
  if(!title)continue;
  const artist=(card.querySelector('a[href*="channel/"],a[href*="browse/UC"],.subtitle a,.secondary-flex-columns yt-formatted-string')?.textContent||'YouTube Music').trim();
  const duration=card.querySelector('.fixed-columns yt-formatted-string,.duration')?.textContent?.trim()||'';
  seen.add(id);rows.push({id,title:title.slice(0,180),artist:artist.slice(0,100),duration:duration.slice(0,10)});
  if(rows.length>=54)break
 }
 if(rows.length>=9||rows.length&&attempt>=7)return rows;
 if(!playlist&&!rows.length&&attempt>=6&&/^[\w-]{10,100}$/.test(list))return list;
 if(attempt%3===2)window.scrollBy(0,500);
 return null
}
