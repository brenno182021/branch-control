import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,readFile,rm} from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import {versionAssets} from '../scripts/version-assets.mjs';

test('packaged interface URLs change when JavaScript changes',async()=>{
  const dist=await mkdtemp(path.join(os.tmpdir(),'branch-assets-'));
  try {
    await mkdir(path.join(dist,'assets'));
    const index='<script src="/assets/app.js"></script><link href="/assets/app.css"/>';
    await writeFile(path.join(dist,'index.html'),index);
    await writeFile(path.join(dist,'assets/app.js'),'old interface');
    await writeFile(path.join(dist,'assets/app.css'),'styles');
    await versionAssets(dist);
    const first=await readFile(path.join(dist,'index.html'),'utf8');
    assert.match(first,/app.js\?v=[a-f0-9]{16}/);
    assert.match(first,/app.css\?v=[a-f0-9]{16}/);
    await writeFile(path.join(dist,'index.html'),index);
    await writeFile(path.join(dist,'assets/app.js'),'new recovery button');
    await versionAssets(dist);
    assert.notEqual(await readFile(path.join(dist,'index.html'),'utf8'),first);
  } finally {await rm(dist,{recursive:true,force:true});}
});
