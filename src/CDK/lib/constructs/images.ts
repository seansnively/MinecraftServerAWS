import * as path from 'node:path';
import * as ecrAssets from 'aws-cdk-lib/aws-ecr-assets';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import { Construct } from 'constructs';

/** Repo root of the Java Gradle build (`src/app`), relative to this file. */
export const JAVA_APP_DIR = path.join(__dirname, '..', '..', '..', 'app');
const MINECRAFT_IMAGE_DIR = path.join(__dirname, '..', '..', 'assets', 'minecraft-image');

export interface ImagesProps {
  /** Pinned itzg/minecraft-server tag to mirror. */
  readonly itzgTag: string;
}

/**
 * Both container images, built by `cdk deploy` (Docker/Colima) for linux/arm64 and pushed to the
 * CDK bootstrap ECR repository:
 *
 * - `minecraft`: a pass-through mirror of the pinned itzg image (decision D: never pull from Docker Hub at start).
 * - `sidecar`: the Java 25 app (restore | backup | update), compiled inside Docker by its multi-stage Dockerfile.
 */
export class Images extends Construct {
  public readonly minecraft: ecs.ContainerImage;
  public readonly sidecar: ecs.ContainerImage;
  public readonly minecraftAsset: ecrAssets.DockerImageAsset;
  public readonly sidecarAsset: ecrAssets.DockerImageAsset;

  constructor(scope: Construct, id: string, props: ImagesProps) {
    super(scope, id);
    if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/.test(props.itzgTag) || props.itzgTag === 'latest') {
      throw new Error(`itzg image tag '${props.itzgTag}' must be a pinned tag (e.g. 2026.11.0-java25), not 'latest'.`);
    }

    this.minecraftAsset = new ecrAssets.DockerImageAsset(this, 'Minecraft', {
      directory: MINECRAFT_IMAGE_DIR,
      platform: ecrAssets.Platform.LINUX_ARM64,
      buildArgs: { ITZG_TAG: props.itzgTag },
    });
    this.sidecarAsset = new ecrAssets.DockerImageAsset(this, 'Sidecar', {
      directory: JAVA_APP_DIR,
      file: 'sidecar/Dockerfile',
      platform: ecrAssets.Platform.LINUX_ARM64,
      exclude: ['**/build', '**/.gradle', '.idea', '**/*.iml'],
    });

    this.minecraft = ecs.ContainerImage.fromDockerImageAsset(this.minecraftAsset);
    this.sidecar = ecs.ContainerImage.fromDockerImageAsset(this.sidecarAsset);
  }
}
