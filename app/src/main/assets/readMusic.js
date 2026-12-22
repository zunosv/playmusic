// Read the public, rendered YouTube Music page. Never use search results for a radio.
(seed)=>{
 const radio=!!seed, url=new URL(location.href);
 if(url.hostname!=='music.youtube.com')return [];
 if(radio&&(url.searchParams.get('v')!==seed||url.searchParams.get('list')!=='RDAMVM'+seed))return [];
 const seen=new Set(),rows=[];
 function text(v){return v?.runs?.map(x=>x.text).join('')||v?.simpleText||''}
 function add(id,title,artist,duration){
  if(!/^[a-zA-Z0-9_-]{11}$/.test(id||'')||seen.has(id)||!title?.trim())return;
  seen.add(id);
  rows.push({id,title:title.trim().slice(0,200),artist:(artist?.trim()||'YouTube Music').slice(0,120),duration:(duration||'').trim().slice(0,10)})
 }
 const queue=document.querySelector('ytmusic-player-queue');
 if(radio&&queue){
  const data=queue.data?.content?.playlistPanelRenderer||queue.data?.playlistPanelRenderer||queue.data;
  for(const row of data?.contents||[]){
   const t=row.playlistPanelVideoRenderer||row.playlistPanelVideoWrapperRenderer?.primaryRenderer?.playlistPanelVideoRenderer;
   if(t)add(t.videoId,text(t.title),text(t.shortBylineText)||text(t.longBylineText),text(t.lengthText))
  }
 }
 const selector=radio?'ytmusic-player-queue-item,ytmusic-player-queue ytmusic-responsive-list-item-renderer':
  'ytmusic-responsive-list-item-renderer,ytmusic-two-row-item-renderer,ytmusic-list-item-renderer,ytmusic-multi-row-list-item-renderer';
 for(const card of document.querySelectorAll(selector)){
  if(!radio&&card.closest('ytmusic-player-queue,ytmusic-player-bar,[hidden]'))continue;
  const t=card.data?.playlistPanelVideoRenderer||card.data||{};
  const a=card.querySelector('a[href*="watch?"]');
  const href=a?.getAttribute('href');
  const id=t.videoId||t.playlistItemData?.videoId||t.navigationEndpoint?.watchEndpoint?.videoId||
    t.overlay?.musicItemThumbnailOverlayRenderer?.content?.musicPlayButtonRenderer?.playNavigationEndpoint?.watchEndpoint?.videoId||
    (href&&new URL(href,location.href).searchParams.get('v'));
  const title=text(t.title)||card.querySelector('.song-title,.title,.title-column,#video-title')?.textContent||a?.textContent;
  const artist=text(t.shortBylineText)||card.querySelector('.byline,.subtitle a,a[href*="channel/"],.secondary-flex-columns yt-formatted-string')?.textContent;
  add(id,title,artist,text(t.lengthText)||card.querySelector('.duration')?.textContent)
 }
 if(radio&&!rows.some(t=>t.id!==seed))return [];
 return rows.slice(0,60)
}
