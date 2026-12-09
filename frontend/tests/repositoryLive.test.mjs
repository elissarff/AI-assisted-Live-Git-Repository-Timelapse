import test from 'node:test';
import assert from 'node:assert/strict';
import {connectRepositoryLive,repositorySocketUrl,liveSelection} from '../src/api/repositoryLive.ts';

const flush=()=>new Promise(resolve=>setImmediate(resolve));
function fixture(refresh=async()=>{}) {
 const timers=new Map();let next=0;const sockets=[],states=[];
 const controller=connectRepositoryLive({repository:'repo',url:'wss://example.test/live',refresh,state:s=>states.push(s),random:()=>0,
  schedule:(fn,delay)=>{timers.set(++next,{fn,delay});return next},cancel:id=>timers.delete(id),
  socket:()=>{const socket={close(){},onopen:null,onmessage:null,onclose:null,onerror:null};sockets.push(socket);return socket}});
 const run=delay=>{const found=[...timers].find(([,t])=>t.delay===delay);assert.ok(found,'expected timer '+delay);timers.delete(found[0]);found[1].fn()};
 const message=(socket=sockets.at(-1))=>socket.onmessage?.({data:JSON.stringify({type:'repository.updated',repositoryId:'repo'})});
 return {controller,sockets,states,timers,run,message};
}
test('uses the deployed host with WSS and the configured local API with WS',()=>{
 assert.equal(repositorySocketUrl('','https://gitlapse.dev/repositories/x','repo'),'wss://gitlapse.dev/api/repositories/repo/live');
 assert.equal(repositorySocketUrl('http://localhost:8080','http://localhost:5173','repo'),'ws://localhost:8080/api/repositories/repo/live');
});
test('refreshes on connect and coalesces a push burst',async()=>{
 let calls=0;const f=fixture(async()=>{calls++});
 f.sockets[0].onopen();for(let i=0;i<20;i++)f.message();
 f.run(300);await flush();assert.equal(calls,1);assert.equal(f.states.at(-1),'live');f.controller.stop();
});
test('a push during an in-flight refresh is not lost and refreshes remain serial',async()=>{
 let calls=0,release;const f=fixture(async()=>{calls++;if(calls===1)await new Promise(resolve=>release=resolve)});
 f.sockets[0].onopen();f.run(300);assert.equal(calls,1);
 f.message();f.message();assert.equal(f.timers.size,0);release();await flush();assert.equal(calls,2);f.controller.stop();
});
test('reconnect catches missed updates; cleanup cancels reconnect and late events',async()=>{
 let calls=0;const f=fixture(async()=>{calls++});
 f.sockets[0].onopen();f.run(300);await flush();
 f.sockets[0].onclose({code:1006});assert.equal(f.states.at(-1),'reconnecting');f.run(1000);
 f.sockets[1].onopen();f.run(300);await flush();assert.equal(calls,2);
 f.sockets[1].onclose({code:1006});f.controller.stop();assert.equal(f.timers.size,0);assert.equal(f.sockets[1].onmessage,null);
});
test('malformed or other repository frames do not refresh',async()=>{
 const f=fixture();f.sockets[0].onmessage({data:'invalid'});f.sockets[0].onmessage({data:JSON.stringify({type:'repository.updated',repositoryId:'other'})});
 assert.equal(f.timers.size,0);f.controller.stop();
});
test('live tail follows append, historical/playback selections remain stable, and force-push handles a missing commit',()=>{
 const history=[{sha:'a'},{sha:'b'},{sha:'c'}];
 assert.equal(liveSelection(history,'b','b',false),2);
 assert.equal(liveSelection(history,'a','b',false),0);
 assert.equal(liveSelection(history,'b','b',true),1);
 assert.equal(liveSelection(history,'removed','b',false),2);
 assert.equal(liveSelection([],'a','a',false),0);
});

test('a transient refresh failure retries even if no more pushes arrive',async()=>{
 let calls=0;const f=fixture(async()=>{if(++calls===1)throw Error('temporary HTTP failure')});
 f.sockets[0].onopen();f.run(300);await flush();assert.equal(calls,1);
 f.run(2000);await flush();assert.equal(calls,2);f.controller.stop();assert.equal(f.timers.size,0);
});
