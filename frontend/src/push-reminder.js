export function rememberPush(reminders,offer,run) {
  const appliedCount=run?.commits?.filter(commit=>commit.state==='APPLIED').length || 0;
  if(!offer || !run?.environmentId || offer.runId!==run.id || run.simulation || run.state!=='COMPLETED' || !appliedCount)return reminders;
  return {...reminders,[run.environmentId]:{...offer,environmentId:run.environmentId,appliedCount}};
}

export function forgetConfirmedPush(reminders,offer) {
  return Object.fromEntries(Object.entries(reminders).filter(([,pending])=>pending.runId!==offer.runId || pending.head!==offer.head));
}
