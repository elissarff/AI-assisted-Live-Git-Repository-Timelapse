import test from 'node:test';
import assert from 'node:assert/strict';
import {searchHitsAtRevision,aiEvolutionMarkers} from '../src/api/searchNavigation.ts';

test('history highlights follow revision-specific ranges, including renamed paths', () => {
  const old = {sha:'old',path:'Before.ts',startLine:2,endLine:3}, next = {sha:'new',path:'After.ts',startLine:20,endLine:25};
  const result = {sha:'head',scope:'HISTORY',hits:[old,next]};
  assert.deepEqual(searchHitsAtRevision(result,'old'),[old]);
  assert.deepEqual(searchHitsAtRevision(result,'new'),[next]);
  assert.deepEqual(searchHitsAtRevision(result,'unsearched'),[]);
  assert.equal(result.hits.length,2,'navigation does not discard other revision results');
});
test('current-commit results keep their snapshot semantics', () => {
  const hit = {path:'A.ts',startLine:3,endLine:4};
  assert.deepEqual(searchHitsAtRevision({sha:'one',hits:[hit]},'one'),[hit]);
  assert.deepEqual(searchHitsAtRevision({sha:'one',hits:[hit]},'two'),[]);
  assert.deepEqual(searchHitsAtRevision(null,'one'),[]);
});

test('AI dots match the source revision opened by results, including before/deleted code, without score cutoff',()=>{
  const result={scope:'HISTORY',method:'AI_REVIEWED',sha:'head',hits:[
    {sha:'parent',changeSha:'change',path:'Deleted.ts',relevance:.2},
    {sha:'change',changeSha:'change',path:'After.ts',relevance:.95},
    {sha:'weak',changeSha:'weak',path:'Other.ts',relevance:0},
  ]};
  const markers=aiEvolutionMarkers(result);
  assert.deepEqual(markers.get('parent'),{count:1,relevance:.2});assert.deepEqual(markers.get('change'),{count:1,relevance:.95});
  assert.deepEqual(markers.get('weak'),{count:1,relevance:0});
});
test('unreviewed results and current-commit searches never produce evolution dots',()=>{
  assert.equal(aiEvolutionMarkers({scope:'HISTORY',method:'LOCAL',sha:'head',hits:[{sha:'head',relevance:.9}]}).size,0);
  assert.equal(aiEvolutionMarkers({scope:'COMMIT',method:'AI_REVIEWED',sha:'head',hits:[{sha:'head',relevance:.9}]}).size,0);
  assert.equal(aiEvolutionMarkers(null).size,0);
});
