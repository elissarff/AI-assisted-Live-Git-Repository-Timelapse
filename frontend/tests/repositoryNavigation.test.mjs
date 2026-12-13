import test from 'node:test';
import assert from 'node:assert/strict';
import {repositoryNavigation} from '../src/api/repositoryNavigation.ts';

test('disconnected or invalid installation sessions return home',()=>{
  for(const value of [null,'',' ','0','-1','NaN','undefined','1.5','9007199254740992'])
    assert.deepEqual(repositoryNavigation(value),{href:'/home',label:'Back to home'});
});
test('connected sessions return to their installation repository list',()=>{
  assert.deepEqual(repositoryNavigation(' 12345 '),{href:'/repositories?installationId=12345',label:'All repositories'});
});
