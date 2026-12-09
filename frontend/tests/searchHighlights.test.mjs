import test from 'node:test';
import assert from 'node:assert/strict';
import {lineRelevance, pathRelevance, relevanceColor} from '../src/api/searchHighlights.ts';

test('every AI score gets a continuous shade, including zero and tiny scores',()=>{
  const scores=[0,.001,.2,.4,.6,.8,1];
  assert.equal(new Set(scores.map(relevanceColor)).size,scores.length);
  for(const relevance of scores)assert.equal(lineRelevance([{startLine:3,endLine:5,relevance}],4),relevance);
});
test('overlapping ranges and parent folders use the strongest relevance',()=>{
  assert.equal(lineRelevance([{startLine:2,endLine:5,relevance:.2},{startLine:4,endLine:8,relevance:.95}],4),.95);
  assert.equal(pathRelevance({'src/A.ts':.2,'src/B.ts':.95},'src',true),.95);
  assert.equal(pathRelevance({'src/A.ts':0},'src/A.ts',false),0);
});
test('unreviewed or invalid scores never get AI relevance colors',()=>{
  assert.equal(lineRelevance([{startLine:2,endLine:5}],3),undefined);
  assert.equal(relevanceColor(undefined),undefined);assert.equal(relevanceColor(NaN),undefined);
  assert.equal(relevanceColor(1.1),undefined);assert.equal(lineRelevance([{startLine:2,endLine:5,relevance:.8}],6),undefined);
});
