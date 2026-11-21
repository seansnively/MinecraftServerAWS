import { heapMiB, isArmInstanceType, resolveSize, SIZE_PRESETS } from '../../lib/config/sizes';

describe('size presets', () => {
  test('default is medium = m8g.large with a 4G heap', () => {
    expect(resolveSize()).toEqual(SIZE_PRESETS.medium);
    expect(resolveSize().instanceType).toBe('m8g.large');
    expect(resolveSize().heap).toBe('4G');
  });

  test.each(Object.entries(SIZE_PRESETS))('%s preset is ARM and leaves non-heap headroom', (_name, preset) => {
    expect(isArmInstanceType(preset.instanceType)).toBe(true);
    expect(heapMiB(preset.heap)).toBeLessThanOrEqual(preset.containerMemoryMiB * 0.85);
  });

  test('instanceType override is applied', () => {
    expect(resolveSize('medium', { instanceType: 'm7g.large' }).instanceType).toBe('m7g.large');
  });

  test.each(['m7i.large', 't3.large', 'c7a.large'])('rejects x86 override %s', (type) => {
    expect(() => resolveSize('medium', { instanceType: type })).toThrow(/not an ARM/);
  });

  test.each(['m8g.large', 'c7gn.xlarge', 'r8g.2xlarge', 't4g.medium', 'a1.large'])('recognises ARM type %s', (type) => {
    expect(isArmInstanceType(type)).toBe(true);
  });

  test('rejects a heap that does not fit the container', () => {
    expect(() => resolveSize('small', { heap: '3G' })).toThrow(/headroom/);
  });

  test('rejects a malformed heap', () => {
    expect(() => resolveSize('small', { heap: '2GB' })).toThrow(/must look like/);
  });

  test('heapMiB converts G and M', () => {
    expect(heapMiB('4G')).toBe(4096);
    expect(heapMiB('3072M')).toBe(3072);
  });
});
