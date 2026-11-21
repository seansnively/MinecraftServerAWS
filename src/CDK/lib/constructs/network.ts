import * as cdk from 'aws-cdk-lib/core';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import { Construct } from 'constructs';

export const MINECRAFT_PORT = 25565;

export interface NetworkProps {
  readonly serverName: string;
  /**
   * When set, only these source addresses may reach the game port (IP allow list, decision 9).
   * When omitted, the game port is open to the internet; the player whitelist does the gatekeeping.
   */
  readonly allowedPrefixList?: ec2.IPrefixList;
}

/**
 * VPC, security group and the server's fixed public address.
 *
 * - Public subnets only, in 2 AZs, with **no NAT gateway** (~$33/mo saved). The instance reaches
 *   Mojang/ECR/AWS APIs through its public IP and the internet gateway.
 * - Free S3 gateway endpoint, so snapshot traffic stays on the AWS network.
 * - Security group: only TCP 25565 inbound. RCON (25575) is never opened; the sidecar reaches it on localhost.
 * - One Elastic IP (RETAIN). The EIP-attach Lambda associates it with each new instance at launch.
 */
export class Network extends Construct {
  public readonly vpc: ec2.Vpc;
  public readonly securityGroup: ec2.SecurityGroup;
  public readonly elasticIp: ec2.CfnEIP;

  constructor(scope: Construct, id: string, props: NetworkProps) {
    super(scope, id);

    this.vpc = new ec2.Vpc(this, 'Vpc', {
      ipAddresses: ec2.IpAddresses.cidr('10.42.0.0/16'),
      maxAzs: 2,
      natGateways: 0,
      subnetConfiguration: [{ name: 'Public', subnetType: ec2.SubnetType.PUBLIC, cidrMask: 24, mapPublicIpOnLaunch: true }],
      gatewayEndpoints: { S3: { service: ec2.GatewayVpcEndpointAwsService.S3 } },
    });
    cdk.Validations.of(this.vpc).acknowledge({
      id: 'AwsSolutions-VPC7',
      reason: 'VPC flow logs cost more than the server itself at this scale; server and SG logs cover troubleshooting.',
    });

    this.securityGroup = new ec2.SecurityGroup(this, 'ServerSecurityGroup', {
      vpc: this.vpc,
      description: `Minecraft ${props.serverName}: game port only`,
      allowAllOutbound: true, // Mojang session/auth + downloads, ECR, S3, SSM, CloudWatch
    });
    const peer = props.allowedPrefixList
      ? ec2.Peer.prefixList(props.allowedPrefixList.prefixListId)
      : ec2.Peer.anyIpv4();
    this.securityGroup.addIngressRule(peer, ec2.Port.tcp(MINECRAFT_PORT), 'Minecraft Java Edition');
    if (!props.allowedPrefixList) {
      cdk.Validations.of(this.securityGroup).acknowledge({
        id: 'AwsSolutions-EC23',
        reason: 'Public game server; access is enforced by online-mode auth + an enforced whitelist (IP allow list is opt-in).',
      });
    }

    this.elasticIp = new ec2.CfnEIP(this, 'ElasticIp', {
      domain: 'vpc',
      tags: [{ key: 'Name', value: `minecraft-${props.serverName}` }],
    });
    // The address players save in their server list: never release it on stack updates/deletes.
    this.elasticIp.applyRemovalPolicy(cdk.RemovalPolicy.RETAIN);
  }
}
