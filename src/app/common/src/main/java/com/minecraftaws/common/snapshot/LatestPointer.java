package com.minecraftaws.common.snapshot;

import java.time.Instant;

/**
 * {@code worlds/<server>/<world-id>/LATEST.json}: the newest snapshot that was uploaded and verified.
 * Restores start from here; it is only written after a successful upload.
 */
public record LatestPointer(String key, String sha256, String minecraftVersion, Instant takenAt) {}
