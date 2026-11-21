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
      players: [],
      ops: [],
      alerts: { monthlyBudgetUsd: 15 },
    });
  });

  test('the checked-in config/server.yaml is valid', () => {
    const cfg = loadServerConfig(path.join(__dirname, '..', '..', 'config', 'server.yaml'));
    expect(cfg.serverName).toBe('friends');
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
    ['empty file', '', /serverName/],
  ])('rejects %s', (_name, yaml, message) => {
    expect(() => parseServerConfig(yaml)).toThrow(message);
  });
});
