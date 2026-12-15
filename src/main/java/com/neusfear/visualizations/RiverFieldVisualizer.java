package com.neusfear.visualizations;

import com.neusfear.noise.OpenSimplex2S;
import com.neusfear.noise.Voronoi2D;
import com.neusfear.visualizations.RiverEdgeVisualizer.Biome;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.function.Predicate;
import java.util.stream.IntStream;

// Prototype of rivers generated with altitude, before biomes: a 2D river field carves the terrain down to a sea-level channel
// inside a valley, and the (stand-in) biome cells are drawn over the result. Compares ridged noise (plain, braided, with
// tributaries) against an independent 2D Voronoi edge network. Run main with an output folder (and optionally a seed)
public class RiverFieldVisualizer {

    enum Method {
        RIDGED("A. Ridged noise + gentle warp"),
        BRAIDED("B. A + braided islands"),
        TRIBUTARIES("C. B + one-sided tributaries"),
        VORONOI("D. Independent 2D Voronoi edges");

        final String label;

        Method(String label) {
            this.label = label;
        }
    }

    private static final float BASE_MIN = -40, BASE_RANGE = 100;
    private static final int SEA_LEVEL = 0, RIVER_COLOR = 0x3d8de0, OCEAN_COLOR = 0x1f4e79;
    // Blocks between main rivers' zero lines (roughly), between tributaries', and between network cell sites
    private static final double MAIN_SCALE = 2400, TRIBUTARY_SCALE = 700, NETWORK_SCALE = 900;
    // Blocks: largest braid channel offset, bank width, how far from a main river tributaries reach
    private static final double BRAID = 60, BANK = 8, TRIBUTARY_REACH = 650;

    private final long seed;
    private final Method method;
    private final RiverEdgeVisualizer cells;

    RiverFieldVisualizer(long seed, Method method) {
        this.seed = seed;
        this.method = method;
        cells = new RiverEdgeVisualizer(seed, RiverEdgeVisualizer.Selection.HASH, false, false, false);
    }

    // A column after carving: its height, and the nearest channel's center distance, half width and bank side
    record Column(double height, double distance, double halfWidth, int side, double braid, boolean tributary, double mainDistance) {
        // blocks outside the water's edge, negative in the channel
        double edge() {
            return distance - halfWidth;
        }
    }

    Column column(double x, double z) {
        double altitude = cells.altitude(x, z), terrain = BASE_MIN + altitude * BASE_RANGE;
        // rivers narrow and end toward the highlands
        double lowland = clamp((0.75 - altitude) / 0.22);
        // gentle warp: small offsets for its wavelengths, so it bends rivers without folding space
        double wx = x + 70 * noise(11, x / 900, z / 900) + 15 * noise(12, x / 230, z / 230);
        double wz = z + 70 * noise(13, x / 900, z / 900) + 15 * noise(14, x / 230, z / 230);
        double distance, halfWidth = lowland * (6 + 4 * noise(21, x / 400, z / 400)), braid = 0;
        int side;
        boolean tributary = false;
        double mainDistance = Double.POSITIVE_INFINITY;
        if (method == Method.VORONOI) {
            double vx = wx / NETWORK_SCALE, vz = wz / NETWORK_SCALE;
            int id = Voronoi2D.getId(seed + 61, vx, vz), neighbor = Voronoi2D.getNearestNeighborID(seed + 61, vx, vz);
            // keep 60% of edges, decided per edge so both sides agree
            boolean kept = unit(mix(Math.min(id, neighbor) * 0x9E3779B97F4A7C15L + Math.max(id, neighbor) ^ seed)) < 0.6;
            distance = kept ? Voronoi2D.distanceToNearestNeighbor(seed + 61, vx, vz) * NETWORK_SCALE : Double.POSITIVE_INFINITY;
            side = id;
        } else {
            double n = noise(31, wx / MAIN_SCALE, wz / MAIN_SCALE);
            distance = lineDistance(31, wx, wz, MAIN_SCALE, n);
            side = n < 0 ? 0 : 1;
            // a second channel from a shifted sample: where the shift grows, it splits from the first around an island
            if (method != Method.RIDGED) {
                braid = clamp((noise(41, x / 800, z / 800) - 0.1) * 3);
                if (braid > 0 && distance < 2 * BRAID + 40) {
                    double sx = wx + BRAID * braid * noise(42, x / 500, z / 500), sz = wz + BRAID * braid * noise(43, x / 500, z / 500);
                    double n2 = noise(31, sx / MAIN_SCALE, sz / MAIN_SCALE), d2 = lineDistance(31, sx, sz, MAIN_SCALE, n2);
                    if (d2 < distance) {
                        distance = d2;
                        side = n2 < 0 ? 0 : 1;
                    }
                }
            }
            // a finer ridged field near main rivers, on one side of them only (alternating along the river), so each
            // tributary meets the main river in a Y instead of crossing it, and thins out upstream
            mainDistance = distance;
            if (method == Method.TRIBUTARIES && side == (noise(51, x / 1500, z / 1500) > 0 ? 1 : 0)) {
                double t = noise(52, wx / TRIBUTARY_SCALE, wz / TRIBUTARY_SCALE), td = lineDistance(52, wx, wz, TRIBUTARY_SCALE, t);
                double tw = lowland * 3.5 * clamp(1 - distance / TRIBUTARY_REACH);
                if (td - tw < distance - halfWidth) {
                    distance = td;
                    halfWidth = tw;
                    side = 2 + (t < 0 ? 0 : 1);
                    tributary = true;
                }
            }
        }
        // smooth drop: the valley widens with the height it has to come down, then terrain carves to the profile
        double e = distance - halfWidth, valley = BANK + 10 + Math.max(0, terrain - SEA_LEVEL) * 1.5;
        double profile = e < 0 ? SEA_LEVEL - 1 - 3 * clamp(-e / Math.max(halfWidth, 1)) : lerp(SEA_LEVEL + 1, terrain, smooth(e / valley));
        // narrow streams cut shallower valleys, so a thinning river never leaves a dry trench
        double height = halfWidth > 0 ? Math.min(terrain, lerp(terrain, profile, clamp(lowland * 3) * clamp(halfWidth / 4))) : terrain;
        return new Column(height, distance, halfWidth, side, braid, tributary, mainDistance);
    }

