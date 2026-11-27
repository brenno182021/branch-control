import {hasPermission, isAdministrator} from './auth.js';
import {request} from './api.js';

const labels={intellij:'IntelliJ IDEA',eclipse:'Eclipse',vscode:'VS Code'};

export function canOfferConflictIde(run,user,environment,hostname,disabled=false) {
  return Boolean(!disabled && user && user.enabled!==false && environment?.enabled && run?.id &&
    run.environmentId===environment.id && run.state==='CONFLICT' && run.simulation===false &&
    ['localhost','127.0.0.1','::1','[::1]'].includes(hostname?.toLowerCase()) &&
    hasPermission(user,environment,'APPLY') &&
    (isAdministrator(user) || run.actor?.userId===user.id));
}

export function configuredIdes(options) {
  if(!options?.available || !Array.isArray(options.ides))return [];
  return [...new Set(options.ides.map(ide=>ide.id).filter(id=>Object.hasOwn(labels,id)))]
    .map(id=>({id,label:labels[id]}));
}

export async function openConflictIde(runId,ide,options={},sender=request) {
  if(!Object.hasOwn(labels,ide))throw new Error('Selecione uma IDE disponível.');
  return sender('/runs/'+encodeURIComponent(runId)+'/ide',{...options,method:'POST',body:{ide}});
}
