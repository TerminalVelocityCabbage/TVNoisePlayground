package com.neusfear.noise;

// Stateless: everything is a local, so every method is safe to call from several threads and allocates nothing per site
public class Voronoi2D {

    private static int hash2D(long seed, int x, int y) {
        final int PRIME1 = 73856093;
        final int PRIME2 = 19349663;
        // the mixed seed is 0 for seed 0, so unseeded callers keep the original layout
        return (x * PRIME1 ^ y * PRIME2 ^ (int) (seed * 0x9E3779B97F4A7C15L >>> 32)) & 0xFFFFFFFF;
    }

    // Fast random number based on integer input with some moving of bits around
    private static double rng(int s) {
        return (s * 0x6AC690C5 & 0x0FFFFFFF) / (double) 0x0FFFFFFF;
    }

    // Distance from a point to the site of grid cell (nx, ny)
    private static double siteDistance(long seed, double x, double y, int nx, int ny) {
        int site = hash2D(seed, nx, ny);
        double dx = x - (nx + rng(site)), dy = y - (ny + rng(site ^ 0x68bc21d4));
        return Math.sqrt(dx * dx + dy * dy);
    }

    public static int getId(long seed, double x, double y) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y);

        double minDist = Double.MAX_VALUE;
        int nearestId = 0;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                double d = siteDistance(seed, x, y, cx + dx, cy + dy);
                if (d < minDist) {
                    minDist = d;
                    nearestId = hash2D(seed, cx + dx, cy + dy);
                }
            }
        }

        return nearestId;
    }

    // No cache: the nearest neighbour depends on where in the cell the point is, so a per-cell cache returned wrong ids,
    // and its String keys grew without bound
    public static int getNearestNeighborID(long seed, double x, double y) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y);

        double minDist = Double.MAX_VALUE;
        int nearestId = -1;

        // First, get the current Voronoi cell's feature ID
        int currentId = getId(seed, x, y);

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                int candidateId = hash2D(seed, cx + dx, cy + dy);
                if (candidateId == currentId) continue; // Exclude self

                double d = siteDistance(seed, x, y, cx + dx, cy + dy);
                if (d < minDist) {
                    minDist = d;
                    nearestId = candidateId;
                }
            }
        }

        return nearestId;
    }

    public static double distanceToNearestNeighbor(long seed, double x, double y) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y);

        double nearest = Double.MAX_VALUE;
        double secondNearest = Double.MAX_VALUE;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                double d = siteDistance(seed, x, y, cx + dx, cy + dy);

                if (d < nearest) {
                    secondNearest = nearest;
                    nearest = d;
                } else if (d < secondNearest) {
                    secondNearest = d;
                }
            }
        }

        // Distance to edge is half the difference between the two closest site distances
        return 0.5 * (secondNearest - nearest);
    }

}
