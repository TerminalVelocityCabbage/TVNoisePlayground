package com.neusfear.noise;

// Stateless blue noise; any region is enumerated the same, regardless of bounds.
// forEachPoint: a jittered grid with one point per spacing x spacing cell, jittered only within the cell's middle half, so points
// never sit closer than spacing / 2. Cheap and even, but the grid shows at large spacings
// forEachScatteredPoint: same density and similar minimum distance, with no grid, at a higher cost
public class BlueNoise2D {

    public interface PointConsumer {
        void accept(int x, int y);
    }

    // Calls consumer with the integer position of every point in [minX, maxX) x [minY, maxY)
    public static void forEachPoint(long seed, double spacing, int minX, int minY, int maxX, int maxY, PointConsumer consumer) {
        // a cell's point lies inside the cell, so only cells overlapping the bounds can hold one
        for (int cx = (int) Math.floor(minX / spacing); cx * spacing < maxX; cx++) {
            for (int cy = (int) Math.floor(minY / spacing); cy * spacing < maxY; cy++) {
                int x = pointX(seed, cx, cy, spacing), y = pointY(seed, cx, cy, spacing);
                if (x >= minX && x < maxX && y >= minY && y < maxY) consumer.accept(x, y);
            }
        }
    }

    // Gridless blue noise (Matern hard-core thinning): candidates scattered one per (radius / 2)-wide cell, anywhere in it, each kept
    // only if it outranks every other candidate within radius = spacing / sqrt(pi). That averages one point per spacing x spacing
    // area with no grid pattern, and no two points closer than radius. Costs 49 candidate checks per candidate
    public static void forEachScatteredPoint(long seed, double spacing, int minX, int minY, int maxX, int maxY, PointConsumer consumer) {
        double radius = spacing / Math.sqrt(Math.PI), cell = radius / 2;
        for (int cx = (int) Math.floor(minX / cell); cx * cell < maxX; cx++) {
            for (int cy = (int) Math.floor(minY / cell); cy * cell < maxY; cy++) {
                double x = (cx + rng(hash(seed, cx, cy))) * cell, y = (cy + rng(hash(~seed, cx, cy))) * cell;
                if (x < minX || x >= maxX || y < minY || y >= maxY || !outranksNeighbors(seed, cx, cy, x, y, radius, cell)) continue;
                consumer.accept((int) Math.floor(x), (int) Math.floor(y));
            }
        }
    }

    // Whether candidate (cx, cy) at (x, y) has the highest priority among candidates within radius. Those lie at most 3 cells away:
    // radius is 2 cells, plus up to 1 cell of jitter
    private static boolean outranksNeighbors(long seed, int cx, int cy, double x, double y, double radius, double cell) {
        int priority = hash(seed ^ 0x5DEECE66DL, cx, cy);
        for (int nx = cx - 3; nx <= cx + 3; nx++) {
            for (int ny = cy - 3; ny <= cy + 3; ny++) {
                if (nx == cx && ny == cy) continue;
                double dx = (nx + rng(hash(seed, nx, ny))) * cell - x, dy = (ny + rng(hash(~seed, nx, ny))) * cell - y;
                if (dx * dx + dy * dy < radius * radius && hash(seed ^ 0x5DEECE66DL, nx, ny) > priority) return false;
            }
        }
        return true;
    }

    public static int pointX(long seed, int cellX, int cellY, double spacing) {
        return (int) Math.floor((cellX + 0.25 + 0.5 * rng(hash(seed, cellX, cellY))) * spacing);
    }

    public static int pointY(long seed, int cellX, int cellY, double spacing) {
        return (int) Math.floor((cellY + 0.25 + 0.5 * rng(hash(~seed, cellX, cellY))) * spacing);
    }

    private static int hash(long seed, int x, int y) {
        // murmur-style finalizer so neighboring cells get unrelated jitter
        int h = x * 73856093 ^ y * 19349663 ^ (int) (seed * 0x9E3779B97F4A7C15L >>> 32);
        h ^= h >>> 16;
        h *= 0x85EBCA6B;
        h ^= h >>> 13;
        h *= 0xC2B2AE35;
        return h ^ h >>> 16;
    }

    // In [0, 1)
    private static double rng(int s) {
        return (s & 0x7FFFFFFF) / (double) (1L << 31);
    }
}
