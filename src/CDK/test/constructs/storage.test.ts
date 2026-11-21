import { Match } from 'aws-cdk-lib/assertions';
import { synthServer } from '../helpers';

describe('Storage', () => {
  const { template } = synthServer();

  test('backup bucket is private, encrypted, versioned and retained', () => {
    template.hasResource('AWS::S3::Bucket', {
      Properties: {
        BucketEncryption: { ServerSideEncryptionConfiguration: [{ ServerSideEncryptionByDefault: { SSEAlgorithm: 'AES256' } }] },
        PublicAccessBlockConfiguration: {
          BlockPublicAcls: true, BlockPublicPolicy: true, IgnorePublicAcls: true, RestrictPublicBuckets: true,
        },
        VersioningConfiguration: { Status: 'Enabled' },
      },
      DeletionPolicy: 'Retain',
    });
  });

  test('bucket policy denies non-TLS access', () => {
    template.hasResourceProperties('AWS::S3::BucketPolicy', {
      PolicyDocument: {
        Statement: Match.arrayWith([
          Match.objectLike({ Effect: 'Deny', Condition: { Bool: { 'aws:SecureTransport': 'false' } } }),
        ]),
      },
    });
  });

  test('shutdown and pre-update snapshots expire after 60 days by default; auto/ is left to code', () => {
    const bucket = Object.values(template.findResources('AWS::S3::Bucket'))[0];
    const rules = bucket.Properties.LifecycleConfiguration.Rules as Array<Record<string, unknown>>;

    expect(rules).toEqual(expect.arrayContaining([
      expect.objectContaining({ Id: 'expire-shutdown', Prefix: 'worlds/friends/shutdown/', ExpirationInDays: 60, Status: 'Enabled' }),
      expect.objectContaining({ Id: 'expire-pre-update', Prefix: 'worlds/friends/pre-update/', ExpirationInDays: 60, Status: 'Enabled' }),
      expect.objectContaining({
        Id: 'expire-noncurrent-versions',
        NoncurrentVersionExpiration: { NoncurrentDays: 7 },
        AbortIncompleteMultipartUpload: { DaysAfterInitiation: 1 },
      }),
    ]));
    expect(JSON.stringify(rules)).not.toContain('/auto/');
    expect(JSON.stringify(rules)).not.toContain('/manual/');
  });

  test('retention days are configurable', () => {
    const custom = synthServer({ backups: { keepShutdownDays: 90, keepPreUpdateDays: 30 } }).template;
    const rules = Object.values(custom.findResources('AWS::S3::Bucket'))[0].Properties.LifecycleConfiguration.Rules;

    expect(rules).toEqual(expect.arrayContaining([
      expect.objectContaining({ Id: 'expire-shutdown', ExpirationInDays: 90 }),
      expect.objectContaining({ Id: 'expire-pre-update', ExpirationInDays: 30 }),
    ]));
  });
});
