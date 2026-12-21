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
const third={...one,id:'JGwWNGJdvx8'};
playList([one,two,third],1,'Prueba');
editQueue(third.id,-2);
assert.deepEqual(queue,[third,one,two]);assert.equal(current,two);
editQueue(two.id,0);assert.equal(queue.length,3);
editQueue(one.id,0);assert.deepEqual(queue,[third,two]);
editQueue(two.id,-1);assert.equal(queue[0],current);
jumpTo(third.id);assert.equal(current,third);
jumpTo('missing');assert.equal(current,third);
console.log('Queue OK');process.exit(0)
})()`)
