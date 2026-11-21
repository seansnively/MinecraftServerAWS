import { execFileSync } from 'node:child_process';
import * as fs from 'node:fs';
import * as path from 'node:path';
import * as cdk from 'aws-cdk-lib/core';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import { JAVA_APP_DIR } from './images';

/** Shaded jar produced by `:lambdas:shadowJar`. */
const LAMBDA_JAR = path.join('lambdas', 'build', 'libs', 'lambdas-all.jar');
/** Homebrew location of the JDK this project uses (see README); used if JAVA_HOME isn't set. */
const HOMEBREW_JDK25 = '/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home';

/**
 * Lambda code for every Java function (one shaded jar, many handlers).
 *
 * Bundling builds the jar with the Gradle wrapper. It builds **locally** when a JDK 25 is available
 * (fast, uses the Gradle cache), otherwise **inside Docker** (amazoncorretto:25). The jar lands in
 * `lib/` of the asset, the layout the Java runtime loads.
 */
export function javaLambdaCode(): lambda.Code {
  return lambda.Code.fromAsset(JAVA_APP_DIR, {
    exclude: ['**/build', '**/.gradle', '.idea', '**/*.iml'],
    bundling: {
      image: cdk.DockerImage.fromRegistry('amazoncorretto:25-al2023'),
      user: 'root',
      command: ['bash', '-c', [
        'dnf install -y -q findutils tar gzip',
        'cp -r /asset-input /tmp/src && cd /tmp/src',
        './gradlew --no-daemon -q :lambdas:shadowJar -x test',
        `mkdir -p /asset-output/lib && cp ${LAMBDA_JAR} /asset-output/lib/`,
      ].join(' && ')],
      local: {
        tryBundle(outputDir: string): boolean {
          const javaHome = process.env.JAVA_HOME ?? (fs.existsSync(HOMEBREW_JDK25) ? HOMEBREW_JDK25 : undefined);
          if (!javaHome) {
            return false;
          }
          try {
            execFileSync('./gradlew', ['--console=plain', '-q', ':lambdas:shadowJar', '-x', 'test'], {
              cwd: JAVA_APP_DIR,
              env: { ...process.env, JAVA_HOME: javaHome },
              stdio: ['ignore', 'ignore', 'inherit'],
            });
          } catch {
            return false; // fall back to Docker bundling
          }
          fs.mkdirSync(path.join(outputDir, 'lib'), { recursive: true });
          fs.copyFileSync(path.join(JAVA_APP_DIR, LAMBDA_JAR), path.join(outputDir, 'lib', 'lambdas-all.jar'));
          return true;
        },
      },
    },
  });
}
