const assert=require('node:assert/strict'),fs=require('fs');
const one={id:'kJQP7kiw5Fk',title:'test',artist:'Artist'},two={...one,id:'dQw4w9WgXcQ',title:'otro'};
const localStorage={getItem(k){return this[k]},setItem(k,v){this[k]=v},favorites:JSON.stringify([one]),recent:JSON.stringify([two]),mixes:JSON.stringify([[one,two]])};
const nodes={},document={querySelector:s=>nodes[s]??={textContent:''}},location={origin:'https://com.hector.musicalibre'};
const MutationObserver=class{observe(){}};
let fetch=async()=>({json:async()=>({})});
const YT={Player:class{constructor(id,o){this.events=o.events}loadVideoById(id){this.id=id}destroy(){}getDuration(){return 135}getCurrentTime(){return 22}}},window={YT};
eval(fs.readFileSync('app/src/main/assets/home.html','utf8').split('<script>')[1].split('</script>')[0]+`
;(async()=>{
const flush=()=>new Promise(r=>setImmediate(r));
await flush();
const song=(id,title,artist='Daddy Yankee')=>({id,title,artist});
const botz=song('abcdefghijk','Daddy Yankee - BOTZ (Video Oficial)');
const tracks=[botz,song('bcdefghijkl','BOTZ [Lyrics]'),song('cdefghijklm','BOTZ Remix'),song('defghijklmn','Gasolina'),song('efghijklmno','Lo que pasó, pasó'),song('fghijklmnop','Danza Kuduro','Don Omar'),song('ghijklmnopq','Otra canción','Otro cantante')];
const data=tracks=>({contents:tracks.map(t=>({videoRenderer:{videoId:t.id,title:{simpleText:t.title},ownerText:{runs:[{text:t.artist}]}}}))});
const calls=[];
fetch=async url=>{calls.push(url);return {json:async()=>data(tracks)}};
setForeground(false);feed=tracks;
typeAhead('bo');typeAhead('bot');typeAhead('botz');
assert.deepEqual(results.map(t=>t.id),[botz.id]);
await new Promise(done=>setTimeout(done,300));
assert.equal(calls.length,1);assert.equal(results.length,5);
start(botz);assert.equal(queue.length,1);await flush();
assert.equal(queue.length,5);assert.equal(queue[0].id,botz.id);
assert.notEqual(queue[1].artist,botz.artist);
assert(!calls.some(url=>decodeURIComponent(url).includes('BOTZ canciones similares')));
assert.equal(new Set(queue.map(t=>trackKey(t))).size,5);
const count=calls.length;typeAhead('botz');assert.equal(results.length,5);
await new Promise(done=>setTimeout(done,300));assert.equal(calls.length,count);
let finish;fetch=url=>new Promise(r=>finish=r);
const older=search('viejo');typeAhead('botz');
finish({json:async()=>data([two])});await older;
assert.equal(results[0].id,botz.id);
typeAhead('');assert.equal(results.length,0);
console.log('OK',queue.map(t=>t.title));process.exit(0)
})()`)
