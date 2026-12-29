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

test('real conflict explains automatic continuation after saving the last file',()=>{
  const help=conflictGuidance({state:'CONFLICT',simulation:false,repositoryPath:'D:/repo-do-servidor'});
  assert.match(help.title,/aplicação/i);
  assert.match(help.introduction,/servidor/);
  assert.equal(help.repositoryPath,'D:/repo-do-servidor');
  assert.match(help.steps.join(' '),/continua automaticamente/);
  assert.match(help.steps.join(' '),/selecionados restantes/);
  assert.deepEqual(help.commands,[]);
  assert.equal(help.abortCommand,'');
  assert.match(help.abortExplanation,/desfaz todos os commits/);
  assert.match(help.abortExplanation,/impedindo o push/);
});

test('conflict help is hidden for other states and missing runs',()=>{
  for(const run of [null,{state:'RUNNING'},{state:'COMPLETED',simulation:true},{state:'FAILED'}])
    assert.equal(conflictGuidance(run),null);
});

test('failed and interrupted runs retain recovery when a commit is still in conflict',()=>{
  for(const state of ['FAILED','INTERRUPTED']){
    assert.ok(conflictGuidance({state,simulation:false,commits:[{state:'CONFLICT'}]}));
    assert.equal(conflictGuidance({state,simulation:false,commits:[{state:'APPLIED'}]}),null);
    assert.equal(conflictGuidance({state,simulation:true,commits:[{state:'CONFLICT'}]}),null);
  }
});
test('combined preparation failures expose their full details without offering merge for a discarded sandbox', async () => {
  const {combinedPreparationFailure} = await import('../src/helpers.js');
  const message = 'Não foi possível juntar a seleção.\nCONFLICT: arquivo.java';
  const run = {state:'FAILED',simulation:false,lines:['[date] PREPARACAO_CONJUNTA_FALHOU: '+message]};
  assert.equal(combinedPreparationFailure(run),message);
  assert.equal(combinedPreparationFailure({...run,simulation:true}),'');
  assert.equal(combinedPreparationFailure({...run,state:'COMPLETED'}),'');
  assert.equal(combinedPreparationFailure({...run,lines:[]}),'');
});
