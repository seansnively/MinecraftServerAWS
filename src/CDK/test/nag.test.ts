import * as cdk from 'aws-cdk-lib/core';
import * as iam from 'aws-cdk-lib/aws-iam';
import { AwsSolutionsChecks } from 'cdk-nag';
import { parseServerConfig } from '../lib/config/server-config';
import { MinecraftStack } from '../lib/minecraft-stack';
import { NO_BUNDLING, TEST_ENV } from './helpers';

/** The whole stack must pass cdk-nag AwsSolutions; every exception needs an explicit acknowledgement. */
describe('cdk-nag AwsSolutions', () => {
  function appWithNag(): cdk.App {
    const app = new cdk.App({ context: NO_BUNDLING });
    cdk.Validations.of(app).addPlugins(new AwsSolutionsChecks(app));
    return app;
  }

  test('stack has no unacknowledged findings', () => {
    const app = appWithNag();
    new MinecraftStack(app, 'Minecraft-friends', {
      config: parseServerConfig('serverName: friends\nplayers: [Alice]\nops: [Alice]\n'),
      env: TEST_ENV,
    });
    expect(() => app.synth()).not.toThrow();
  });

  test('sanity check: an unacknowledged violation fails synth', () => {
    const app = appWithNag();
    const stack = new cdk.Stack(app, 'Bad', { env: TEST_ENV });
    new iam.Role(stack, 'Role', {
      assumedBy: new iam.ServicePrincipal('lambda.amazonaws.com'),
      managedPolicies: [iam.ManagedPolicy.fromAwsManagedPolicyName('AdministratorAccess')],
    });
    expect(() => app.synth()).toThrow();
  });
});
