import React, {useEffect, useMemo, useRef, useState} from 'react';
import {hasExactSimulation, hasPermission, isAdministrator} from './auth.js';
import {request, downloadText} from './api.js';
import {displayState, formatDate, isActiveRun, localDate, selectedInPlanOrder, toggleVisible, planMatchesContext, conflictGuidance, combinedPreparationFailure, previewProgress} from './helpers.js';
import {completeRun, keepPendingSelection, canOfferPush, sendConfirmedPush, selectionRunPath, recoverIndividualSelection} from './run-completion.js';
import AssistantChat from './AssistantChat.jsx';
import ConflictIde from './ConflictIde.jsx';
import MergeResolver from './MergeResolver.jsx';
import {rememberPush,forgetConfirmedPush} from './push-reminder.js';
import './push-reminder.css';

function BranchIcon() {
  return <svg width="24" height="24" viewBox="0 0 24 24" fill="none" aria-hidden="true">
    <path d="M6 7v10M6 13c8 0 12-1 12-6" stroke="currentColor" strokeWidth="1.8"/>
    <circle cx="6" cy="5" r="2.5" stroke="currentColor" strokeWidth="1.8"/>
    <circle cx="6" cy="19" r="2.5" stroke="currentColor" strokeWidth="1.8"/>
    <circle cx="18" cy="5" r="2.5" stroke="currentColor" strokeWidth="1.8"/>
  </svg>;
}

function Confirmation({value, onCancel, onConfirm, busy}) {
  const dialog = useRef(null);
  useEffect(() => {
    if (value && !dialog.current.open) dialog.current.showModal();
    if (!value && dialog.current.open) dialog.current.close();
  }, [value]);
  return <dialog ref={dialog} className={value?.kind==='push'?'push-confirmation':undefined} onCancel={event => {event.preventDefault(); if (!busy) onCancel();}}>
    {value && <>
      <div className="eyebrow">{value.kind === 'push' ? 'PUSH PENDENTE' : 'CONFIRMAR OPERAÇÃO'}</div>
      <h2>{value.kind === 'push' ? 'Falta enviar os commits ao remoto' : value.kind === 'version' ? 'Criar a branch da versão atual?' : value.kind === 'switch' ? 'Trocar a branch ativa?' : 'Aplicar os commits selecionados?'}</h2>
      <p>{value.kind === 'push' ? 'A aplicação foi concluída localmente. Os commits desta execução ainda precisam ser enviados ao remoto.' : value.kind === 'version' ? 'A branch abaixo será criada a partir da release mais recente, ativada e enviada ao origin.' : value.kind === 'switch' ? 'O checkout será alterado para a branch abaixo.' :
        `Serão aplicados ${value.count} commits na branch abaixo, na ordem apresentada.`}</p>
      <div className="confirm-branch"><BranchIcon/><strong>{value.kind === 'push' ? value.remote + '/' + value.targetBranch : value.target}</strong></div>
      {value.kind === 'push' && <><p>HEAD: <code title={value.head}>{value.head.slice(0,12)}</code></p><p className="muted">O envio inclui os commits locais até esse HEAD. Se o remoto tiver alterações incompatíveis, o Git recusará o envio.</p></>}
      {value.kind === 'version' && <p>Release de base: <strong>{value.release.replace('refs/remotes/', '')}</strong></p>}
      {value.repositoryPath && <p className="muted">{value.repositoryPath}</p>}
      {value.error && <p className="inline-warning" role="alert">{value.error}</p>}
      {value.kind === 'apply' && <p className="muted">Os commits serão aplicados individualmente. Se houver conflito, resolva os arquivos na tela para continuar com os próximos commits.</p>}
      <div className="actions end"><button className="secondary" onClick={onCancel} disabled={busy} autoFocus>{value.kind === 'push' ? 'Lembrar depois' : 'Cancelar'}</button>
        <button className="primary" onClick={onConfirm} disabled={busy}>{busy ? 'Aguarde…' : value.kind === 'push' ? 'Enviar ao remoto agora' : value.kind === 'version' ? 'Criar e enviar branch' : value.kind === 'switch' ? 'Trocar branch' : 'Aplicar commits'}</button></div>
    </>}
  </dialog>;
}

