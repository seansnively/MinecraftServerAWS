import * as cdk from 'aws-cdk-lib/core';
import * as s3 from 'aws-cdk-lib/aws-s3';
import { Construct } from 'constructs';

export interface StorageProps {
  readonly serverName: string;
  /** Days to keep `shutdown/` snapshots. */
  readonly keepShutdownDays: number;
  /** Days to keep `pre-update/` snapshots. */
  readonly keepPreUpdateDays: number;
}

/** Root prefix for one server's snapshots (matches the Java `SnapshotKey`). */
export function worldPrefix(serverName: string): string {
  return `worlds/${serverName}/`;
}

/**
 * The world's system of record. Layout (written by the Java sidecar):
 *
 *   worlds/<server>/auto/        newest N kept by code (15-min snapshots)
 *   worlds/<server>/shutdown/    expired by lifecycle after keepShutdownDays
 *   worlds/<server>/pre-update/  expired by lifecycle after keepPreUpdateDays
 *   worlds/<server>/manual/      kept forever
 *   worlds/<server>/LATEST.json  pointer to the newest verified snapshot
 */
export class Storage extends Construct {
  public readonly bucket: s3.Bucket;

  constructor(scope: Construct, id: string, props: StorageProps) {
    super(scope, id);
    const root = worldPrefix(props.serverName);

    this.bucket = new s3.Bucket(this, 'Backups', {
      encryption: s3.BucketEncryption.S3_MANAGED,
      blockPublicAccess: s3.BlockPublicAccess.BLOCK_ALL,
      enforceSSL: true,
      versioned: true, // protects against accidental overwrite/delete; old versions expire quickly
      objectOwnership: s3.ObjectOwnership.BUCKET_OWNER_ENFORCED,
      removalPolicy: cdk.RemovalPolicy.RETAIN,
      lifecycleRules: [
        {
          id: 'expire-noncurrent-versions',
          noncurrentVersionExpiration: cdk.Duration.days(7),
          abortIncompleteMultipartUploadAfter: cdk.Duration.days(1),
          expiredObjectDeleteMarker: true,
        },
        { id: 'expire-shutdown', prefix: `${root}shutdown/`, expiration: cdk.Duration.days(props.keepShutdownDays) },
        { id: 'expire-pre-update', prefix: `${root}pre-update/`, expiration: cdk.Duration.days(props.keepPreUpdateDays) },
      ],
    });
    cdk.Validations.of(this.bucket).acknowledge({
      id: 'AwsSolutions-S1',
      reason: 'Server access logs are not needed for a private backup bucket; CloudTrail covers management events.',
    });
  }
}
