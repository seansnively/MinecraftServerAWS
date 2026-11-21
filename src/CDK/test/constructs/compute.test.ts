import { Match, Template } from 'aws-cdk-lib/assertions';
import { synthServer } from '../helpers';

/** Launch template user data as plain text (tokens rendered as JSON). */
function userDataText(template: Template): string {
  const lt = Object.values(template.findResources('AWS::EC2::LaunchTemplate'))[0];
  const join = lt.Properties.LaunchTemplateData.UserData['Fn::Base64']['Fn::Join'];
  return (join[1] as unknown[]).map((p) => (typeof p === 'string' ? p : JSON.stringify(p))).join(join[0]);
}

describe('Compute', () => {
  const { template } = synthServer();

  test('ASG scales between 0 and 1 instance', () => {
    template.hasResourceProperties('AWS::AutoScaling::AutoScalingGroup', { MinSize: '0', MaxSize: '1' });
  });

  test('launch template: m8g.large, ARM AL2023 ECS AMI, IMDSv2, encrypted gp3 root, public IP', () => {
    template.hasResourceProperties('AWS::EC2::LaunchTemplate', {
      LaunchTemplateData: Match.objectLike({
        InstanceType: 'm8g.large',
        MetadataOptions: { HttpTokens: 'required' },
        BlockDeviceMappings: [{ DeviceName: '/dev/xvda', Ebs: { VolumeSize: 30, VolumeType: 'gp3', Encrypted: true, DeleteOnTermination: true } }],
        NetworkInterfaces: [Match.objectLike({ AssociatePublicIpAddress: true, DeviceIndex: 0 })],
      }),
    });
    const params = JSON.stringify(template.toJSON().Parameters);
    expect(params).toMatch(/amazon-linux-2023\/arm64\/recommended\/image_id/);
  });

  test('instance type follows the size preset', () => {
    const large = synthServer({ size: 'large' }).template;
    large.hasResourceProperties('AWS::EC2::LaunchTemplate', {
      LaunchTemplateData: Match.objectLike({ InstanceType: 'm8g.xlarge' }),
    });
  });

  test('capacity provider: managed scaling to 100% with termination protection', () => {
    template.hasResourceProperties('AWS::ECS::CapacityProvider', {
      AutoScalingGroupProvider: {
        ManagedScaling: Match.objectLike({ Status: 'ENABLED', TargetCapacity: 100 }),
        ManagedTerminationProtection: 'ENABLED',
      },
    });
  });

  test('user data prepares /data, sets agent stop timeout and attaches the EIP before ECS starts', () => {
    const text = userDataText(template);
    expect(text).toContain('mkdir -p /var/lib/minecraft && chown 1000:1000 /var/lib/minecraft');
    expect(text).toContain('ECS_CONTAINER_STOP_TIMEOUT=300s');
    expect(text).toMatch(/aws ec2 associate-address --region us-east-1 --allocation-id .*AllocationId.* --instance-id "\$IID" --allow-reassociation/);
    expect(text).toContain('systemctl poweroff');
    // CDK appends ECS_CLUSTER after our commands: the script must not exit early.
    expect(text).not.toMatch(/\bexit 0\b/);
    expect(text.indexOf('associate-address')).toBeLessThan(text.indexOf('ECS_CLUSTER'));
  });

  test('instance may associate only this EIP, only with instances tagged for this server', () => {
    const statements = Object.values(template.findResources('AWS::IAM::Policy'))
      .flatMap((p) => p.Properties.PolicyDocument.Statement as Array<Record<string, unknown>>)
      .filter((s) => s.Action === 'ec2:AssociateAddress');

    expect(statements).toHaveLength(2);
    expect(JSON.stringify(statements[0].Resource)).toContain(':elastic-ip/');
    expect(statements[1].Condition).toEqual({ StringEquals: { 'aws:ResourceTag/minecraft:server': 'friends' } });
  });

  test('instances are tagged so the IAM condition matches', () => {
    template.hasResourceProperties('AWS::AutoScaling::AutoScalingGroup', {
      Tags: Match.arrayWith([{ Key: 'minecraft:server', PropagateAtLaunch: true, Value: 'friends' }]),
    });
  });
});