export default function App({user, environments, onLockChange, onCreateEnvironment}) {
  const [environmentId, setEnvironmentId] = useState('');
  const environment = environments.find(item => item.id === environmentId && item.enabled);
  const allowed = permission => hasPermission(user, environment, permission);
  const [path, setPath] = useState('');
  const [repo, setRepo] = useState(null);
  const [source, setSource] = useState('');
  const [target, setTarget] = useState('');
  const [cutoff, setCutoff] = useState(localDate());
  const [plan, setPlan] = useState(null);
  const [selected, setSelected] = useState(new Set());
  const [search, setSearch] = useState('');
  const [run, setRun] = useState(null);
  const [history, setHistory] = useState([]);
  const [busy, setBusy] = useState(false);
  const [settling, setSettling] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [confirmation, setConfirmation] = useState(null);
  const [pendingPushes,setPendingPushes]=useState({});
  const pushReminder=pendingPushes[environmentId];
  const [followLog, setFollowLog] = useState(true);
  const fileInput = useRef(null);
  const logPanel = useRef(null);
  const pendingCompletion = useRef(null);
  const running = isActiveRun(run);
  const locked = busy || running || settling;
  useEffect(() => { onLockChange?.(locked); }, [locked, onLockChange]);

  function invalidate() { setPlan(null); setSelected(new Set()); setSearch(''); setNotice(''); }

  function acceptRepository(view, keepSource = false) {
    setRepo(view);
    setPath(view.path);
    setTarget(view.currentBranch || view.branches.find(branch => !branch.remote)?.name || '');
    setSource(old => keepSource && view.branches.some(branch => branch.ref === old) ? old :
      view.branches.find(branch => branch.name !== view.currentBranch)?.ref ||
      view.branches.find(branch => branch.name === view.currentBranch)?.ref || '');
  }

  async function act(action) {
    setBusy(true); setError(''); setNotice('');
    try { await action(); } catch (err) { setError(err.message); }
    finally { setBusy(false); }
  }

  function showPushOffer(offer,completedRun) {
    const reminder=rememberPush({},offer,completedRun)[completedRun.environmentId];
    if(!reminder)return;
    setPendingPushes(previous=>rememberPush(previous,offer,completedRun));
    setConfirmation({kind:'push',...reminder});
  }

  useEffect(() => {
    if (locked) return;
    if (!environment) {setRepo(null);setPath('');setSource('');setTarget('');invalidate();setRun(null);setHistory([]);setConfirmation(null);return;}
    let cancelled = false;
    setRepo(null); setPath(environment.repositoryPath); setSource(''); setTarget('');
    invalidate(); setRun(null); setHistory([]); setConfirmation(null); setError(''); setBusy(true);
    Promise.all([request('/repositories/open', {method:'POST',body:{environmentId:environment.id}}),request('/runs')])
      .then(([view,runs])=>{if(!cancelled){acceptRepository(view);setHistory(runs.filter(item=>item.environmentId===environment.id));}})
      .catch(err=>{if(!cancelled)setError(err.message);}).finally(()=>{if(!cancelled)setBusy(false);});
    return ()=>{cancelled=true;};
  }, [environment?.id, environment?.revision]);

  useEffect(() => {
    if (!run || (!isActiveRun(run) && pendingCompletion.current !== run.id)) return;
    let stopped = false;
    let timer;
    const id = run.id;
    async function poll() {
      let terminal = false;
      try {
        const current = await request('/runs/' + id);
        if (stopped) return;
        if (!isActiveRun(current)) setSettling(true);
        setRun(current);
        if (isActiveRun(current)) timer = setTimeout(poll, 900);
        else {
          terminal = true;
          const result = await completeRun(current, {environmentId:environment.id,
            offerPush:canOfferPush(current,user,allowed('APPLY'))});
          if (!stopped) {
            pendingCompletion.current = null;
            if (result.history) setHistory(result.history);
            if (result.repository) {setRepo(result.repository);setPath(result.repository.path);}
            if (!current.simulation) {
              if (result.remaining) {
                setPlan(result.remaining);
                setSelected(old => keepPendingSelection(old,result.remaining));
              } else {
                // A previous snapshot cannot authorize further writes after its HEAD changed.
                setPlan(null);setSelected(new Set());
              }
            }
            if (result.warning) setError(result.warning);
            if (result.pushOffer) showPushOffer(result.pushOffer,current);
            const preparationError = combinedPreparationFailure(current);
            if (preparationError) setError('Não foi possível preparar o commit único. Confira os detalhes em Acompanhar execução.');
            setNotice(current.state === 'FAILED' ? '' : current.simulation ? (current.state === 'COMPLETED' ? 'Simulação concluída. Confira o resultado e o log.' : '') :
              result.remaining ? `Execução finalizada. ${result.remaining.commits.length} commits continuam pendentes na lista.` : 'Execução finalizada. Não foi possível renovar a lista; confira o estado do repositório.');
          }
        }
      } catch (err) { if (!stopped) { setError(err.message); if (!terminal) timer = setTimeout(poll, 2000); } }
      finally { if (terminal && !stopped) setSettling(false); }
    }
    poll();
    return () => { stopped = true; clearTimeout(timer); };
  }, [run?.id, run?.state, run?.commits?.find(commit => commit.state === 'CONFLICT')?.hash]);

  useEffect(() => {
    if (followLog && logPanel.current) logPanel.current.scrollTop = logPanel.current.scrollHeight;
  }, [run?.lines?.length, followLog]);

  const visible = useMemo(() => {
    const needle = search.toLocaleLowerCase('pt-BR');
    return (plan?.commits || []).filter(commit => (commit.message + ' ' + commit.hash + ' ' + commit.date).toLocaleLowerCase('pt-BR').includes(needle));
  }, [plan, search]);
  const hashes = selectedInPlanOrder(plan?.commits || [], selected);
  const allVisible = visible.length > 0 && visible.every(commit => selected.has(commit.hash));
  const progress = previewProgress(plan,run);
  const conflictHelp = conflictGuidance(run);
  const preparationFailure = combinedPreparationFailure(run);
  const failedApplication = run && !run.simulation && run.state === 'FAILED' && !run.commits.some(commit => commit.state === 'CONFLICT');
  const targetActive = Boolean(repo && target && target === repo.currentBranch);
  const matchesContext = Boolean(environment && planMatchesContext(plan, repo, source, target, cutoff, environment));
  const inputChanged = Boolean(repo && path.trim() !== repo.path);
  const simulationReady = isAdministrator(user) || hasExactSimulation(history, user, plan?.id, hashes, environment);
  const canApply = Boolean(allowed('APPLY') && simulationReady && matchesContext && !inputChanged && hashes.length && targetActive && !repo?.dirtyTracked && !repo?.operation && !locked);
  const applyBlocked = locked ? 'Aguarde a operação atual finalizar.' :
    !matchesContext || inputChanged ? 'Gere uma prévia para o repositório, branches e data atuais.' :
    !hashes.length ? 'Selecione ao menos um commit.' :
    !targetActive ? (allowed('SWITCH') ? 'Ative a branch de destino antes de aplicar.' : 'Solicite a um administrador que ative a branch de destino.') :
    repo?.dirtyTracked ? 'Guarde as alterações locais em commit ou stash antes de aplicar.' :
    repo?.operation ? 'Finalize a operação Git em andamento antes de aplicar.' :
    !simulationReady ? 'Conclua uma simulação sua com esta mesma prévia e seleção de hashes, na mesma ordem.' : '';

  async function openRepository(event) {
    event?.preventDefault();
    if (!environment) return;
    await act(async () => {
      const view = await request('/repositories/open', {method: 'POST', body: {environmentId: environment.id}});
      acceptRepository(view);
      invalidate();
    });
  }

  async function pullBranch(branch) {
    await act(async () => {
      invalidate();
      try {
        const view = await request('/repositories/pull', {method:'POST', body:{environmentId:environment.id, branch}});
        setRepo(view); setPath(view.path);
        setNotice('Branch atualizada. Liste os commits novamente.');
      } catch (err) {
        try {
          const view = await request('/repositories/open', {method:'POST', body:{environmentId:environment.id}});
          setRepo(view); setPath(view.path);
        } catch { /* Preserve the original pull error. */ }
        throw err;
      }
    });
  }

  async function previewVersionBranch() {
    await act(async () => {
      const preview = await request('/repositories/version-preview', {method:'POST',body:{environmentId:environment.id}});
      setConfirmation({kind:'version',target:preview.branch,...preview});
    });
  }

  async function prepare() {
    await act(async () => {
      const preview = await request('/plans', {method: 'POST', body: {environmentId: environment.id, sourceBranch: source, targetBranch: target, cutoff}});
      setPlan(preview); setSelected(new Set(preview.commits.map(commit => commit.hash))); setSearch('');
      if (preview.commits.length === 0) setNotice('Não há commits pendentes até essa data para as branches selecionadas.');
    });
  }

  async function exportFile() {
    await act(async () => {
      const content = await request('/plans/' + plan.id + '/export', {method: 'POST', body: {selectedHashes: hashes, simulation: true}});
      downloadText('commits-cherry-pick.txt', content);
    });
  }

  async function importFile(event) {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file || !repo) return;
    await act(async () => {
      if (file.size > 2_000_000) throw new Error('Selecione um TXT com até 2 MB.');
      const preview = await request('/plans/import', {method: 'POST', body: {environmentId: environment.id, targetBranch: target, content: await file.text()}});
      setPlan(preview); setSource(preview.sourceBranch); setTarget(preview.targetBranch); setCutoff(preview.cutoff);
      setSelected(new Set(preview.commits.map(commit => commit.hash))); setSearch('');
      setNotice(`TXT validado: ${preview.commits.length} commits ainda pendentes.`);
    });
  }

  async function start(simulation) {
    if (!simulation && !simulationReady) { setError('Conclua uma simulação sua para esta prévia e seleção exata, na mesma ordem.'); return; }
    if (!matchesContext || inputChanged) { setError('A prévia não corresponde ao repositório ou às branches atuais. Gere a lista novamente.'); return; }
    await act(async () => {
      let created;
      try {
        created = await request(selectionRunPath(plan.id), {method: 'POST', body: {selectedHashes: hashes, simulation}});
      } catch (err) {
        if (!simulation) setConfirmation(current => current?.kind === 'apply' ? {...current, error: err.message} : current);
        throw err;
      }
      pendingCompletion.current = created.id;
      setRun(created); setFollowLog(true); setConfirmation(null);
      if (created.state === 'FAILED') requestAnimationFrame(() => logPanel.current?.scrollIntoView({behavior:'smooth',block:'center'}));
      setHistory((await request('/runs')).filter(item => item.environmentId === environment.id));
    });
  }

  async function confirm() {
    if (confirmation.kind === 'apply') { await start(false); return; }
    if (confirmation.kind === 'version') {
      await act(async () => {
        const {branch,release,releaseHead} = confirmation;
        invalidate();
        try {
          const view = await request('/repositories/version', {method:'POST',body:{environmentId:environment.id,branch,release,releaseHead}});
          acceptRepository(view,true); setConfirmation(null);
          setNotice(`Branch ${branch} criada, ativada e enviada ao origin a partir de ${release.replace('refs/remotes/', '')}.`);
        } catch (err) {
          setConfirmation(null);
          try {
            acceptRepository(await request('/repositories/open', {method:'POST',body:{environmentId:environment.id}}),true);
          } catch { /* Preserve the creation/push error. */ }
          throw err;
        }
      });
      return;
    }
    if (confirmation.kind === 'push') {
      const offer = confirmation;
      await act(async () => {
        try {await sendConfirmedPush(offer);}
        catch (err) {setConfirmation({...offer,error:err.message});throw err;}
        setConfirmation(null);
        setPendingPushes(previous=>forgetConfirmedPush(previous,offer));
        setNotice(`Push concluído para ${offer.remote}/${offer.targetBranch}.`);
        setRun(await request('/runs/' + offer.runId));
      });
      return;
    }
    await act(async () => {
      const view = await request('/repositories/switch', {method: 'POST', body: {environmentId: environment.id, targetBranch: target}});
      acceptRepository(view, true); invalidate(); setConfirmation(null);
    });
  }

  return <div className="app-shell">
    <main>
      <div className="page-intro"><div><div className="eyebrow">BRANCHES & CHERRY-PICKS</div>
        <h1>Traga os commits certos.</h1><p>Compare branches, revise as alterações e acompanhe cada aplicação.</p></div>
        <div className="step-list"><span>1. Repositório</span><b>→</b><span>2. Seleção</span><b>→</b><span>3. Execução</span></div></div>

      {error && <div className="alert error" role="alert"><strong>Não foi possível concluir</strong><span>{error}</span><button onClick={() => setError('')} aria-label="Fechar erro">×</button></div>}
      {notice && <div className="alert success" role="status">{notice}</div>}

      {pushReminder && allowed('APPLY') && <section className="push-reminder" role="alert" aria-label="Envio ao remoto pendente">
        <div className="push-reminder-icon" aria-hidden="true">↑</div>
        <div className="push-reminder-content"><span className="push-reminder-badge">PUSH PENDENTE</span>
          <h2>Aplicação concluída. Falta enviar ao remoto!</h2>
          <p>{pushReminder.appliedCount} commit(s) aplicado(s) localmente nesta execução. Confirme o envio para <strong>{pushReminder.remote}/{pushReminder.targetBranch}</strong>.</p>
          <small>O aviso permanece nesta sessão mesmo ao escolher “Lembrar depois”.</small>
        </div>
        <button className="primary" disabled={locked} onClick={()=>act(async()=>{
          const offer=await request('/runs/'+pushReminder.runId+'/push-preview');
          setConfirmation({kind:'push',...pushReminder,...offer});
        })}>Enviar ao remoto (push)</button>
      </section>}

      <section className="panel repository-panel" aria-labelledby="repository-title">
        <div className="section-heading"><div><span className="section-number">01</span><h2 id="repository-title">Repositório</h2></div>
        </div>
        <form className="repository-form" onSubmit={openRepository}>
          <label className="grow">Ambiente<select value={environmentId} disabled={locked} onChange={event=>setEnvironmentId(event.target.value)}><option value="">Selecione um ambiente</option>{environments.filter(item=>item.enabled && ['PREPARE','SIMULATE','APPLY','FETCH','SWITCH'].some(permission=>hasPermission(user,item,permission))).map(item=><option key={item.id} value={item.id}>{item.name}</option>)}</select></label>
          <label className="grow">Repositório<input readOnly value={environment?.repositoryPath || ''}/></label>
          <button className="primary" disabled={locked || !environment}>Atualizar estado</button>
          {allowed('FETCH') && <button className="secondary" type="button" disabled={!repo || locked} onClick={() => act(async () => {
            const view = await request('/repositories/fetch', {method: 'POST', body: {environmentId: environment.id}});
            acceptRepository(view, true); invalidate(); setNotice('Referências remotas atualizadas.');
          })}>Atualizar refs (fetch)</button>}
          {allowed('FETCH') && allowed('SWITCH') && allowed('APPLY') && <button className="secondary" type="button" disabled={!repo || locked || repo.dirtyTracked || Boolean(repo.operation)} onClick={previewVersionBranch}>Criar branch da versão atual</button>}
        </form>
        {!environments.some(item=>item.enabled) && <div className="empty-state"><strong>Nenhum ambiente disponível</strong><p>{isAdministrator(user)?'Crie um ambiente para começar.':'Solicite acesso a um ambiente ao administrador.'}</p>{isAdministrator(user)&&<button className="primary" onClick={onCreateEnvironment}>Criar ambiente</button>}</div>}
        {repo && <div className="repository-state">
          <span className="branch-pill"><BranchIcon/>{repo.currentBranch || 'Branch atual fora do acesso deste ambiente'}</span>
          <code title={repo.head}>HEAD {repo.head.slice(0, 9)}</code>
          <span className={'status-pill ' + (repo.dirtyTracked || repo.operation ? 'amber' : 'green')}>{repo.operation ? 'Operação Git em andamento' : repo.dirtyTracked ? 'Alterações locais' : 'Pronto para aplicar'}</span>
          <button className="link-button" disabled={locked} onClick={openRepository}>Atualizar estado</button>
        </div>}
        {repo?.dirtyTracked && <details className="dirty-details"><summary>Arquivos versionados alterados — guarde em commit ou stash antes de aplicar</summary><pre>{repo.changedFiles.join('\n')}</pre></details>}
        {repo?.operation && <p className="inline-warning">Operação ativa: <code>{repo.operation}</code>. Confira <code>git status</code> e finalize ou aborte antes de aplicar outros commits.</p>}
      </section>

      <div className="content-grid"><div className="main-column">
        <section className="panel" aria-labelledby="compare-title">
          <div className="section-heading"><div><span className="section-number">02</span><h2 id="compare-title">Comparar e selecionar</h2></div></div>
          <div className="comparison-fields">
            <label>Branch de origem<select value={source} disabled={!repo || locked} onChange={event => {setSource(event.target.value); invalidate();}}>
              <option value="">Selecione a origem</option>{repo?.branches.map(branch => <option key={branch.ref} value={branch.ref}>{branch.name}{branch.remote ? ' (remota)' : ''}</option>)}</select>
              {allowed('FETCH') && allowed('SWITCH') && <button type="button" className="secondary small" disabled={!source || locked || repo?.dirtyTracked || Boolean(repo?.operation)} onClick={() => pullBranch(source)}>{repo?.branches.find(branch => branch.ref === source)?.remote ? 'Atualizar origem (fetch)' : 'Pull da origem'}</button>}</label>
            <span className="flow-arrow" aria-hidden="true">→</span>
            <label>Branch de destino<select value={target} disabled={!repo || locked} onChange={event => {setTarget(event.target.value); invalidate();}}>
              <option value="">Selecione o destino</option>{repo?.branches.filter(branch => !branch.remote).map(branch => <option key={branch.ref} value={branch.name}>{branch.name}{branch.name === repo.currentBranch ? ' (atual)' : ''}</option>)}</select>
              {allowed('FETCH') && allowed('SWITCH') && <button type="button" className="secondary small" disabled={!target || locked || repo?.dirtyTracked || Boolean(repo?.operation)} onClick={() => pullBranch(target)}>Pull do destino</button>}</label>
            <label className="date-field">Até a data<input type="date" value={cutoff} disabled={locked} onChange={event => {setCutoff(event.target.value); invalidate();}}/></label>
          </div>
          <div className="compare-actions"><p className="hint">Inclui o dia inteiro, no horário de Brasília. Commits já presentes ou equivalentes são excluídos.</p>
            <button className="primary" disabled={!allowed('PREPARE') || !repo || inputChanged || !source || !target || !cutoff || locked} onClick={prepare}>{busy ? 'Aguarde…' : 'Listar commits'}</button></div>
          {repo && target && !targetActive && <div className="target-notice"><span>Você está comparando com uma branch que não está ativa.</span>
            {allowed('SWITCH') && <button className="secondary small" disabled={locked || repo.dirtyTracked || Boolean(repo.operation)} onClick={() => setConfirmation({kind: 'switch', target})}>Ativar {target}</button>}</div>}
          <div className="table-toolbar"><div className="selection-summary"><strong>{plan?.commits.length ?? '—'}</strong> pendentes <span>·</span> <strong>{hashes.length}</strong> selecionados</div>
            <div className="actions"><button className="secondary small" disabled={!allowed('PREPARE') || !repo || inputChanged || !target || locked} onClick={() => fileInput.current.click()}>Importar TXT</button>
              <input ref={fileInput} type="file" accept=".txt,text/plain" className="hidden" onChange={importFile}/>
              <button className="secondary small" disabled={!allowed('PREPARE') || !matchesContext || !hashes.length || locked} onClick={exportFile}>Exportar TXT</button></div></div>
          <label className="search-label"><span className="sr-only">Filtrar commits</span><input value={search} disabled={!plan || running} onChange={event => setSearch(event.target.value)} placeholder="Filtrar por mensagem, data ou hash…"/></label>
          <div className="table-wrap">
            <table><thead><tr><th className="check-col"><input type="checkbox" aria-label="Selecionar commits visíveis" checked={allVisible} disabled={!visible.length || locked} onChange={event => setSelected(toggleVisible(selected, visible, event.target.checked))}/></th><th>Data</th><th>Commit</th><th>Hash</th></tr></thead>
              <tbody>{visible.map(commit => <tr key={commit.hash} className={selected.has(commit.hash) ? 'selected-row' : ''}>
                <td><input type="checkbox" aria-label={'Selecionar ' + commit.message} checked={selected.has(commit.hash)} disabled={locked} onChange={event => setSelected(toggleVisible(selected, [commit], event.target.checked))}/></td>
                <td className="date-cell" title={formatDate(commit.date, true)}>{formatDate(commit.date)}</td>
                <td className="message-cell">{commit.message}{progress.has(commit.hash) && <span className={'commit-state state-' + progress.get(commit.hash).state.toLowerCase()}>{displayState(progress.get(commit.hash).state)}</span>}</td>
                <td><code title={commit.hash}>{commit.hash.slice(0, 9)}</code></td>
              </tr>)}</tbody></table>
            {visible.length === 0 && <div className="empty-state"><BranchIcon/><strong>{plan ? 'Nenhum commit nesta lista' : 'Escolha as branches para começar'}</strong>
              <p>{plan ? (search ? 'Tente outro filtro.' : 'Não há alterações pendentes até a data escolhida.') : 'A prévia mostrará apenas os commits que ainda faltam no destino.'}</p></div>}
          </div>
          <p className="order-note">Os commits serão aplicados separadamente. Resolva os conflitos de cada commit para continuar a sequência.</p>
          {plan && <p className="order-note">Ordem de aplicação: ancestrais primeiro. Prévia criada em {formatDate(plan.createdAt, true)}.</p>}
          {applyBlocked && <p id="apply-blocked" className="inline-warning" role="status">{applyBlocked}</p>}
          <div className="apply-toolbar"><div><strong>Revise antes de aplicar</strong><p>A simulação confere os commits sem alterar a branch.</p></div>
            <div className="actions"><button className="secondary" disabled={!allowed('SIMULATE') || !matchesContext || inputChanged || !hashes.length || locked} onClick={() => start(true)}>Simular</button>
              <button className="primary" disabled={!canApply} aria-describedby={applyBlocked ? "apply-blocked" : undefined} onClick={() => setConfirmation({kind: 'apply', target, count: hashes.length, repositoryPath: repo.path})}>{`Aplicar ${hashes.length || ''} commits`}</button></div></div>
        </section>
      </div>

      <aside className="panel history-panel" aria-labelledby="history-title"><div className="section-heading"><div><span className="section-number">03</span><h2 id="history-title">Execuções</h2></div><span className="count-badge">{history.length}</span></div>
        <p className="hint">Histórico persistente de execuções autorizadas para este ambiente. Logs preservados no disco.</p>
        <div className="history-list">{history.map(item => <button key={item.id} className={'history-item ' + (item.id === run?.id ? 'active' : '')} disabled={locked} onClick={() => act(async () => setRun(await request('/runs/' + item.id)))}>
          <div><strong>{item.simulation ? 'Simulação' : 'Cherry-pick'}</strong><span className={'run-state state-' + item.state.toLowerCase()}>{displayState(item.state)}</span></div>
          <span className="history-branch">{item.targetBranch}</span><small>{formatDate(item.startedAt, true)} · {item.commits.length} commits</small>
        </button>)}</div>
        {history.length === 0 && <div className="history-empty">As simulações e aplicações aparecerão aqui.</div>}
        <div className="aside-note"><strong>Seu fluxo, com rastreabilidade</strong><p>Cada aplicação registra o hash original e o novo hash. Se houver conflito, os commits seguintes ficam aguardando.</p></div>
      </aside></div>

      <section className="panel log-section" aria-labelledby="log-title"><div className="section-heading"><div><span className="section-number">LOG</span><h2 id="log-title">Acompanhar execução</h2>
          {run && <span className={'run-state state-' + run.state.toLowerCase()}>{running && <i className="spinner"/>}{displayState(run.state)}</span>}</div>
        <div className="actions">{canOfferPush(run,user,allowed('APPLY')) && run.environmentId === environmentId && <button className="secondary small" disabled={locked} onClick={() => act(async () => {
          const offer=await request('/runs/'+run.id+'/push-preview');showPushOffer(offer,run);
        })}>Enviar ao remoto (push)</button>}<label className="follow-label"><input type="checkbox" checked={followLog} onChange={event => setFollowLog(event.target.checked)}/>Seguir log</label>
          <button className="secondary small" disabled={!run || busy} onClick={() => act(async () => downloadText('branch-control-' + run.id + '.log', await request('/runs/' + run.id + '/log')))}>Baixar log</button></div></div>
        {failedApplication && <div className="conflict-help" role="alert">
          <strong>{preparationFailure ? 'Não foi possível preparar o commit único.' : 'A aplicação falhou.'}</strong>
          {preparationFailure && <pre className="preparation-error">{preparationFailure}</pre>}
          <p>Recupere os commits pendentes desta execução para aplicar individualmente e resolver os conflitos na tela. Os commits serão mantidos separados.</p>
          <button className="secondary" disabled={locked || !allowed('APPLY') || run.environmentId !== environmentId} onClick={() => act(async () => {
            const recovered = await recoverIndividualSelection(run);
            acceptRepository(recovered.repository,true);
            setPlan(recovered.plan);setSource(recovered.plan.sourceBranch);setTarget(recovered.plan.targetBranch);setCutoff(recovered.plan.cutoff);
            setSelected(new Set(recovered.hashes));setSearch('');
            if (!isAdministrator(user)) {
              setNotice('Seleção recuperada. Simule novamente antes de aplicar individualmente.');
              return;
            }
            setConfirmation({kind:'apply',count:recovered.hashes.length,target:recovered.plan.targetBranch,repositoryPath:recovered.repository.path});
          })}>Recuperar seleção e aplicar individualmente</button>
          {run.environmentId !== environmentId && <p>Selecione o ambiente desta execução para continuar.</p>}
        </div>}
        {conflictHelp && <div className="conflict-help"><strong>{conflictHelp.title}</strong>
          <p>{conflictHelp.introduction}</p>
          {conflictHelp.repositoryPath && <p>Pasta no servidor: <code>{conflictHelp.repositoryPath}</code></p>}
          <MergeResolver run={run} user={user} environment={environment} disabled={locked} onResolved={updated=>{
            pendingCompletion.current=updated.id;setRun(updated);
          }}/>
          <ConflictIde run={run} user={user} environment={environment} disabled={locked}/>
          <ol>{conflictHelp.steps.map(step=><li key={step}>{step}</li>)}</ol>
          {conflictHelp.commands.length>0 && <pre>{conflictHelp.commands.join('\n')}</pre>}
          {conflictHelp.abortCommand && <p><code>{conflictHelp.abortCommand}</code> {conflictHelp.abortExplanation}</p>}</div>}
        <pre ref={logPanel} className="log-output" role="log" aria-label="Log da execução">{run ? run.lines.join('\n') : 'Aguardando uma simulação ou aplicação…'}</pre>
        {run && <div className="log-path"><span>Arquivo:</span><code>{run.logPath}</code></div>}
      </section>
      <footer><span>Branch Control · Ferramenta local</span><span>Datas em America/Sao_Paulo · Logs preservados no disco</span></footer>
    </main>
    <Confirmation value={confirmation} busy={busy} onCancel={() => setConfirmation(null)} onConfirm={confirm}/>
    <AssistantChat context={{environmentId:environment?.id,planId:plan?.id,runId:run?.id}} environmentName={environment?.name}/>
  </div>;
}
