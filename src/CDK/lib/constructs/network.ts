import * as cdk from 'aws-cdk-lib/core';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import { Construct } from 'constructs';

export const MINECRAFT_PORT = 25565;
/** Prefix-list capacity; counts toward the 60-rules-per-security-group quota. */
export const MAX_ALLOWED_IPS = 40;
/** While this entry is in the list, IP filtering is off. */
export const OPEN_TO_ALL = '0.0.0.0/0';

export interface NetworkProps {
  readonly serverName: string;
}

/**
 * VPC, security group and the server's fixed public address.
 *
 * - Public subnets only, in 2 AZs, with **no NAT gateway** (~$33/mo saved). The instance reaches
 *   Mojang/ECR/AWS APIs through its public IP and the internet gateway.
 * - Free S3 gateway endpoint, so snapshot traffic stays on the AWS network.
 * - Security group: only TCP 25565 inbound. RCON (25575) is never opened; the sidecar reaches it on localhost.
 * - One Elastic IP (RETAIN). Instance user data attaches it at boot.
 * - IP allow list: the game port only accepts addresses in `allowedIps` (a managed prefix list). It ships with
 *   0.0.0.0/0 in it (= off). `mc ips` edits the entries directly, so no redeploy; CloudFormation leaves them
 *   alone as long as the entries in this template don't change.
 */
export class Network extends Construct {
  public readonly vpc: ec2.Vpc;
  public readonly securityGroup: ec2.SecurityGroup;
  public readonly elasticIp: ec2.CfnEIP;
  public readonly allowedIps: ec2.PrefixList;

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
    this.allowedIps = new ec2.PrefixList(this, 'AllowedIps', {
      prefixListName: `minecraft-${props.serverName}-allowed-ips`,
      addressFamily: ec2.AddressFamily.IP_V4,
      maxEntries: MAX_ALLOWED_IPS,
      entries: [{ cidr: OPEN_TO_ALL, description: 'everyone' }],
    });
    this.securityGroup.addIngressRule(ec2.Peer.prefixList(this.allowedIps.prefixListId), ec2.Port.tcp(MINECRAFT_PORT), 'Minecraft Java Edition');

    this.elasticIp = new ec2.CfnEIP(this, 'ElasticIp', {
      domain: 'vpc',
      tags: [{ key: 'Name', value: `minecraft-${props.serverName}` }],
    });
    // The address players save in their server list: never release it on stack updates/deletes.
    this.elasticIp.applyRemovalPolicy(cdk.RemovalPolicy.RETAIN);
  }
}
