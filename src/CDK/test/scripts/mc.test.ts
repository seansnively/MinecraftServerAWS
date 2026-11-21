import { hasPwsh, runScript, worldJson } from './harness';

const P = (n: string) => `/minecraft/friends/${n}`;
const W = (world: string, file: string) => `worlds/friends/${world}/${file}`;

/**
 * The same behaviour tests run against both operator scripts: bash `mc` always, and PowerShell `mc.ps1`
 * when `pwsh` is installed (it is skipped otherwise).
 */
const shells: Array<'bash' | 'pwsh'> = hasPwsh() ? ['bash', 'pwsh'] : ['bash'];

describe.each(shells)('operator script (%s)', (shell) => {
  const run = (args: string[], initial = {}, opts = {}) => runScript(shell, args, initial, opts);

  describe('basics', () => {
    test('help lists the main commands', () => {
      const r = run(['help']);
      expect(r.code).toBe(0);
      for (const c of ['mc start', 'mc stop', 'mc schedule edit', 'mc players add', 'mc world new', 'mc world load', 'mc world save']) {
        expect(r.stdout).toContain(c);
      }
    });

    test('unknown command exits 64 with help', () => {
      const r = run(['frobnicate']);
      expect(r.code).toBe(64);
      expect(r.stderr).toContain('Unknown command');
    });

    test('setup remembers the server after checking the stack exists', () => {
      const r = run(['setup', 'friends'], {}, { env: { MC_SERVER: '' } });
      expect(r.code).toBe(0);
      expect(r.stdout).toContain("controls 'friends'");
    });

    test('a missing stack gives a helpful error', () => {
      const r = run(['address'], { noStack: true });
      expect(r.code).not.toBe(0);
      expect(r.stderr).toMatch(/can't find the stack Minecraft-friends/);
    });

    test('address prints the Elastic IP', () => {
      expect(run(['address']).stdout.trim()).toBe('3.3.3.3:25565');
    });
  });

  describe('start / stop / status', () => {
    test('start sets desiredCount 1 and waits until healthy', () => {
      const r = run(['start']);
      expect(r.code).toBe(0);
      expect(r.stdout).toContain('Players can join at: 3.3.3.3:25565');
      const update = r.state.calls!.find((c) => c.op === 'update-service')!;
      expect(update.opts['desired-count']).toBe('1');
    });

    test('start --update runs the updater task first', () => {
      const r = run(['start', '--update'], { updaterNewVersion: '26.4' });
      expect(r.code).toBe(0);
      const ops = r.state.calls!.map((c) => `${c.service} ${c.op}`);
      expect(ops.indexOf('ecs run-task')).toBeLessThan(ops.indexOf('ecs update-service'));
      expect(r.stdout).toContain('Version: 26.4');
    });

    test('start is a no-op when already running', () => {
      const r = run(['start'], { service: { desired: 1, running: 1, pending: 0 } });
      expect(r.stdout).toContain('already running');
      expect(r.state.calls!.some((c) => c.op === 'update-service')).toBe(false);
    });

    test('stop sets desiredCount 0 and waits for the final backup', () => {
      const r = run(['stop'], { service: { desired: 1, running: 1, pending: 0 } });
      expect(r.code).toBe(0);
      expect(r.stdout).toContain('The world is backed up');
      expect(r.state.service).toEqual({ desired: 0, running: 0, pending: 0 });
    });

    test('status shows state, address, world, version and next sessions', () => {
      const r = run(['status'], { service: { desired: 1, running: 1, pending: 0 } });
      expect(r.code).toBe(0);
      expect(r.stdout).toContain('RUNNING');
      expect(r.stdout).toContain('main-26.3');
      expect(r.stdout).toContain('26.3');
      expect(r.stdout).toContain('Fri Nov 27, 7:00 PM - 11:00 PM');
    });
  });

  describe('schedule', () => {
    test('check reports readable errors and does not save', () => {
      const tmp = require('node:fs').mkdtempSync(require('node:path').join(require('node:os').tmpdir(), 's-'));
      const file = `${tmp}/s.yaml`;
      require('node:fs').writeFileSync(file, 'timezone: America/New_York\nweekly:\n  friday: ["7pm-11pm"]\n');
      const r = run(['schedule', 'check', file]);
      expect(r.code).not.toBe(0);
      expect(r.stdout).toContain('weekly.friday[0]: "7pm-11pm" is not HH:MM-HH:MM');
      expect(r.state.calls!.some((c) => c.op === 'put-parameter')).toBe(false);
      expect(r.state.lastValidate).toContain('"7pm-11pm"'); // YAML (with quotes) reached the Lambda intact
    });

    test('set validates, then saves; an invalid file is not saved', () => {
      const fs = require('node:fs');
      const dir = fs.mkdtempSync(require('node:path').join(require('node:os').tmpdir(), 'set-'));
      fs.writeFileSync(`${dir}/good.yaml`, 'timezone: America/New_York\nweekly:\n  sunday: ["13:00-17:00"]\n');
      fs.writeFileSync(`${dir}/bad.yaml`, 'timezone: America/New_York\nweekly:\n  sunday: ["7pm-11pm"]\n');

      const good = run(['schedule', 'set', `${dir}/good.yaml`]);
      expect(good.code).toBe(0);
      expect(good.state.params![P('schedule')]).toContain('sunday: ["13:00-17:00"]');
      expect(good.stdout).toContain('Fri Nov 27, 7:00 PM - 11:00 PM'); // fake's upcoming sessions

      const bad = run(['schedule', 'set', `${dir}/bad.yaml`]);
      expect(bad.code).not.toBe(0);
      expect(bad.stdout).toContain('NOT saved');
      expect(bad.state.calls!.some((c) => c.op === 'put-parameter')).toBe(false);
    });

    test('edit validates, then saves the edited schedule', () => {
      // "Editor" that rewrites the file to a new valid schedule.
      const editor = shell === 'bash'
        ? ['sh', '-c', 'printf \'timezone: America/New_York\\nweekly:\\n  saturday: ["14:00-18:00"]\\n\' > "$1"', 'sh']
        : null;
      if (!editor) return; // PowerShell edit uses notepad/$EDITOR; covered by check/put tests
      const fs = require('node:fs');
      const dir = fs.mkdtempSync(require('node:path').join(require('node:os').tmpdir(), 'ed-'));
      const ed = `${dir}/ed.sh`;
      fs.writeFileSync(ed, `#!/bin/sh\nprintf 'timezone: America/New_York\\nweekly:\\n  saturday: ["14:00-18:00"]\\n' > "$1"\n`, { mode: 0o755 });
      const r = run(['schedule', 'edit'], {}, { env: { EDITOR: ed, VISUAL: '' } });
      expect(r.code).toBe(0);
      expect(r.state.params![P('schedule')]).toContain('saturday: ["14:00-18:00"]');
      expect(r.stdout).toContain('Saved');
    });
  });

  describe('players', () => {
    test('list marks admins', () => {
      const r = run(['players']);
      expect(r.stdout).toMatch(/Alice {2}\(admin\)/);
      expect(r.stdout).toMatch(/\n {2}Bob\n/);
    });

    test('add appends; duplicates (any case) are ignored', () => {
      expect(run(['players', 'add', 'Carol']).state.params![P('whitelist')]).toBe('Alice,Bob,Carol');
      const dup = run(['players', 'add', 'alice']);
      expect(dup.stdout).toContain('can already join');
      expect(dup.state.params![P('whitelist')]).toBe('Alice,Bob');
    });

    test('add to an empty list', () => {
      const r = run(['players', 'add', 'Carol'], { params: { ...require('./harness').defaultParams(), [P('whitelist')]: '-' } });
      expect(r.state.params![P('whitelist')]).toBe('Carol');
    });

    test('rejects invalid usernames', () => {
      const r = run(['players', 'add', 'no spaces']);
      expect(r.code).not.toBe(0);
      expect(r.stderr).toContain('not a Minecraft Java username');
    });

    test('remove also drops admin; removing the last player stores "-"', () => {
      const r = run(['players', 'remove', 'alice']);
      expect(r.state.params![P('whitelist')]).toBe('Bob');
      expect(r.state.params![P('ops')]).toBe('-');
      const last = run(['players', 'remove', 'Bob'], { params: { ...require('./harness').defaultParams(), [P('whitelist')]: 'Bob', [P('ops')]: '-' } });
      expect(last.code).toBe(0);
      expect(last.state.params![P('whitelist')]).toBe('-');
    });

    test('op requires the player to be allowed first', () => {
      expect(run(['players', 'op', 'Zed']).stderr).toContain('add Zed first');
      expect(run(['players', 'op', 'Bob']).state.params![P('ops')]).toBe('Alice,Bob');
      expect(run(['players', 'deop', 'Alice']).state.params![P('ops')]).toBe('-');
    });
  });

  describe('worlds', () => {
    const twoWorlds = {
      s3: {
        [W('main-26.3', 'WORLD.json')]: worldJson('26.3', '26.3'),
        [W('main-26.3', 'LATEST.json')]: JSON.stringify({ key: 'worlds/friends/main-26.3/auto/2026-11-20T23-00-00Z_26.3.tar.gz' }),
        'worlds/friends/main-26.3/auto/2026-11-20T23-00-00Z_26.3.tar.gz': 'tar',
        [W('creative-26.1', 'WORLD.json')]: worldJson('26.1', '26.2'),
        [W('creative-26.1', 'LATEST.json')]: JSON.stringify({ key: 'worlds/friends/creative-26.1/shutdown/2026-10-01T23-00-00Z_26.2.tar.gz' }),
        'worlds/friends/creative-26.1/shutdown/2026-10-01T23-00-00Z_26.2.tar.gz': 'tar2',
        'worlds/friends/_trash/old-1.21/x.tar.gz': 'trash',
      },
    };

    test('list shows created/last version and marks the active world; trash is hidden', () => {
      const r = run(['world', 'list'], twoWorlds);
      expect(r.code).toBe(0);
      expect(r.stdout).toMatch(/creative-26\.1\s+26\.1\s+26\.2/);
      expect(r.stdout).toMatch(/main-26\.3\s+26\.3\s+26\.3\s+.*<- active/);
      expect(r.stdout).not.toContain('_trash');
    });

    test('list before the first start shows the seeded world', () => {
      expect(run(['world', 'list']).stdout).toContain('main-26.3');
    });

    test('new names the world after the newest release and pins that version', () => {
      const r = run(['world', 'new', 'survival'], {}, { env: { FAKE_LATEST_RELEASE: '26.4' } });
      expect(r.code).toBe(0);
      expect(r.state.params![P('active-world')]).toBe('survival-26.4');
      expect(r.state.params![P('version')]).toBe('26.4');
      expect(r.state.params![P('hold-version')]).toBe('false');
      expect(r.stdout).toContain('Created survival-26.4');
    });

    test('new --version picks a specific version', () => {
      const r = run(['world', 'new', 'retro', '--version', '26.2']);
      expect(r.state.params![P('active-world')]).toBe('retro-26.2');
    });

    test('new refuses while running, and refuses bad names or existing worlds', () => {
      expect(run(['world', 'new', 'x'], { service: { desired: 1, running: 1, pending: 0 } }).stderr).toContain('Stop it first');
      expect(run(['world', 'new', 'Bad_Name']).stderr).toContain('lowercase');
      expect(run(['world', 'new', 'main'], twoWorlds, { env: { FAKE_LATEST_RELEASE: '26.3' } }).stderr).toContain('already exists');
    });

    test('load keeps the world on its own version and pauses updates', () => {
      const r = run(['world', 'load', 'creative-26.1'], twoWorlds);
      expect(r.code).toBe(0);
      expect(r.state.params![P('active-world')]).toBe('creative-26.1');
      expect(r.state.params![P('version')]).toBe('26.2');
      expect(r.state.params![P('hold-version')]).toBe('true');
    });

    test('load --upgrade lets the world follow updates', () => {
      const r = run(['world', 'load', 'creative-26.1', '--upgrade'], twoWorlds);
      expect(r.state.params![P('hold-version')]).toBe('false');
      expect(r.stdout).toContain('one-way');
    });

    test('load refuses unknown worlds', () => {
      expect(run(['world', 'load', 'nope-26.3'], twoWorlds).stderr).toContain('no world named nope-26.3');
    });

    test('save while running asks the sidecar (snapshot-request) and waits for it', () => {
      const r = run(['world', 'save', 'before', 'nether'], { service: { desired: 1, running: 1, pending: 0 } });
      expect(r.code).toBe(0);
      expect(r.state.lastSnapshotRequest).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}-\d{2}-\d{2}Z\|before-nether$/);
      expect(r.stdout).toContain('Saved a permanent backup of main-26.3');
    });

    test('save gives up with a clear message if the server never confirms', () => {
      const r = run(['world', 'save'], { service: { desired: 1, running: 1, pending: 0 }, ignoreSnapshotRequests: true });
      expect(r.code).not.toBe(0);
      expect(r.stderr).toContain('did not confirm the backup');
    });

    test('save while stopped copies the latest backup to manual/ with a label tag', () => {
      const r = run(['world', 'save', 'castle'], twoWorlds);
      expect(r.code).toBe(0);
      const manual = Object.keys(r.state.s3!).find((k) => k.startsWith('worlds/friends/main-26.3/manual/'))!;
      expect(manual).toMatch(/manual\/\d{4}-\d{2}-\d{2}T\d{2}-\d{2}-\d{2}Z_26\.3\.tar\.gz$/);
      expect(r.state.tags![manual]).toBe('snapshot-reason=manual&label=castle');
    });

    test('delete needs the typed name, keeps the newest backup in the trash, and never deletes the active world', () => {
      expect(run(['world', 'delete', 'main-26.3'], twoWorlds).stderr).toContain('active world');
      const cancelled = run(['world', 'delete', 'creative-26.1'], twoWorlds, { input: 'no\n' });
      expect(cancelled.code).not.toBe(0);
      expect(cancelled.state.s3![W('creative-26.1', 'WORLD.json')]).toBeDefined();

      const r = run(['world', 'delete', 'creative-26.1'], twoWorlds, { input: 'creative-26.1\n' });
      expect(r.code).toBe(0);
      expect(Object.keys(r.state.s3!).some((k) => k.startsWith('worlds/friends/creative-26.1/'))).toBe(false);
      expect(r.state.s3!['worlds/friends/_trash/creative-26.1/2026-10-01T23-00-00Z_26.2.tar.gz']).toBe('tar2');
    });
  });

  describe('backups, restore, version', () => {
    test('restore accepts only keys of the active world, and only while stopped', () => {
      const key = 'worlds/friends/main-26.3/auto/2026-11-20T23-00-00Z_26.3.tar.gz';
      expect(run(['restore', key]).state.params![P('restore-key')]).toBe(key);
      expect(run(['restore', 'worlds/friends/creative-26.1/auto/x_26.1.tar.gz']).stderr).toContain('belongs to creative-26.1');
      expect(run(['restore', key], { service: { desired: 1, running: 1, pending: 0 } }).stderr).toContain('Stop it first');
      expect(run(['restore', '../../etc/passwd']).code).not.toBe(0);
    });

    test('version hold on/off', () => {
      expect(run(['version', 'hold', 'on']).state.params![P('hold-version')]).toBe('true');
      expect(run(['version', 'hold', 'off']).state.params![P('hold-version')]).toBe('false');
      const show = run(['version'], {}, { env: { FAKE_LATEST_RELEASE: '26.4' } });
      expect(show.stdout).toContain('Minecraft version: 26.3');
      expect(show.stdout).toContain('Newest release:    26.4');
    });

    test('backups lists the active world\'s snapshots', () => {
      const r = run(['backups'], { s3: { 'worlds/friends/main-26.3/auto/2026-11-20T23-00-00Z_26.3.tar.gz': 't' } });
      expect(r.stdout).toContain('worlds/friends/main-26.3/auto/2026-11-20T23-00-00Z_26.3.tar.gz');
    });
  });
});
