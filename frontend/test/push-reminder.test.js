import test from 'node:test';
import assert from 'node:assert/strict';
import {rememberPush,forgetConfirmedPush} from '../src/push-reminder.js';

const run={id:'run',environmentId:'env',state:'COMPLETED',simulation:false,commits:[{state:'APPLIED'},{state:'EQUIVALENT'},{state:'APPLIED'}]};
const offer={runId:'run',head:'head',remote:'origin',targetBranch:'release'};

test('push reminders retain destination and count only commits actually applied',()=>{
  const state=rememberPush({},offer,run);
  assert.deepEqual(state.env,{...offer,environmentId:'env',appliedCount:2});
  assert.equal(rememberPush(state,null,run),state);
  assert.deepEqual(forgetConfirmedPush(state,offer),{});
});

test('simulations, cancellations, failures and already-present commits do not create push reminders',()=>{
  for(const variation of [{simulation:true},{state:'INTERRUPTED'},{state:'FAILED'},{state:'CONFLICT'},{commits:[{state:'PRESENT'}]}])
    assert.deepEqual(rememberPush({},offer,{...run,...variation}),{});
  assert.deepEqual(rememberPush({},{...offer,runId:'another'},run),{});
});

test('confirming a push cannot clear a newer reminder or a different environment',()=>{
  const previous=rememberPush({},offer,run);
  const newer=rememberPush(previous,{...offer,runId:'next',head:'new-head'},{...run,id:'next'});
  const both=rememberPush(newer,{...offer,runId:'other'},{...run,id:'other',environmentId:'another-env'});
  assert.deepEqual(forgetConfirmedPush(both,offer),both);
  const remaining=forgetConfirmedPush(both,{...offer,runId:'next',head:'new-head'});
  assert.equal(remaining.env,undefined);
  assert.equal(remaining['another-env'].runId,'other');
});
