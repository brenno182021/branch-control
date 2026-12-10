import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,utimes,rm} from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import {buildRequired} from '../scripts/build-required.mjs';

test('launcher rebuilds a missing or stale JAR, including frontend changes',async()=>{
  const root=await mkdtemp(path.join(os.tmpdir(),'branch-build-check-'));
  try {
    assert.equal(await buildRequired(root),true);
    const directories=['frontend/src','frontend/public','frontend/scripts','backend/src/main/java','backend/src/main/resources/static','backend/target','database'];
    for(const directory of directories)await mkdir(path.join(root,directory),{recursive:true});
    const inputs=['frontend/index.html','frontend/package.json','frontend/package-lock.json','backend/pom.xml','database/schema.sql','compilar.bat','compilar.sh','frontend/src/App.jsx','backend/src/main/java/RunService.java'];
    const past=new Date(Date.now()-10000),present=new Date(),future=new Date(Date.now()+10000);
    for(const input of inputs){const file=path.join(root,input);await writeFile(file,'fixture');await utimes(file,past,past);}
    const jar=path.join(root,'backend/target/branch-control.jar');await writeFile(jar,'fixture');await utimes(jar,present,present);
    assert.equal(await buildRequired(root),false);
    // Copying generated assets must not trigger another rebuild on every start.
    const output=path.join(root,'backend/src/main/resources/static/app.js');await writeFile(output,'generated');await utimes(output,future,future);
    assert.equal(await buildRequired(root),false);
    const ui=path.join(root,'frontend/src/App.jsx');await utimes(ui,future,future);
    assert.equal(await buildRequired(root),true);
    await utimes(ui,past,past);
    await utimes(path.join(root,'backend/src/main/java/RunService.java'),future,future);
    assert.equal(await buildRequired(root),true);
  } finally { await rm(root,{recursive:true,force:true}); }
});
