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

/** S3 object tag that the sidecar sets on every snapshot; lifecycle rules match on it. */
export const REASON_TAG = 'snapshot-reason';

/** Days a deleted world's last snapshot stays in `_trash/`. */
export const TRASH_DAYS = 30;

/**
 * System of record for all worlds on a server. Layout (written by the Java sidecar):
 *
 *   worlds/<server>/<world-id>/WORLD.json        world metadata (created/last version, hold)
 *   worlds/<server>/<world-id>/LATEST.json       pointer to the newest verified snapshot
 *   worlds/<server>/<world-id>/auto/...          newest N kept by code (15-min snapshots)
 *   worlds/<server>/<world-id>/shutdown/...      tag snapshot-reason=shutdown,   expires after keepShutdownDays
 *   worlds/<server>/<world-id>/pre-update/...    tag snapshot-reason=pre-update, expires after keepPreUpdateDays
 *   worlds/<server>/<world-id>/manual/...        kept forever
 *   worlds/<server>/_trash/<world-id>/...        last snapshot of a deleted world, expires after 30 days
 *
 * World ids are `<name>-<created version>`, e.g. `main-26.3`. Because lifecycle prefixes can't
 * wildcard the world id, retention matches on the `snapshot-reason` object tag instead.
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
        {
          id: 'expire-shutdown',
          prefix: root,
          tagFilters: { [REASON_TAG]: 'shutdown' },
          expiration: cdk.Duration.days(props.keepShutdownDays),
        },
        {
          id: 'expire-pre-update',
          prefix: root,
          tagFilters: { [REASON_TAG]: 'pre-update' },
          expiration: cdk.Duration.days(props.keepPreUpdateDays),
        },
        { id: 'expire-trash', prefix: `${root}_trash/`, expiration: cdk.Duration.days(TRASH_DAYS) },
      ],
    });
    cdk.Validations.of(this.bucket).acknowledge({
      id: 'AwsSolutions-S1',
      reason: 'Server access logs are not needed for a private backup bucket; CloudTrail covers management events.',
    });
  }
}
