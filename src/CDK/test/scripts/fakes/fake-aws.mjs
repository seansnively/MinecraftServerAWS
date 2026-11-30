#!/usr/bin/env node
// Minimal stand-in for the AWS CLI, for testing scripts/mc and scripts/mc.ps1 without an AWS account.
// State lives in the JSON file named by FAKE_AWS_STATE; every call is appended to state.calls.
// It answers exactly the queries the scripts make (text output, tab-separated columns).
import fs from 'node:fs';

const file = process.env.FAKE_AWS_STATE;
const state = JSON.parse(fs.readFileSync(file, 'utf8'));
state.calls ??= [];
state.params ??= {};
state.s3 ??= {};
state.ips ??= [['0.0.0.0/0', 'everyone']];
state.service ??= { desired: 0, running: 0, pending: 0 };

// Normalize: drop global options, collect --flag value / --flag=value pairs.
const raw = process.argv.slice(2);
const positional = [];
const opts = {};
for (let i = 0; i < raw.length; i++) {
  const a = raw[i];
  if (a.startsWith('--')) {
    const eq = a.indexOf('=');
    if (eq > 0) { opts[a.slice(2, eq)] = a.slice(eq + 1); continue; }
    const next = raw[i + 1];
    if (next !== undefined && !next.startsWith('--')) { opts[a.slice(2)] = next; i++; } else { opts[a.slice(2)] = true; }
  } else if (a.startsWith('-') && a.length > 1 && !/^-\d/.test(a)) {
    opts[a.slice(1)] = true; // e.g. -
  } else {
    positional.push(a);
  }
}
const [service, op, ...rest] = positional;
state.calls.push({ service, op, rest, opts });

const out = [];
let code = 0;
function finishStop() {
  if (state.stopping > 0 || !state.shutdownSavePending) return;
  const ts = new Date().toISOString().replace(/\.\d+Z$/, 'Z').replace(/:/g, '-');
  state.s3[`worlds/friends/${state.params['/minecraft/friends/active-world']}/shutdown/${ts}_26.3.tar.gz`] = 'final';
  state.shutdownSavePending = false;
}
const save = () => fs.writeFileSync(file, JSON.stringify(state, null, 2));
const fail = (msg, c = 254) => { process.stderr.write(msg + '\n'); code = c; };

