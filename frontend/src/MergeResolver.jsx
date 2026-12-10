import {useEffect,useState} from 'react';
import {request} from './api.js';
import {hasPermission,isAdministrator} from './auth.js';
import './merge-resolver.css';

export default function MergeResolver({run,user,environment,disabled,onResolved}) {
  const eligible=run?.state==='CONFLICT' && !run.simulation && environment?.id===run.environmentId && environment.enabled &&
    user?.enabled!==false && hasPermission(user,environment,'APPLY') && (isAdministrator(user)||run.actor?.userId===user?.id);
  if(!eligible)return null;
  return <Resolver key={run.id} runId={run.id} disabled={disabled} onResolved={onResolved}/>;
}
function Resolver({runId,disabled,onResolved}) {
  const [files,setFiles]=useState(null),[choices,setChoices]=useState({}),[busy,setBusy]=useState(false),[error,setError]=useState(''),[message,setMessage]=useState('');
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
  const locked=disabled||busy;
  return <section className="merge-resolver" aria-label="Resolver merge">
    <h3>Resolver merge</h3>
    <p>Left (esquerda): branch de destino. Right (direita): commit aplicado. As partes sem conflito serão preservadas.</p>
    <div className="merge-actions"><button className="secondary small" disabled={locked} onClick={refresh}>Atualizar conflitos</button>
      <button className="secondary small" disabled={locked||!files?.length} onClick={()=>all('left')}>Aceitar todos Left</button>
      <button className="secondary small" disabled={locked||!files?.length} onClick={()=>all('right')}>Aceitar todos Right</button></div>
    {error&&<p role="alert">{error}</p>}{message&&<p role="status">{message}</p>}
    {files===null&&!error&&<p>Carregando conflitos…</p>}
    {files?.length===0&&<p>Todos os arquivos desta lista foram resolvidos. Acompanhe a continuação automática no log.</p>}
    {files?.map(file=><article className="merge-file" key={file.path}>
      <h4>{file.path}</h4>{file.unsupported?<p>{file.unsupported}</p>:<>
        <div className="merge-actions"><button className="secondary small" disabled={locked} onClick={()=>all('left',file)}>Todos Left neste arquivo</button>
          <button className="secondary small" disabled={locked} onClick={()=>all('right',file)}>Todos Right neste arquivo</button></div>
        {file.hunks.map((h,index)=><div className="merge-hunk" key={index}>
          <strong>Conflito {index+1}</strong><div className="merge-sides">
            {['left','right'].map(side=><div key={side} className={choices[file.path]?.[index]===side?'merge-side selected':'merge-side'}>
              <button className="secondary small" aria-pressed={choices[file.path]?.[index]===side} disabled={locked} onClick={()=>choose(file,index,side)}>Aceitar {side==='left'?'Left — destino':'Right — commit'}</button>
              <pre>{h[side]||'(trecho vazio)'}</pre>
            </div>)}
          </div>
          {choices[file.path]?.[index]&&<details><summary>Resultado do trecho</summary><pre>{h[choices[file.path][index]]||'(trecho vazio)'}</pre></details>}
        </div>)}
        <button className="primary small" disabled={locked||!file.hunks.every((_,i)=>choices[file.path]?.[i])} onClick={()=>save(file)}>Salvar arquivo resolvido</button>
      </>}
    </article>)}
  </section>;
}