    // Blocks from a point to the noise's zero line: its value over its slope, so the channel keeps an even width where the
    // noise flattens out instead of ballooning
    private double lineDistance(long salt, double x, double z, double scale, double n) {
        double h = 4, gx = (noise(salt, (x + h) / scale, z / scale) - n) / h, gz = (noise(salt, x / scale, (z + h) / scale) - n) / h;
        return Math.abs(n) / Math.max(Math.hypot(gx, gz), 1e-9);
    }

    BufferedImage render(double cx, double cz, double blocksPerPixel, int size, boolean widen) {
        var columns = new Column[size * size];
        var biomes = new Biome[size * size];
        IntStream.range(0, size).parallel().forEach(py -> {
            for (int px = 0; px < size; px++) {
                double x = cx + (px - size / 2.0) * blocksPerPixel, z = cz + (py - size / 2.0) * blocksPerPixel;
                columns[py * size + px] = column(x, z);
                biomes[py * size + px] = cells.biomeAt(x, z);
            }
        });
        int[] pixels = new int[size * size];
        IntStream.range(0, size).parallel().forEach(py -> {
            for (int px = 0; px < size; px++) {
                var c = columns[py * size + px];
                double x = cx + (px - size / 2.0) * blocksPerPixel, z = cz + (py - size / 2.0) * blocksPerPixel;
                // overviews widen channels to a pixel or so, so thin rivers stay visible
                double edge = widen && c.halfWidth > 1 ? c.distance - Math.max(c.halfWidth, 1.2 * blocksPerPixel) : c.edge();
                int rgb;
                if (c.halfWidth > 0 && edge < 0) rgb = RIVER_COLOR;
                else if (c.height <= SEA_LEVEL) rgb = RiverEdgeVisualizer.mix(OCEAN_COLOR, 0x0d2440, clamp(-c.height / 40));
                else {
                    var biome = biomes[py * size + px] == Biome.OCEAN ? Biome.PLAINS : biomes[py * size + px];
                    if (c.halfWidth > 0 && edge < BANK) {
                        // each bank side rolls its type from its own slow noise, so it changes along the river
                        double roll = noise(71 + c.side * 7L, x / 500, z / 500);
                        rgb = RiverEdgeVisualizer.riverBank(biome, (roll + 1) * 2.5 % 1).color;
                    } else rgb = biome.color;
                    rgb = shade(rgb, columns, size, px, py, blocksPerPixel);
                }
                pixels[py * size + px] = rgb;
            }
        });
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, size, size, pixels, 0, size);
        return image;
    }

    // Hillshade from the carved heights, lit from the northwest, so valleys show
    private static int shade(int rgb, Column[] columns, int size, int px, int py, double blocksPerPixel) {
        int l = Math.max(px - 1, 0), r = Math.min(px + 1, size - 1), u = Math.max(py - 1, 0), d = Math.min(py + 1, size - 1);
        double dx = (columns[py * size + r].height - columns[py * size + l].height) / ((r - l) * blocksPerPixel);
        double dz = (columns[d * size + px].height - columns[u * size + px].height) / ((d - u) * blocksPerPixel);
        double light = (dx + dz) / Math.sqrt(2) / Math.sqrt(dx * dx + dz * dz + 1);
        double factor = 1 - 1.1 * light;
        int red = (int) Math.min(255, (rgb >> 16 & 255) * factor), green = (int) Math.min(255, (rgb >> 8 & 255) * factor), blue = (int) Math.min(255, (rgb & 255) * factor);
        return Math.max(red, 0) << 16 | Math.max(green, 0) << 8 | Math.max(blue, 0);
    }

    private double noise(long salt, double x, double z) {
        return OpenSimplex2S.noise2(seed + salt, x, z);
    }

    private static long mix(long z) {
        z = (z ^ z >>> 30) * 0xbf58476d1ce4e5b9L;
        z = (z ^ z >>> 27) * 0x94d049bb133111ebL;
        return z ^ z >>> 31;
    }

    private static double unit(long hash) {
        return (hash >>> 11) * 0x1.0p-53;
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static double smooth(double t) {
        t = clamp(t);
        return t * t * (3 - 2 * t);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    // The first point on a 32-block grid, spiraling out from the origin, whose column passes the test
    private double[] find(Predicate<Column> test) {
        for (int r = 0; r < 300; r++) {
            for (int i = -r; i <= r; i++) {
                for (int j = -r; j <= r; j++) {
                    if (Math.max(Math.abs(i), Math.abs(j)) == r && test.test(column(i * 32, j * 32))) return new double[] {i * 32, j * 32};
                }
            }
        }
        return new double[] {0, 0};
    }

    public static void main(String[] args) throws IOException {
        var out = new File(args.length > 0 ? args[0] : "renders");
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 1234;
        out.mkdirs();

        // warm the JIT so the timings compare methods, not compilation
        for (var method : Method.values()) new RiverFieldVisualizer(seed, method).render(0, 0, 8, 120, true);

        // 1. each method over the same area, channels widened to stay visible
        int panel = 650;
        var overview = new BufferedImage(panel * 2, panel * 2, BufferedImage.TYPE_INT_RGB);
        var g = RiverEdgeVisualizer.graphics(overview);
        for (var method : Method.values()) {
            var visualizer = new RiverFieldVisualizer(seed, method);
            long start = System.nanoTime();
            for (int i = 0; i < 200_000; i++) visualizer.column(i * 7.3, i * 3.1);
            System.out.printf("%s: %.0f ns per river column%n", method, (System.nanoTime() - start) / 200_000.0);
            int i = method.ordinal();
            g.drawImage(visualizer.render(0, 0, 7, panel, true), i % 2 * panel, i / 2 * panel, null);
            RiverEdgeVisualizer.label(g, method.label, i % 2 * panel + 8, i / 2 * panel + 8);
        }
        RiverEdgeVisualizer.label(g, "7 blocks/px, 4550 x 4550 blocks per panel, hillshaded", 8, panel * 2 - 30);
        ImageIO.write(overview, "png", new File(out, "4_river_field_overview.png"));

        // 2. close-ups: one braided stretch without and with islands, a tributary junction, and the Voronoi network
        var braided = new RiverFieldVisualizer(seed, Method.BRAIDED);
        var tributaries = new RiverFieldVisualizer(seed, Method.TRIBUTARIES);
        var network = new RiverFieldVisualizer(seed, Method.VORONOI);
        double[] braid = braided.find(c -> c.edge() < 0 && c.braid > 0.9 && c.halfWidth > 6);
        double[] junction = tributaries.find(c -> c.tributary && c.edge() < 0 && c.mainDistance < 40 && c.halfWidth > 2.5);
        double[] edge = network.find(c -> c.edge() < 0 && c.halfWidth > 6);
        int zoom = 600;
        var closeups = new BufferedImage(zoom * 4, zoom, BufferedImage.TYPE_INT_RGB);
        g = RiverEdgeVisualizer.graphics(closeups);
        g.drawImage(new RiverFieldVisualizer(seed, Method.RIDGED).render(braid[0], braid[1], 1.5, zoom, false), 0, 0, null);
        g.drawImage(braided.render(braid[0], braid[1], 1.5, zoom, false), zoom, 0, null);
        g.drawImage(tributaries.render(junction[0], junction[1], 2.5, zoom, false), zoom * 2, 0, null);
        g.drawImage(network.render(edge[0], edge[1], 2.5, zoom, false), zoom * 3, 0, null);
        RiverEdgeVisualizer.label(g, "A. Ridged (1.5 blocks/px)", 8, 8);
        RiverEdgeVisualizer.label(g, "B. Same spot, braided islands", zoom + 8, 8);
        RiverEdgeVisualizer.label(g, "C. Tributary junction (2.5 blocks/px)", zoom * 2 + 8, 8);
        RiverEdgeVisualizer.label(g, "D. Voronoi network (2.5 blocks/px)", zoom * 3 + 8, 8);
        ImageIO.write(closeups, "png", new File(out, "5_river_field_closeups.png"));
    }
}
