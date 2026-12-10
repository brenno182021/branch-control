import test from 'node:test';
import assert from 'node:assert/strict';
import {mergeSideLabel,mergeSelectionSummary,abortCherryPick} from '../src/merge-actions.js';

test('selection identifies the accepted side and pending hunks for mixed and bulk choices',()=>{
  assert.match(mergeSideLabel('left'),/Left.*destino/);
  assert.match(mergeSideLabel('right'),/Right.*commit/);
  const hunks=[{},{},{}];
  assert.deepEqual(mergeSelectionSummary(hunks),{left:0,right:0,pending:3});
  assert.deepEqual(mergeSelectionSummary(hunks,['left','right']),{left:1,right:1,pending:1});
  assert.deepEqual(mergeSelectionSummary(hunks,['right','right','right']),{left:0,right:3,pending:0});
  assert.deepEqual(mergeSelectionSummary(hunks,['left','left','left']),{left:3,right:0,pending:0});
});
test('cancel sends only a POST for the selected run and returns its updated state',async()=>{
  const result={id:'run',state:'INTERRUPTED'};
  const calls=[];
  assert.equal(await abortCherryPick('run',async(...args)=>{calls.push(args);return result;}),result);
  assert.deepEqual(calls,[['/runs/run/abort',{method:'POST'}]]);
});
test('cancel failures propagate so the screen can retain the resolution and show the cause',async()=>{
  await assert.rejects(()=>abortCherryPick('run',async()=>{throw new Error('Operação alterada');}),/Operação alterada/);
});
