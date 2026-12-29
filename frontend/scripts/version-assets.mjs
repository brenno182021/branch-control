import {readFile, writeFile} from 'node:fs/promises';
import {createHash} from 'node:crypto';
import path from 'node:path';

export async function versionAssets(dist) {
  const indexPath = path.join(dist, 'index.html');
  let html = await readFile(indexPath, 'utf8');
  for (const asset of ['app.js', 'app.css']) {
    const contents = await readFile(path.join(dist, 'assets', asset));
    const version = createHash('sha256').update(contents).digest('hex').slice(0, 16);
    html = html.replaceAll('/assets/'+asset+'"', '/assets/'+asset+'?v='+version+'"');
  }
  await writeFile(indexPath, html);
}
