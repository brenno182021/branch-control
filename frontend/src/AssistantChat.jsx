import React,{useEffect,useRef,useState} from 'react';
import {request} from './api.js';
import {assistantScope,buildAssistantMessage} from './assistant.js';
import './assistant.css';

export default function AssistantChat({context,environmentName}) {
  const [open,setOpen]=useState(false),[status,setStatus]=useState(null),[loading,setLoading]=useState(false);
  const [messages,setMessages]=useState([]),[draft,setDraft]=useState(''),[busy,setBusy]=useState(false),[error,setError]=useState('');
  const pending=useRef(null),generation=useRef(0),lastMessage=useRef(null);
  const scope=assistantScope(context);
  useEffect(()=>{
    generation.current++;pending.current?.abort();pending.current=null;
    setMessages([]);setDraft('');setError('');setBusy(false);
    return()=>{generation.current++;pending.current?.abort();};
  },[scope]);
  useEffect(()=>{
    if(!open)return;
    const controller=new AbortController();setLoading(true);setError('');
    request('/assistant/status',{signal:controller.signal}).then(value=>{
      if(!controller.signal.aborted)setStatus(value);
    }).catch(err=>{if(!controller.signal.aborted){setStatus(null);setError(err.message);}})
      .finally(()=>{if(!controller.signal.aborted)setLoading(false);});
    return()=>controller.abort();
  },[open]);
  useEffect(()=>{if(open)lastMessage.current?.scrollIntoView({block:'nearest'});},[messages,busy,open]);

  async function send(event) {
    event.preventDefault();if(busy||loading||!status?.enabled)return;
    let body;try{body=buildAssistantMessage(context,messages,draft);}catch(err){setError(err.message);return;}
    const version=++generation.current,controller=new AbortController();pending.current=controller;
    setBusy(true);setError('');setDraft('');
    setMessages(old=>[...old,{role:'user',content:body.message}]);
    try {
      const result=await request('/assistant/chat',{method:'POST',body,signal:controller.signal});
      if(!controller.signal.aborted&&generation.current===version)
        setMessages(old=>[...old,{role:'assistant',content:result.answer}]);
    }catch(err){if(!controller.signal.aborted&&generation.current===version)setError(err.message);}
    finally{if(generation.current===version){pending.current=null;setBusy(false);}}
  }

  return <div className="assistant-widget">
    {!open&&<button className="primary assistant-launcher" aria-expanded="false" aria-controls="local-assistant" onClick={()=>setOpen(true)}>
      <svg width="20" height="20" viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M20 11a8 8 0 0 1-8 8H5l-3 3V11a9 9 0 0 1 18 0Z" stroke="currentColor" strokeWidth="1.6"/><path d="M7 10h8M7 14h5" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round"/></svg>
      Assistente local</button>}
    {open&&<aside id="local-assistant" className="assistant-panel" aria-label="Assistente local">
      <header><div><strong>Assistente local</strong><span>{environmentName||'Ajuda sobre o Branch Control'}</span></div>
        <button className="secondary small" aria-label="Fechar assistente" onClick={()=>setOpen(false)}>×</button></header>
      <div className="assistant-messages" role="log" aria-live="polite" aria-busy={busy}>
        {!messages.length&&<div className="assistant-welcome"><p>Pergunte sobre as etapas, os avisos ou a execução selecionada.</p>
          <p>A conversa recomeça quando você muda de ambiente, prévia ou execução.</p>
          <div className="assistant-suggestions">{['Como comparar e simular?','Quais são os requisitos para aplicar?',...(context.runId?['Explique o resultado desta execução.']:[])].map(question=>
            <button key={question} className="secondary small" disabled={busy||loading||!status?.enabled} onClick={()=>setDraft(question)}>{question}</button>)}</div></div>}
        {messages.map((message,index)=><div key={index} className={'assistant-message '+message.role}>
          <strong>{message.role==='user'?'Você':'Assistente'}</strong><p>{message.content}</p></div>)}
        {busy&&<p role="status" className="assistant-thinking">A IA local está preparando a resposta…</p>}
        <div ref={lastMessage}/>
      </div>
      {loading&&<p className="assistant-info" role="status">Consultando a configuração…</p>}
      {!loading&&status&&!status.enabled&&<p className="assistant-info" role="status">{status.message||'A IA local ainda não foi habilitada. Peça ao administrador para configurá-la.'}</p>}
      {error&&<div className="assistant-error" role="alert">{error}</div>}
      <form onSubmit={send}><label htmlFor="assistant-question">Sua pergunta</label>
        <textarea id="assistant-question" value={draft} maxLength={2000} rows={3} placeholder="Como faço o próximo passo?" disabled={busy||loading||!status?.enabled} onChange={event=>setDraft(event.target.value)}
          onKeyDown={event=>{if(event.key==='Enter'&&!event.shiftKey){event.preventDefault();event.currentTarget.form.requestSubmit();}}}/>
        <div className="assistant-form-actions"><small>{status?.enabled?status.model:'IA no servidor'} · {draft.length}/2000</small>
          <button className="primary small" disabled={busy||loading||!status?.enabled||!draft.trim()}>Enviar</button></div>
      </form>
    </aside>}
  </div>;
}
