import test from 'node:test';
import assert from 'node:assert/strict';
import {conflictGuidance} from '../src/helpers.js';

test('simulation conflict explains discarded copy and guides a new simulation',()=>{
  const help=conflictGuidance({state:'CONFLICT',simulation:true,repositoryPath:'D:/repo-do-servidor'});
  assert.match(help.title,/simulação/i);
  assert.match(help.introduction,/temporária/);
  assert.match(help.introduction,/descartada/);
  assert.match(help.steps.join(' '),/seleção/);
  assert.match(help.steps.join(' '),/simule novamente/i);
  assert.equal(help.repositoryPath,undefined);
  assert.equal(help.abortCommand,undefined);
  assert.deepEqual(help.commands,[]);
  assert.doesNotMatch(JSON.stringify(help),/git add|--continue|--abort|D:\/repo-do-servidor/);
});

test('real conflict retains manual recovery instructions in the server checkout',()=>{
  const help=conflictGuidance({state:'CONFLICT',simulation:false,repositoryPath:'D:/repo-do-servidor'});
  assert.match(help.title,/aplicação/i);
  assert.match(help.introduction,/servidor/);
  assert.equal(help.repositoryPath,'D:/repo-do-servidor');
  assert.ok(help.commands.includes('git status'));
  assert.ok(help.commands.includes('git cherry-pick --continue'));
  assert.equal(help.abortCommand,'git cherry-pick --abort');
  assert.match(help.abortExplanation,/anteriores/);
});

test('conflict help is hidden for other states and missing runs',()=>{
  for(const run of [null,{state:'RUNNING'},{state:'COMPLETED',simulation:true},{state:'FAILED'}])
    assert.equal(conflictGuidance(run),null);
});
