/**
 * Server size presets. All are ARM/Graviton on-demand instances (decisions 4 and 11).
 *
 * Container memory leaves headroom for the ECS agent and OS on the instance;
 * the JVM heap leaves ~25% of container memory for non-heap JVM usage.
 */
export type ServerSize = 'small' | 'medium' | 'large';

export interface SizePreset {
  /** EC2 instance type, e.g. `m8g.large`. Must be ARM64 (Graviton). */
  readonly instanceType: string;
  /** Hard memory limit for the `minecraft` container, in MiB. */
  readonly containerMemoryMiB: number;
  /** JVM heap passed to the itzg image as `MEMORY` (e.g. `4G`). */
  readonly heap: string;
  /** Memory reserved for the backup sidecar, in MiB. */
  readonly sidecarMemoryMiB: number;
}

export const SIZE_PRESETS: Readonly<Record<ServerSize, SizePreset>> = {
  small: { instanceType: 'm8g.medium', containerMemoryMiB: 3_072, heap: '2G', sidecarMemoryMiB: 256 },
  medium: { instanceType: 'm8g.large', containerMemoryMiB: 6_656, heap: '4G', sidecarMemoryMiB: 384 },
  large: { instanceType: 'm8g.xlarge', containerMemoryMiB: 14_336, heap: '10G', sidecarMemoryMiB: 512 },
};

export const DEFAULT_SIZE: ServerSize = 'medium';

/** Graviton instance families we accept for an `instanceType` override. */
const ARM_FAMILY = /^(a1|[a-z]+\d+g[a-z]*)\.[a-z0-9]+$/;

export function isArmInstanceType(instanceType: string): boolean {
  return ARM_FAMILY.test(instanceType);
}

export interface SizeOverrides {
  readonly instanceType?: string;
  readonly containerMemoryMiB?: number;
  readonly heap?: string;
}

/** Resolve a preset plus optional overrides into a concrete size. Throws on invalid overrides. */
export function resolveSize(size: ServerSize = DEFAULT_SIZE, overrides: SizeOverrides = {}): SizePreset {
  const base = SIZE_PRESETS[size];
  if (!base) {
    throw new Error(`Unknown size '${size}'. Use one of: ${Object.keys(SIZE_PRESETS).join(', ')}`);
  }
  const resolved: SizePreset = {
    instanceType: overrides.instanceType ?? base.instanceType,
    containerMemoryMiB: overrides.containerMemoryMiB ?? base.containerMemoryMiB,
    heap: overrides.heap ?? base.heap,
    sidecarMemoryMiB: base.sidecarMemoryMiB,
  };
  if (!isArmInstanceType(resolved.instanceType)) {
    throw new Error(`instanceType '${resolved.instanceType}' is not an ARM (Graviton) type; the images are built for arm64.`);
  }
  if (!/^\d+[MG]$/.test(resolved.heap)) {
    throw new Error(`heap '${resolved.heap}' must look like '4G' or '3072M'.`);
  }
  if (heapMiB(resolved.heap) > resolved.containerMemoryMiB * 0.85) {
    throw new Error(`heap ${resolved.heap} leaves too little non-heap headroom in ${resolved.containerMemoryMiB} MiB.`);
  }
  return resolved;
}

export function heapMiB(heap: string): number {
  const n = Number.parseInt(heap, 10);
  return heap.endsWith('G') ? n * 1024 : n;
}
