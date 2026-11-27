import test from 'node:test';
import assert from 'node:assert/strict';
import {canOfferConflictIde, configuredIdes, openConflictIde} from '../src/conflict-ide.js';

const environment={id:'env',enabled:true,permissions:['APPLY']};
const user={id:'owner',group:'DEV'};
const run={id:'run',environmentId:'env',state:'CONFLICT',simulation:false,actor:{userId:'owner'}};

test('IDE controls require direct localhost, a real conflict and current applying ownership',()=>{
  for(const host of ['localhost','127.0.0.1','[::1]','::1'])
    assert.equal(canOfferConflictIde(run,user,environment,host),true);
  for(const host of ['100.64.4.4','192.168.1.10','server','localhost.example.com',''])
    assert.equal(canOfferConflictIde(run,user,environment,host),false);
  for(const changed of [{simulation:true},{state:'COMPLETED'},{state:'RUNNING'},{environmentId:'other'}])
    assert.equal(canOfferConflictIde({...run,...changed},user,environment,'localhost'),false);
  assert.equal(canOfferConflictIde(run,{id:'reader'}, {...environment,permissions:['REPORTS']},'localhost'),false);
  assert.equal(canOfferConflictIde(run,{id:'other',group:'DEV'},environment,'localhost'),false);
  assert.equal(canOfferConflictIde(run,user,{...environment,enabled:false},'localhost'),false);
  assert.equal(canOfferConflictIde(run,{id:'admin',group:'ADM'},environment,'localhost'),true);
  assert.equal(canOfferConflictIde(null,user,environment,'localhost'),false);
  assert.equal(canOfferConflictIde(run,null,environment,'localhost'),false);
  assert.equal(canOfferConflictIde(run,user,environment,'localhost',true),false);
  assert.equal(canOfferConflictIde(run,user,environment,'localhost',false),true);
});

test('unavailable IDEs are hidden and only the supported configured IDs can be selected',()=>{
  assert.deepEqual(configuredIdes({available:false,ides:[{id:'vscode',label:'VS Code'}]}),[]);
  assert.deepEqual(configuredIdes({available:true,ides:[{id:'shell',label:'Other'},{id:'eclipse'},{id:'vscode'},{id:'vscode'}]}),
    [{id:'eclipse',label:'Eclipse'},{id:'vscode',label:'VS Code'}]);
  assert.deepEqual(configuredIdes(null),[]);
});

test('opening sends an IDE identifier only and rejects unknown selections before requesting a launch',async()=>{
  const calls=[];
  const sender=async(...args)=>{calls.push(args);return {message:'Solicitação enviada.'};};
  assert.deepEqual(await openConflictIde('run','intellij',{},sender),{message:'Solicitação enviada.'});
  assert.deepEqual(calls,[['/runs/run/ide',{method:'POST',body:{ide:'intellij'}}]]);
  await assert.rejects(()=>openConflictIde('run','cmd.exe',{},sender),/IDE/);
  assert.equal(calls.length,1);
});
