export function assistantScope(context = {}) {
  return [context.environmentId || '',context.planId || '',context.runId || ''].join('|');
}

export function buildAssistantMessage(context = {}, messages = [], question = '') {
  const message=question.trim();
  if(!message)throw new Error('Digite sua pergunta.');
  if(message.length>2000)throw new Error('Use até 2000 caracteres por pergunta.');
  const history=messages.filter(turn=>['user','assistant'].includes(turn.role)&&turn.content?.trim())
    .slice(-12).map(turn=>({role:turn.role,content:turn.content.slice(0,2000)}));
  const body={message,history};
  for(const key of ['environmentId','planId','runId'])if(context[key])body[key]=context[key];
  return body;
}
