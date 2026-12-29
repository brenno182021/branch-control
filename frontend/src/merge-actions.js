import {request} from './api.js';
export const mergeSideLabel=side=>side==='left'?'Left — branch de destino':side==='right'?'Right — commit aplicado':'Aguardando seleção';
export function mergeSelectionSummary(hunks,choices=[]) {
  const selected=choices.slice(0,hunks.length);
  const left=selected.filter(c=>c==='left').length,right=selected.filter(c=>c==='right').length;
  return {left,right,pending:hunks.length-left-right};
}
export function abortCherryPick(runId,api=request) {
  return api('/runs/'+encodeURIComponent(runId)+'/abort',{method:'POST'});
}

export function acceptSequence(runId,side,api=request) {
  if (!['left','right'].includes(side)) throw new Error('Selecione Left ou Right.');
  return api('/runs/'+encodeURIComponent(runId)+'/accept-sequence',{method:'POST',body:{side}});
}

export function combinePendingCommits(runId,api=request) {
  return api('/runs/'+encodeURIComponent(runId)+'/combine',{method:'POST'});
}
