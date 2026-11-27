import React,{useEffect,useRef,useState} from 'react';
import {request} from './api.js';
import {canOfferConflictIde,configuredIdes,openConflictIde} from './conflict-ide.js';
import './conflict-ide.css';

export default function ConflictIde({run,user,environment,disabled}) {
  if(!canOfferConflictIde(run,user,environment,globalThis.location?.hostname,disabled))return null;
  return <IdeControls key={[run.id,environment.id,environment.revision,user.id].join(':')} runId={run.id} disabled={disabled}/>;
}

function IdeControls({runId,disabled}) {
  const [ides,setIdes]=useState([]),[ide,setIde]=useState('');
  const [busy,setBusy]=useState(false),[error,setError]=useState(''),[message,setMessage]=useState('');
  const [revision,setRevision]=useState(0);
  const pending=useRef(null);
  useEffect(()=>{
    const controller=new AbortController();
    setIdes([]);setIde('');setError('');setMessage('');
    request('/runs/'+encodeURIComponent(runId)+'/ide-options',{signal:controller.signal})
      .then(value=>{if(!controller.signal.aborted){const choices=configuredIdes(value);setIdes(choices);setIde(choices[0]?.id||'');}})
      .catch(err=>{if(!controller.signal.aborted)setError(err.message);});
    return ()=>controller.abort();
  },[runId,revision]);
  useEffect(()=>()=>pending.current?.abort(),[]);

  async function open() {
    if(busy||disabled||!ides.some(item=>item.id===ide))return;
    const controller=new AbortController();pending.current=controller;
    setBusy(true);setError('');setMessage('');
    try {
      const result=await openConflictIde(runId,ide,{signal:controller.signal});
      if(!controller.signal.aborted)setMessage(result.message);
    }catch(err){if(!controller.signal.aborted){setError(err.message);setIdes([]);}}
    finally{if(!controller.signal.aborted){pending.current=null;setBusy(false);}}
  }

  if(!ides.length&&!error)return null;
  return <div className="conflict-ide" aria-label="Resolver conflito na IDE">
    {ides.length>0&&<><div className="conflict-ide-actions">
      <label>IDE no servidor<select value={ide} onChange={event=>setIde(event.target.value)} disabled={disabled||busy}>
        {ides.map(item=><option key={item.id} value={item.id}>{item.label}</option>)}
      </select></label>
      <button className="secondary" disabled={disabled||busy} onClick={open}>{busy?'Solicitando abertura…':'Abrir na IDE'}</button>
    </div><p>A IDE abrirá neste servidor. Após corrigir, marque os arquivos e continue o cherry-pick conforme as instruções abaixo.</p></>}
    {message&&<p role="status">{message}</p>}
    {error&&<div className="conflict-ide-error" role="alert"><p>{error}</p>
      <button className="secondary small" disabled={disabled||busy} onClick={()=>setRevision(value=>value+1)}>Verificar IDEs novamente</button></div>}
  </div>;
}
