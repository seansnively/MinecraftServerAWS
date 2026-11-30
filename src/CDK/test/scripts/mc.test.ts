import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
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

    test('setup with no name picks the only server in the account', () => {
      const r = run(['setup'], {}, { env: { MC_SERVER: '' } });
      expect(r.code).toBe(0);
      expect(r.stdout).toContain('Found one server: friends');
      expect(r.stdout).toContain("controls 'friends'");
    });

    test('setup with no name and several servers lists them and asks to pick', () => {
      const r = run(['setup'], { stacks: ['Minecraft-friends', 'Minecraft-school', 'MinecraftOther', 'Other-stack'] }, { env: { MC_SERVER: '' } });
      expect(r.code).not.toBe(0);
      expect(r.stdout).toMatch(/friends[\s\S]*school/);
      expect(r.stdout).not.toContain('Other');
      expect(r.stderr).toContain('mc setup <name>');
    });

    test('setup with a wrong name shows the real ones', () => {
      const r = run(['setup', 'nope'], { stacks: ['Minecraft-friends'] }, { env: { MC_SERVER: '' } });
      expect(r.code).not.toBe(0);
      expect(r.stderr).toContain("no server called 'nope'");
      expect(r.stderr).toContain('friends');
    });

    test('servers lists every Minecraft server and marks the selected one', () => {
      const config = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'mc-cfg-')), 'config');
      fs.writeFileSync(config, 'server=friends\n');
      const r = run(['servers'], { stacks: ['Minecraft-friends', 'Minecraft-school'] }, { env: { MC_CONFIG: config } });
      expect(r.code).toBe(0);
      expect(r.stdout).toMatch(/friends +<- selected/);
      expect(r.stdout).toMatch(/^ {2}school$/m);
    });

    test('servers explains when the account has none', () => {
      const r = run(['servers'], { stacks: [] });
      expect(r.code).not.toBe(0);
      expect(r.stderr).toContain('no Minecraft servers found');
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

    test('stop waits for the task to finish stopping, then confirms the final backup exists', () => {
      const r = run(['stop'], { service: { desired: 1, running: 1, pending: 0 }, stoppingPolls: 3 });
      expect(r.code).toBe(0);
      expect(r.stdout).toMatch(/Final backup saved: \d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2} +shutdown/);
      expect(r.state.service).toEqual({ desired: 0, running: 0, pending: 0 });
      expect(r.state.stopping).toBe(0);
      const polls = r.state.calls!.filter((c) => c.op === 'describe-tasks' && String(c.opts.query).includes('lastStatus'));
      expect(polls.length).toBeGreaterThanOrEqual(3);
    });

    test('stop never claims a backup that was not made', () => {
      const r = run(['stop'], { service: { desired: 1, running: 1, pending: 0 }, noShutdownSave: true });
      expect(r.code).not.toBe(0);
      expect(r.stdout).not.toContain('Final backup saved');
      expect(r.stderr).toContain('no final backup was found');
    });

    test('stop while already stopping waits for it, and finds that backup', () => {
      const r = run(['stop'], { stopping: 2, shutdownSavePending: true });
      expect(r.code).toBe(0);
      expect(r.state.calls!.some((c) => c.op === 'update-service')).toBe(false);
      expect(r.stdout).toContain('Final backup saved');
    });

    test('while stopping: status says so, world commands refuse, start waits first', () => {
      const stopping = { stopping: 5, shutdownSavePending: true };
      expect(run(['status'], stopping).stdout).toContain('STOPPING (saving the final backup)');
      expect(run(['world', 'new', 'x', '--version', '26.3'], stopping).stderr).toContain('still stopping');
      const start = run(['start'], { stopping: 2, shutdownSavePending: true });
      expect(start.stdout).toContain('still saving');
      const ops = start.state.calls!.map((c) => c.op);
      expect(ops.lastIndexOf('describe-tasks')).toBeLessThan(ops.length);
      expect(start.state.service!.desired).toBe(1);
      expect(start.state.stopping).toBe(0);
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
      expect(r.stdout).toMatch(/creative-26\.1\s+survival\s+26\.1\s+26\.2/);
      expect(r.stdout).toMatch(/main-26\.3\s+survival\s+26\.3\s+26\.3\s+.*<- active/);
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

    test('load --upgrade still starts on the world\'s own version, so the updater backs it up first', () => {
      expect(run(['world', 'load', 'creative-26.1', '--upgrade'], twoWorlds).state.params![P('version')]).toBe('26.2');
    });

    test('load --upgrade lets the world follow updates', () => {
      const r = run(['world', 'load', 'creative-26.1', '--upgrade'], twoWorlds);
      expect(r.state.params![P('hold-version')]).toBe('false');
      expect(r.stdout).toContain('one-way');
    });

    test('new records mode and seed (negative and text seeds too)', () => {
      const v = (args: string[]) => run(['world', 'new', 'build', '--version', '26.3', ...args]).state.params![P('new-world')];
      expect(v([])).toBe('build-26.3|survival|');
      expect(v(['--creative', '--seed', '-4242'])).toBe('build-26.3|creative|-4242');
      expect(v(['--survival', '--seed', 'my cool seed'])).toBe('build-26.3|survival|my cool seed');
    });

    test('new rejects bad options and unsafe seeds without changing anything', () => {
      for (const args of [['--hardcore'], ['--seed'], ['--seed', 'a|b'], ['--seed', 'a\nb'], ['--seed', 'x'.repeat(65)]]) {
        const r = run(['world', 'new', 'build', ...args]);
        expect(r.code).not.toBe(0);
        expect(r.state.params![P('active-world')]).toBe('main-26.3');
      }
    });

    test('list shows mode and seed, and "never" for an unplayed world', () => {
      const r = run(['world', 'list'], { s3: { [W('main-26.3', 'WORLD.json')]: worldJson('26.3', '26.3', null, 'creative', '-4242') } });
      expect(r.stdout).toMatch(/main-26\.3\s+creative\s+26\.3\s+26\.3\s+-4242\s+never {2}<- active/);
    });

    const withOldSave = { s3: { ...twoWorlds.s3,
      'worlds/friends/creative-26.1/pre-update/2026-09-01T10-00-00Z_26.1.tar.gz': 'old' } };

    test('select: pick a world, Enter continues where it left off', () => {
      const r = run(['world', 'select'], withOldSave, { input: '1\n\n' });
      expect(r.code).toBe(0);
      expect(r.state.params![P('active-world')]).toBe('creative-26.1');
      expect(r.state.params![P('restore-key')]).toBe('latest');
      expect(r.state.params![P('version')]).toBe('26.2');
      expect(r.stdout).toMatch(/1\) 2026-10-01 23:00:00 {2}shutdown .*26\.2[\s\S]*2\) 2026-09-01 10:00:00 {2}pre-update .*26\.1/);
    });

    test('select: an older save opens on the Minecraft version it was saved with', () => {
      const r = run(['world', 'select'], withOldSave, { input: '1\n2\n' });
      expect(r.state.params![P('restore-key')]).toBe('worlds/friends/creative-26.1/pre-update/2026-09-01T10-00-00Z_26.1.tar.gz');
      expect(r.state.params![P('version')]).toBe('26.1');
      expect(r.state.params![P('hold-version')]).toBe('true');
    });

    test('select: cancelling, a bad number, or a running server changes nothing', () => {
      for (const input of ['\n', '9\n', 'abc\n', '1\n9\n']) {
        const r = run(['world', 'select'], withOldSave, { input });
        expect(r.code).not.toBe(0);
        expect(r.state.calls!.some((c) => c.op === 'put-parameter')).toBe(false);
      }
      expect(run(['world', 'select'], { ...withOldSave, service: { desired: 1, running: 1, pending: 0 } }).stderr).toContain('Stop it first');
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

  describe('connections and IP filtering', () => {
    const at = (m: string) => `1795750751000\t[03:39:11] [Server thread/INFO]: ${m}`;
    const logEvents = [
      // First two lines are copied from the real 26.3 server.
      at('StrangerGuy (/172.17.0.1:52182) lost connection: You are not white-listed on this server!'),
      at('Faker (/5.6.7.8:51076) lost connection: Disconnected'),
      at('Alice[/9.8.7.6:4000] logged in with entity id 12 at (0.5, 64.0, 0.5)'),
      at('Alice lost connection: Disconnected'),
      at('<Bob> Evil (/1.1.1.1:1) lost connection: You are not white-listed'),
      at('[Bob] Evil[/1.1.1.1:1] logged in with entity id'),
    ];

    test('connections shows who, from where, and the outcome; chat cannot fake entries', () => {
      const r = run(['connections'], { logEvents });
      expect(r.code).toBe(0);
      expect(r.stdout).toMatch(/StrangerGuy +172\.17\.0\.1 +REFUSED: not on the player list/);
      expect(r.stdout).toMatch(/Faker +5\.6\.7\.8 +FAILED: .*not verified/);
      expect(r.stdout).toMatch(/Alice +9\.8\.7\.6 +JOINED/);
      expect(r.stdout).not.toContain('1.1.1.1');
      expect(run(['connections'], {}).stdout).toContain('(none)');
      expect(run(['connections', 'soon']).code).not.toBe(0);
    });

    test('connections says when blocked addresses are invisible', () => {
      expect(run(['connections'], { ips: [['9.8.7.6/32', 'Alice']] }).stdout).toContain('IP filtering is on');
      expect(run(['connections'], {}).stdout).not.toContain('IP filtering is on');
    });

    test('ips reports off by default and on when restricted', () => {
      expect(run(['ips']).stdout).toContain('IP filtering is OFF');
      expect(run(['ips'], { ips: [['9.8.7.6/32', 'Alice']] }).stdout).toMatch(/is ON[\s\S]*9\.8\.7\.6\/32 +Alice/);
    });

    test('add by address, or by player using the address they really joined from', () => {
      expect(run(['ips', 'add', '1.2.3.4', 'Bob']).state.ips).toContainEqual(['1.2.3.4/32', 'Bob']);
      expect(run(['ips', 'add', 'alice'], { logEvents }).state.ips).toContainEqual(['9.8.7.6/32', 'alice']);
      for (const name of ['StrangerGuy', 'Faker']) expect(run(['ips', 'add', name], { logEvents }).stderr).toContain("hasn't joined");
      for (const bad of ['1.2.3.999', '0.0.0.0/0', '1.2.3']) expect(run(['ips', 'add', bad]).code).not.toBe(0);
    });

    test('a fresh deploy (empty list) is on; add works, and start warns until someone is allowed', () => {
      const r = run(['ips'], { ips: [] });
      expect(r.code).toBe(0);
      expect(r.stdout).toMatch(/is ON[\s\S]*\(none\)/);
      expect(run(['ips', 'add', '1.2.3.4', 'Bob'], { ips: [] }).state.ips).toEqual([['1.2.3.4/32', 'Bob']]);
      expect(run(['ips', 'off'], { ips: [] }).state.ips).toEqual([['0.0.0.0/0', 'everyone']]);
      expect(run(['start'], { ips: [] }).stderr).toContain('nobody can connect yet');
      expect(run(['start']).stderr).not.toContain('nobody can connect yet');
    });

    test('on needs at least one address; on/off round trip keeps the list', () => {
      expect(run(['ips', 'on']).stderr).toContain('nobody could connect');
      const on = run(['ips', 'on'], { ips: [['0.0.0.0/0', 'everyone'], ['1.2.3.4/32', 'Bob']] });
      expect(on.state.ips).toEqual([['1.2.3.4/32', 'Bob']]);
      expect(run(['ips', 'off'], { ips: on.state.ips }).state.ips).toEqual([['1.2.3.4/32', 'Bob'], ['0.0.0.0/0', 'everyone']]);
    });

    test('remove works by player, and never removes the last address while filtering is on', () => {
      const ips = [['1.2.3.4/32', 'Bob'], ['5.5.5.5/32', 'Bob'], ['9.8.7.6/32', 'Alice']];
      expect(run(['ips', 'remove', 'bob'], { ips }).state.ips).toEqual([['9.8.7.6/32', 'Alice']]);
      expect(run(['ips', 'remove', 'Alice'], { ips: [['9.8.7.6/32', 'Alice']] }).stderr).toContain('last allowed address');
      expect(run(['ips', 'remove', 'everyone']).code).not.toBe(0);
    });
  });

  describe('backups, restore, version', () => {
    test('restoring a save from an older version runs that version; latest goes back', () => {
      const s3 = { [W('main-26.3', 'WORLD.json')]: worldJson('26.3', '26.4') };
      const old = run(['restore', 'worlds/friends/main-26.3/pre-update/2026-11-20T23-00-00Z_26.2.tar.gz'], { s3 });
      expect(old.state.params![P('version')]).toBe('26.2');
      expect(old.state.params![P('hold-version')]).toBe('true');
      expect(run(['restore', 'latest'], { s3, params: old.state.params }).state.params![P('version')]).toBe('26.4');
    });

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
