import * as cdk from 'aws-cdk-lib/core';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import { Match, Template } from 'aws-cdk-lib/assertions';
import { Network } from '../../lib/constructs/network';
import { NO_BUNDLING, synthServer, TEST_ENV } from '../helpers';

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

  test('security group opens only TCP 25565 inbound', () => {
    template.hasResourceProperties('AWS::EC2::SecurityGroup', {
      SecurityGroupIngress: [
        { IpProtocol: 'tcp', FromPort: 25565, ToPort: 25565, CidrIp: '0.0.0.0/0', Description: 'Minecraft Java Edition' },
      ],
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

  test('IP allow list restricts the game port to a prefix list', () => {
    const stack = new cdk.Stack(new cdk.App({ context: NO_BUNDLING }), 'S', { env: TEST_ENV });
    const list = new ec2.PrefixList(stack, 'Allowed', { maxEntries: 20 });
    new Network(stack, 'Net', { serverName: 'friends', allowedPrefixList: list });

    const t = Template.fromStack(stack);
    // A token peer is rendered as a standalone ingress resource.
    t.hasResourceProperties('AWS::EC2::SecurityGroupIngress', {
      IpProtocol: 'tcp', FromPort: 25565, ToPort: 25565, SourcePrefixListId: Match.anyValue(),
    });
    t.resourceCountIs('AWS::EC2::SecurityGroupIngress', 1);
    // ...and no open-to-the-world inline ingress on the group.
    const sg = Object.values(t.findResources('AWS::EC2::SecurityGroup'))[0];
    expect(sg.Properties.SecurityGroupIngress).toBeUndefined();
  });
});
