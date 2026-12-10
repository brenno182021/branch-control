import {useEffect,useState} from 'react';
import {request} from './api.js';
import {hasPermission,isAdministrator} from './auth.js';
import './merge-resolver.css';
import {mergeSideLabel,mergeSelectionSummary,abortCherryPick} from './merge-actions.js';

export default function MergeResolver({run,user,environment,disabled,onResolved}) {
  const eligible=(['CONFLICT','FAILED','INTERRUPTED'].includes(run?.state) && run.commits?.some(c=>c.state==='CONFLICT')) && !run.simulation && environment?.id===run.environmentId && environment.enabled &&
    user?.enabled!==false && hasPermission(user,environment,'APPLY') && (isAdministrator(user)||run.actor?.userId===user?.id);
  if(!eligible)return null;
  return <Resolver key={run.id} runId={run.id} targetBranch={run.targetBranch} conflictCommit={run.commits.find(c=>c.state==='CONFLICT')} disabled={disabled} onResolved={onResolved}/>;
}
function Resolver({runId,targetBranch,conflictCommit,disabled,onResolved}) {
  const [files,setFiles]=useState(null),[choices,setChoices]=useState({}),[busy,setBusy]=useState(false),[error,setError]=useState(''),[message,setMessage]=useState('');
  const [confirmAbort,setConfirmAbort]=useState(false);
  const path='/runs/'+encodeURIComponent(runId)+'/conflicts';
  useEffect(()=>{
    const controller=new AbortController();
    request(path,{signal:controller.signal}).then(data=>{setFiles(data);setChoices({});}).catch(e=>{if(!controller.signal.aborted)setError(e.message);});
    return ()=>controller.abort();
  },[path]);
  async function refresh(){setBusy(true);setError('');try{setFiles(await request(path));setChoices({});}catch(e){setError(e.message);}finally{setBusy(false);}}
  function choose(file,index,side){setChoices(previous=>({...previous,[file.path]:Array.from({length:file.hunks.length},(_,i)=>i===index?side:previous[file.path]?.[i]||'')}));}
  function all(side,file){setChoices(previous=>({...previous,...Object.fromEntries((file?[file]:files||[]).filter(f=>!f.unsupported).map(f=>[f.path,f.hunks.map(()=>side)]))}));}
  async function save(file){
    setBusy(true);setError('');setMessage('');
    try{
      const updated=await request(path,{method:'POST',body:{path:file.path,version:file.version,choices:choices[file.path]}});
      setFiles(previous=>previous.filter(f=>f.path!==file.path));
      setMessage('Arquivo salvo. O cherry-pick continua automaticamente quando todos os conflitos estiverem resolvidos.');
      onResolved?.(updated);
    }catch(e){setError(e.message);}finally{setBusy(false);}
  }
  async function continueMerge(){
    setBusy(true);setError('');
    try {
      const updated=await request('/runs/'+encodeURIComponent(runId)+'/continue',{method:'POST'});
      onResolved?.(updated);
      if(updated.state==='CONFLICT')setError('O Git não conseguiu continuar. Confira a causa no log e tente novamente.');
    } catch(e){setError(e.message);}finally{setBusy(false);}
  }
  async function abort(){
    setBusy(true);setError('');
    try { const updated=await abortCherryPick(runId);setConfirmAbort(false);onResolved?.(updated); }
    catch(e){setError(e.message);}finally{setBusy(false);}
  }
  const locked=disabled||busy;
  return <section className="merge-resolver" aria-label="Resolver merge">
    <h3>Resolver merge</h3>
    <p>Left (esquerda): branch de destino. Right (direita): commit aplicado. As partes sem conflito serão preservadas.</p>
    <p className="merge-context">Destino: <strong>{targetBranch}</strong><br/>Commit aplicado: <code>{conflictCommit?.hash?.slice(0,12)}</code> {conflictCommit?.message}</p>
    <div className="merge-actions"><button className="secondary small" disabled={locked} onClick={refresh}>Atualizar conflitos</button>
      <button className="secondary small" disabled={locked||!files?.length} onClick={()=>all('left')}>Aceitar todos Left</button>
      <button className="secondary small" disabled={locked||!files?.length} onClick={()=>all('right')}>Aceitar todos Right</button>
      <button className="merge-abort small" disabled={locked||confirmAbort} onClick={()=>setConfirmAbort(true)}>Cancelar cherry-pick</button></div>
    {confirmAbort&&<div className="merge-abort-confirm" role="group" aria-label="Confirmar cancelamento do cherry-pick">
      <strong>Cancelar o cherry-pick atual?</strong>
      <p>As alterações e resoluções do commit atual serão descartadas. Os commits anteriores já aplicados serão mantidos, e a sequência será interrompida.</p>
      <div className="merge-actions"><button className="secondary small" disabled={locked} onClick={()=>setConfirmAbort(false)}>Voltar à resolução</button>
        <button className="merge-abort small" disabled={locked} onClick={abort}>Sim, cancelar cherry-pick</button></div>
    </div>}
    {error&&<p role="alert">{error}</p>}{message&&<p role="status">{message}</p>}
    {files===null&&!error&&<p>Carregando conflitos…</p>}
    {files?.length===0&&<div><p>Os arquivos já foram marcados como resolvidos. Continue a execução abaixo, preservando os commits selecionados.</p>
      <button className="primary small" disabled={locked} onClick={continueMerge}>Continuar cherry-pick</button></div>}
    {files?.map(file=><article className="merge-file" key={file.path}>
      <h4>{file.path}</h4>{!file.unsupported&&<FileSelection file={file} choices={choices[file.path]}/>}{file.unsupported?<p>{file.unsupported}</p>:<>
        <div className="merge-actions"><button className="secondary small" disabled={locked} onClick={()=>all('left',file)}>Todos Left neste arquivo</button>
          <button className="secondary small" disabled={locked} onClick={()=>all('right',file)}>Todos Right neste arquivo</button></div>
        {file.hunks.map((h,index)=><div className="merge-hunk" key={index}>
          <div className="merge-hunk-heading"><strong>Conflito {index+1}</strong>
            <span role="status" className={choices[file.path]?.[index]?'merge-choice-badge':'merge-choice-pending'}>
              {choices[file.path]?.[index]?'✓ Aceito: '+mergeSideLabel(choices[file.path][index]):'Escolha Left ou Right'}
            </span></div><div className="merge-sides">
            {['left','right'].map(side=><div key={side} className={'merge-side'+(choices[file.path]?.[index]===side?' selected':choices[file.path]?.[index]?' not-selected':'')}>
              <button className="secondary small" aria-pressed={choices[file.path]?.[index]===side} disabled={locked} onClick={()=>choose(file,index,side)}>{choices[file.path]?.[index]===side?'ACEITO: ':'Aceitar '}{mergeSideLabel(side)}</button>
              {choices[file.path]?.[index]&&<span className="merge-side-status">{choices[file.path][index]===side?'Este conteúdo será mantido':'Este lado não será usado neste trecho'}</span>}
              <pre>{h[side]||'(trecho vazio)'}</pre>
            </div>)}
          </div>
          {choices[file.path]?.[index]&&<details open><summary>Resultado aceito — {mergeSideLabel(choices[file.path][index])}</summary><pre>{h[choices[file.path][index]]||'(trecho vazio)'}</pre></details>}
        </div>)}
        <button className="primary small" disabled={locked||!file.hunks.every((_,i)=>choices[file.path]?.[i])} onClick={()=>save(file)}>Salvar arquivo resolvido</button>
      </>}
    </article>)}
  </section>;
}

function FileSelection({file,choices}) {
  const summary=mergeSelectionSummary(file.hunks,choices);
  return <p className="merge-file-summary" role="status">{summary.left} Left aceito(s) · {summary.right} Right aceito(s) · {summary.pending} pendente(s)
    <span>As escolhas serão gravadas ao clicar em “Salvar arquivo resolvido”.</span></p>;
}
