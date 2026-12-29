export function selectedInPlanOrder(commits, selected) {
  return commits.filter(commit => selected.has(commit.hash)).map(commit => commit.hash);
}

export function previewProgress(plan,run) {
  if(!plan || !run || plan.id!==run.planId || plan.environmentId!==run.environmentId || plan.repositoryPath!==run.repositoryPath
      || plan.sourceBranch!==run.sourceBranch || plan.targetBranch!==run.targetBranch)return new Map();
  return new Map((run.commits||[]).map(commit=>[commit.hash,commit]));
}

export function toggleVisible(selected, visible, checked) {
  const next = new Set(selected);
  for (const commit of visible) checked ? next.add(commit.hash) : next.delete(commit.hash);
  return next;
}

export function isActiveRun(run) {
  return Boolean(run && ['QUEUED', 'RUNNING'].includes(run.state));
}

export function conflictGuidance(run) {
  if (run?.state !== 'CONFLICT' && !(run && !run.simulation && ['FAILED','INTERRUPTED'].includes(run.state) && run.commits?.some(c=>c.state==='CONFLICT'))) return null;
  if (run.simulation) return {
    title:'A simulação encontrou um conflito.',
    introduction:'O conflito ocorreu em uma cópia temporária, descartada ao terminar. O repositório original foi preservado.',
    steps:[
      'Confira no log o commit e os arquivos envolvidos no conflito.',
      'Revise a seleção e a ordem dos commits: podem faltar alterações das quais eles dependem.',
      'Se precisar corrigir código, faça o ajuste em uma branch de trabalho e gere uma nova prévia.',
      'Selecione os commits e simule novamente antes de aplicar.'
    ],commands:[]
  };
  return {
    title:'A aplicação foi interrompida por conflito.',
    introduction:'O conflito permanece no repositório do servidor. Selecione Left ou Right abaixo para resolver os trechos, ou abra a pasta na IDE.',
    repositoryPath:run.repositoryPath,
    steps:['Salve cada arquivo após escolher os trechos Left ou Right.',
      'Ao salvar o último arquivo, o cherry-pick continua automaticamente e os commits selecionados restantes são retomados.',
      'Se houver outro conflito, resolva os novos trechos para continuar. Arquivos resolvidos pela IDE exigem finalização no servidor.'],
    commands:[],
    abortCommand:'',
    abortExplanation:'Cancelar pela tela aborta o cherry-pick e desfaz todos os commits desta execução, restaurando a branch ao ponto inicial e impedindo o push desta execução.'
  };
}

export function planMatchesContext(plan, repo, source, target, cutoff, environment) {
  return Boolean(plan && repo && (!environment || (plan.environmentId === environment.id && plan.environmentRevision === environment.revision)) && plan.repositoryPath === repo.path &&
    plan.sourceBranch === source && plan.targetBranch === target && plan.cutoff === cutoff && plan.targetHead === repo.head);
}

export function localDate(date = new Date()) {
  return [date.getFullYear(), String(date.getMonth() + 1).padStart(2, '0'), String(date.getDate()).padStart(2, '0')].join('-');
}

const labels = {
  INTERRUPTED: 'Interrompido', QUEUED: 'Na fila', RUNNING: 'Em execução', COMPLETED: 'Concluído', FAILED: 'Falhou',
  CONFLICT: 'Conflito', PENDING: 'Pendente', PRESENT: 'Já presente',
  EQUIVALENT: 'Já aplicado (equivalente)', WILL_APPLY: 'Será aplicado', APPLIED: 'Aplicado'
};

export function displayState(state) { return labels[state] || state; }

export function formatDate(value, withTime = false) {
  if (!value) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  return new Intl.DateTimeFormat('pt-BR', {
    timeZone: 'America/Sao_Paulo', day: '2-digit', month: '2-digit', year: 'numeric',
    ...(withTime ? {hour: '2-digit', minute: '2-digit', second: '2-digit'} : {})
  }).format(date);
}
export function combinedPreparationFailure(run) {
  if (!run || run.simulation || run.state !== 'FAILED') return '';
  const marker = 'PREPARACAO_CONJUNTA_FALHOU: ';
  const line = run.lines?.find(value => value.includes(marker));
  return line ? line.slice(line.indexOf(marker) + marker.length) : '';
}
