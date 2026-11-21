#!/usr/bin/env node
// Stand-in for curl: returns a tiny Mojang version manifest (latest release from FAKE_LATEST_RELEASE).
const latest = process.env.FAKE_LATEST_RELEASE ?? '26.4';
process.stdout.write(JSON.stringify({ latest: { release: latest, snapshot: `${latest}-snapshot-1` }, versions: [] }));
