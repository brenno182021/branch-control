import test from 'node:test';
import assert from 'node:assert/strict';
import {mergeSideLabel,mergeSelectionSummary,abortCherryPick,combinePendingCommits,toGitMergeSide,mergeSideContent} from '../src/merge-actions.js';

test('selection identifies the accepted side and pending hunks for mixed and bulk choices',()=>{
  assert.match(mergeSideLabel('left'),/Left.*origem/);
  assert.match(mergeSideLabel('right'),/Right.*destino/);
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

test('combining an active run requests a new joint execution without changing the selected hashes in the browser',async()=>{
  const calls=[];const result={id:'joint-run',state:'RUNNING'};
  assert.equal(await combinePendingCommits('original',async(...args)=>{calls.push(args);return result;}),result);
  assert.deepEqual(calls,[['/runs/original/combine',{method:'POST'}]]);
});
test('sequence resolution sends the chosen side once and never combines commits',async()=>{
  const {acceptSequence}=await import('../src/merge-actions.js');
  for(const side of ['left','right']) {
    const calls=[];const result={id:'run',state:'RUNNING'};
    assert.equal(await acceptSequence('run',side,async(...args)=>{calls.push(args);return result;}),result);
    assert.deepEqual(calls,[['/runs/run/accept-sequence',{method:'POST',body:{side:toGitMergeSide(side)}}]]);
  }
  assert.throws(()=>acceptSequence('run','both',()=>assert.fail('invalid choice sent')),/Left ou Right/);
  await assert.rejects(()=>acceptSequence('run','right',async()=>{throw new Error('Estado mudou');}),/Estado mudou/);
});
test('Left displays and accepts origin while Right displays and retains destination',()=>{
  const hunk={left:'destination content',right:'origin content'};
  assert.equal(mergeSideContent(hunk,'left'),'origin content');
  assert.equal(mergeSideContent(hunk,'right'),'destination content');
  assert.deepEqual(['left','right','left'].map(toGitMergeSide),['right','left','right']);
  assert.throws(()=>toGitMergeSide('unknown'),/Left ou Right/);
});
