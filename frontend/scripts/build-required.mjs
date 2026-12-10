import {stat, readdir} from 'node:fs/promises';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const projectRoot=path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const inputs=['frontend/src','frontend/public','frontend/scripts','frontend/index.html','frontend/package.json','frontend/package-lock.json',
  'backend/src/main/java','backend/src/main/resources','backend/pom.xml','database/schema.sql','compilar.bat','compilar.sh'];

async function newerThan(file, timestamp) {
  const info=await stat(file);
  if(!info.isDirectory())return info.mtimeMs>timestamp;
  for(const entry of await readdir(file,{withFileTypes:true})) {
    // Packaged frontend files are build outputs, not source inputs.
    if(file.endsWith(path.join('resources')) && entry.name==='static')continue;
    if(await newerThan(path.join(file,entry.name),timestamp))return true;
  }
  return false;
}
export async function buildRequired(root=projectRoot) {
  let jar;
  try { jar=await stat(path.join(root,'backend/target/branch-control.jar')); }
  catch(error) { if(error.code==='ENOENT')return true; throw error; }
  for(const input of inputs)if(await newerThan(path.join(root,input),jar.mtimeMs))return true;
  return false;
}
// Exit code 10 asks the launcher to compile; other nonzero codes are actual errors.
if(process.argv[1] && path.resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
  try { process.exitCode=await buildRequired()?10:0; }
  catch(error) { console.error('Não foi possível verificar se a compilação está atualizada:',error.message);process.exitCode=1; }
}
