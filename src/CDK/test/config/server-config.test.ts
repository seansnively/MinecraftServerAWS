import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { loadServerConfig, parseServerConfig } from '../../lib/config/server-config';

describe('server.yaml parsing', () => {
  test('applies defaults to a minimal config', () => {
    const cfg = parseServerConfig('serverName: friends\n');
    expect(cfg).toMatchObject({
      serverName: 'friends',
      size: 'medium',
      difficulty: 'normal',
      maxPlayers: 10,
      viewDistance: 10,
      simulationDistance: 10,
      players: [],
      ops: [],
      alerts: { monthlyBudgetUsd: 15 },
    });
  });

  test('the checked-in config/server.yaml is valid', () => {
    // Parsed on its own so a developer's server.local.yaml can't affect the test.
    const cfg = parseServerConfig(fs.readFileSync(path.join(__dirname, '..', '..', 'config', 'server.yaml'), 'utf8'));
    expect(cfg.serverName).toBe('friends');
  });

  test('server.local.yaml overrides shared settings and merges alerts', () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'cfg-'));
    const file = path.join(dir, 'server.yaml');
    fs.writeFileSync(file, 'serverName: friends\nsize: large\nalerts: { monthlyBudgetUsd: 20 }\n');
    expect(loadServerConfig(file).players).toEqual([]);
    fs.writeFileSync(path.join(dir, 'server.local.yaml'), 'players: [Alice]\nalerts: { email: owner@example.com }\n');
    expect(loadServerConfig(file)).toMatchObject({
      size: 'large', players: ['Alice'], alerts: { email: 'owner@example.com', monthlyBudgetUsd: 20 },
    });
    fs.writeFileSync(path.join(dir, 'server.local.yaml'), 'player: [Alice]\n');
    expect(() => loadServerConfig(file)).toThrow(/Unrecognized key/i);
  });

  test('accepts a full config', () => {
    const cfg = parseServerConfig(`
serverName: friday-crew
size: large
motd: hello
difficulty: hard
players: [Alice, Bob_2]
ops: [alice]
alerts: { email: owner@example.com, monthlyBudgetUsd: 20 }
`);
    expect(cfg.players).toEqual(['Alice', 'Bob_2']);
    expect(cfg.alerts.email).toBe('owner@example.com');
  });

  test.each([
    ['bad server name', 'serverName: Friends!', /serverName/],
    ['unknown size', 'serverName: friends\nsize: huge', /size/],
    ['invalid username', 'serverName: friends\nplayers: ["no spaces allowed"]', /players\.0/],
    ['op not in players', 'serverName: friends\nplayers: [Alice]\nops: [Bob]', /op 'Bob'/],
    ['bad email', 'serverName: friends\nalerts: { email: nope }', /alerts\.email/],
    ['unknown key (typo)', 'serverName: friends\nplayer: [Alice]', /Unrecognized key/i],
    ['view distance above 32', 'serverName: friends\nviewDistance: 33', /viewDistance/],
    ['view distance below 3', 'serverName: friends\nviewDistance: 2', /viewDistance/],
    ['simulation distance below 5', 'serverName: friends\nsimulationDistance: 4', /simulationDistance/],
    ['empty file', '', /serverName/],
  ])('rejects %s', (_name, yaml, message) => {
    expect(() => parseServerConfig(yaml)).toThrow(message);
  });
});
