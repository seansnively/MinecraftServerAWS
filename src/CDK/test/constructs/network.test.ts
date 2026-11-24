import { Match } from 'aws-cdk-lib/assertions';
import { synthServer } from '../helpers';

describe('Network', () => {
  const { template } = synthServer();

  test('public subnets only, no NAT gateway', () => {
    template.resourceCountIs('AWS::EC2::NatGateway', 0);
    template.resourceCountIs('AWS::EC2::Subnet', 2);
    template.allResourcesProperties('AWS::EC2::Subnet', { MapPublicIpOnLaunch: true });
    template.resourceCountIs('AWS::EC2::InternetGateway', 1);
  });

  test('has a free S3 gateway endpoint', () => {
    template.hasResourceProperties('AWS::EC2::VPCEndpoint', {
      VpcEndpointType: 'Gateway',
      ServiceName: Match.objectLike({ 'Fn::Join': Match.arrayWith([Match.arrayWith([Match.stringLikeRegexp('s3')])]) }),
    });
  });

  test('the only inbound rule is TCP 25565 from the IP allow list', () => {
    template.resourceCountIs('AWS::EC2::SecurityGroupIngress', 1);
    template.hasResourceProperties('AWS::EC2::SecurityGroupIngress', {
      IpProtocol: 'tcp', FromPort: 25565, ToPort: 25565, SourcePrefixListId: Match.anyValue(),
    });
    for (const sg of Object.values(template.findResources('AWS::EC2::SecurityGroup'))) {
      expect(sg.Properties.SecurityGroupIngress).toBeUndefined();
    }
  });

  test('the IP allow list ships switched off (open to all) with room for players', () => {
    template.hasResourceProperties('AWS::EC2::PrefixList', {
      AddressFamily: 'IPv4', MaxEntries: 40, Entries: [{ Cidr: '0.0.0.0/0', Description: 'everyone' }],
    });
  });

  test('RCON port 25575 is never exposed', () => {
    const groups = template.findResources('AWS::EC2::SecurityGroup');
    const ingress = template.findResources('AWS::EC2::SecurityGroupIngress');
    const all = JSON.stringify({ groups, ingress });
    expect(all).not.toContain('25575');
  });

  test('Elastic IP exists and is retained', () => {
    template.hasResource('AWS::EC2::EIP', {
      Properties: { Domain: 'vpc', Tags: Match.arrayWith([{ Key: 'Name', Value: 'minecraft-friends' }]) },
      DeletionPolicy: 'Retain',
      UpdateReplacePolicy: 'Retain',
    });
  });
});
