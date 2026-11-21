import * as cdk from 'aws-cdk-lib/core';
import * as sns from 'aws-cdk-lib/aws-sns';
import * as subs from 'aws-cdk-lib/aws-sns-subscriptions';
import { Construct } from 'constructs';

export interface AlertsProps {
  readonly serverName: string;
  /** Email that receives alerts (the address must confirm the subscription once). */
  readonly email?: string;
}

/**
 * One SNS topic for everything the operator should hear about: invalid schedule edits, update results,
 * backup/health alarms, budget alerts.
 */
export class Alerts extends Construct {
  public readonly topic: sns.Topic;

  constructor(scope: Construct, id: string, props: AlertsProps) {
    super(scope, id);
    this.topic = new sns.Topic(this, 'Topic', {
      topicName: `minecraft-${props.serverName}-alerts`,
      displayName: `Minecraft ${props.serverName}`,
      enforceSSL: true,
    });
    if (props.email) {
      this.topic.addSubscription(new subs.EmailSubscription(props.email));
    }
    cdk.Validations.of(this.topic).acknowledge({
      id: 'AwsSolutions-SNS2',
      reason: 'Alerts contain no sensitive data; SSE would need a customer-managed KMS key (~$1/mo) for CloudWatch alarms to publish.',
    });
  }
}
