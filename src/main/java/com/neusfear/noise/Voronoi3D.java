package com.neusfear.noise;

// Stateless: everything is a local, so every method is safe to call from several threads and allocates nothing per site
public class Voronoi3D {

    private static int hash3D(long seed, int x, int y, int z) {
        final int PRIME1 = 73856093;
        final int PRIME2 = 19349663;
        final int PRIME3 = 83492791;
        // the mixed seed is 0 for seed 0, so unseeded callers keep the original layout
        return (x * PRIME1 ^ y * PRIME2 ^ z * PRIME3 ^ (int) (seed * 0x9E3779B97F4A7C15L >>> 32)) & 0xFFFFFFFF;
    }

    //Fast random number based on integer input with some moving of bits around
    private static double rng(int s) {
        return (s * 0x6AC690C5 & 0x0FFFFFFF) / (double) 0x0FFFFFFF;
    }

    // Distance from a point to the site of grid cell (nx, ny, nz)
    private static double siteDistance(long seed, double x, double y, double z, int nx, int ny, int nz) {
        int site = hash3D(seed, nx, ny, nz);
        double dx = x - (nx + rng(site)), dy = y - (ny + rng(site ^ 0x68bc21d4)), dz = z - (nz + rng(site ^ 0xd4e12c77));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public static int getId(long seed, double x, double y, double z) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);

        double minDist = Double.MAX_VALUE;
        int nearestId = 0;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    double d = siteDistance(seed, x, y, z, cx + dx, cy + dy, cz + dz);
                    if (d < minDist) {
                        minDist = d;
                        nearestId = hash3D(seed, cx + dx, cy + dy, cz + dz);
                    }
                }
            }
        }

        return nearestId;
    }

    // No cache: the nearest neighbour depends on where in the cell the point is, so a per-cell cache returned wrong ids,
    // and its String keys grew without bound
    public static int getNearestNeighborID(long seed, double x, double y, double z) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);

        double minDist = Double.MAX_VALUE;
        int nearestId = -1;

        // First, get the current Voronoi cell's feature ID
        int currentId = getId(seed, x, y, z);

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int candidateId = hash3D(seed, cx + dx, cy + dy, cz + dz);
                    if (candidateId == currentId) continue; // Exclude self

                    double d = siteDistance(seed, x, y, z, cx + dx, cy + dy, cz + dz);
                    if (d < minDist) {
                        minDist = d;
                        nearestId = candidateId;
                    }
                }
            }
        }

        return nearestId;
    }

    // The 27 sites in the grid cells around a point, flattened as {x0, y0, z0, x1, y1, z1, ...}; the nearest site is always among them
    public static double[] sitesAround(long seed, double x, double y, double z) {
        return sitesAround(seed, x, y, z, new double[27 * 3]);
    }

    // As above, written into sites (at least 81 long) and returned, so hot callers can reuse one buffer
    public static double[] sitesAround(long seed, double x, double y, double z, double[] sites) {
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        int i = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int site = hash3D(seed, bx + dx, by + dy, bz + dz);
                    sites[i++] = bx + dx + rng(site);
                    sites[i++] = by + dy + rng(site ^ 0x68bc21d4);
                    sites[i++] = bz + dz + rng(site ^ 0xd4e12c77);
                }
            }
        }
        return sites;
    }

    public static double distanceToNearestNeighbor(long seed, double x, double y, double z) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);

        double nearest = Double.MAX_VALUE;
        double secondNearest = Double.MAX_VALUE;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    double d = siteDistance(seed, x, y, z, cx + dx, cy + dy, cz + dz);

                    if (d < nearest) {
                        secondNearest = nearest;
                        nearest = d;
                    } else if (d < secondNearest) {
                        secondNearest = d;
                    }
                }
            }
        }

        // Distance to edge is half the difference between the two closest site distances
        return 0.5 * (secondNearest - nearest);
    }

}