switch (`${service} ${op}`) {
  case 'sts get-caller-identity': out.push('111111111111'); break;
  case 'cloudformation list-stacks': {
    // text output of a JMESPath list: one line, tab-separated
    const stacks = state.stacks ?? (state.noStack ? [] : ['Minecraft-friends']);
    if (stacks.length) out.push(stacks.join('\t'));
    break;
  }
  case 'cloudformation describe-stacks':
    if (state.stacks && !state.stacks.includes(opts['stack-name'])) { fail('Stack does not exist'); break; }
    if (state.noStack) fail('Stack does not exist');
    else out.push(...Object.entries(state.outputs ?? {}).map(([k, v]) => `${k}\t${v}`));
    break;
  case 'ssm get-parameter': {
    // Like the backup sidecar: a pending snapshot request is handled and reset to "none".
    if (opts.name.endsWith('/snapshot-request') && state.params[opts.name] !== 'none' && state.service.running > 0) {
      state.lastSnapshotRequest = state.params[opts.name];
      if (!state.ignoreSnapshotRequests) state.params[opts.name] = 'none';
    }
    const v = state.params[opts.name];
    if (v === undefined) fail(`ParameterNotFound: ${opts.name}`); else out.push(v);
    break;
  }
  case 'ssm put-parameter': state.params[opts.name] = String(opts.value); break;
  case 'ecs describe-services': {
    const s = state.service; out.push(`${s.desired}\t${s.running}\t${s.pending}`); break;
  }
  case 'ecs update-service': {
    const n = Number(opts['desired-count']);
    state.service = { desired: n, running: n, pending: 0 };
    if (n === 0) {
      // Like ECS: runningCount drops at once, but the task keeps STOPPING while the final backup is taken.
      state.stopping = state.stoppingPolls ?? 0;
      state.shutdownSavePending = !state.noShutdownSave;
      finishStop();
    }
    break;
  }
  case 'ecs list-tasks':
    if (opts['desired-status'] === 'STOPPED') { out.push(state.stopping > 0 ? 'arn:aws:ecs:us-east-1:111111111111:task/mc/old' : 'None'); break; }
    out.push(state.service.running > 0 ? 'arn:aws:ecs:us-east-1:111111111111:task/mc/abc' : 'None'); break;
  case 'ecs describe-tasks':
    if (String(opts.query).includes('lastStatus')) {
      out.push(String(state.stopping > 0 ? 1 : 0));
      if (state.stopping > 0) state.stopping -= 1;
      finishStop();
    } else if (String(opts.query).includes('healthStatus')) out.push(state.health ?? 'HEALTHY');
    else if (String(opts.query).includes('exitCode')) out.push(String(state.updaterExitCode ?? 0));
    break;
  case 'ecs run-task':
    if (state.updaterNewVersion) state.params['/minecraft/friends/version'] = state.updaterNewVersion;
    out.push('arn:aws:ecs:us-east-1:111111111111:task/mc/updater');
    break;
  case 'ecs wait': break;
  case 'lambda invoke': {
    const payload = JSON.parse(opts.payload);
    state.lastValidate = payload.validate;
    const bad = /7pm/.test(payload.validate);
    const lines = bad
      ? ['INVALID', 'ERROR: weekly.friday[0]: "7pm-11pm" is not HH:MM-HH:MM (use 24-hour time in quotes, e.g. "19:00-23:00")']
      : ['VALID', 'NEXT: Fri Nov 27, 7:00 PM - 11:00 PM', 'NEXT: Fri Dec 4, 7:00 PM - 11:00 PM'];
    const body = { valid: !bad, errors: bad ? [lines[1].slice(7)] : [], report: Buffer.from(lines.join('\n') + '\n').toString('base64') };
    fs.writeFileSync(rest[0], JSON.stringify(body));
    out.push('200');
    break;
  }
  case 's3api list-objects-v2': {
    const prefix = opts.prefix ?? '';
    const keys = Object.keys(state.s3).filter((k) => k.startsWith(prefix)).sort();
    if (opts.delimiter) {
      const prefixes = [...new Set(keys.map((k) => k.slice(prefix.length)).filter((k) => k.includes('/')).map((k) => prefix + k.split('/')[0] + '/'))];
      out.push(prefixes.length ? prefixes.join('\t') : 'None');
    } else {
      out.push(keys[0] ?? 'None');
    }
    break;
  }
  case 's3api copy-object': {
    const src = String(opts['copy-source']).split('/').slice(1).join('/');
    if (!(src in state.s3)) { fail('NoSuchKey'); break; }
    state.s3[opts.key] = state.s3[src];
    state.tags ??= {};
    if (opts.tagging) state.tags[opts.key] = opts.tagging;
    out.push('etag');
    break;
  }
  case 's3 cp': {
    const key = rest[0].replace(/^s3:\/\/[^/]+\//, '');
    if (key in state.s3) process.stdout.write(state.s3[key]); else fail('404', 1);
    break;
  }
  case 's3 rm': {
    const prefix = rest[0].replace(/^s3:\/\/[^/]+\//, '');
    for (const k of Object.keys(state.s3)) if (k.startsWith(prefix)) delete state.s3[k];
    break;
  }
  case 's3 ls': {
    const prefix = rest[0].replace(/^s3:\/\/[^/]+\//, '');
    for (const k of Object.keys(state.s3).filter((k) => k.startsWith(prefix)).sort()) out.push(`2026-11-21 19:45:00    1048576 ${k}`);
    break;
  }
  case 'logs filter-log-events': out.push(...(state.logEvents ?? [])); break;
  case 'ec2 get-managed-prefix-list-entries': out.push(...state.ips.map((e) => e.join('\t'))); break;
  case 'ec2 describe-managed-prefix-lists': out.push('7'); break;
  case 'ec2 modify-managed-prefix-list': {
    const parse = (v) => Object.fromEntries(String(v).split(',').map((kv) => kv.split('=')));
    if (opts['add-entries']) { const e = parse(opts['add-entries']); state.ips.push([e.Cidr, e.Description]); }
    if (opts['remove-entries']) {
      const gone = [opts['remove-entries'], ...rest].map((v) => parse(v).Cidr);
      state.ips = state.ips.filter(([c]) => !gone.includes(c));
    }
    out.push('ok');
    break;
  }
  case 'logs tail': out.push('2026-11-21T19:45:00 [Server thread/INFO]: Done (3.2s)!'); break;
  default: fail(`fake-aws: unsupported command: ${service} ${op}`, 2);
}

save();
if (out.length) process.stdout.write(out.join('\n') + '\n');
process.exit(code);
