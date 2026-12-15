package com.neusfear.visualizations;

import com.neusfear.noise.OpenSimplex2S;
import com.neusfear.noise.Voronoi3D;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

// Prototype of rivers on selected biome cell edges, plus edge biomes, center biomes, ocean cells and one bank registry shared
// by coasts and river banks. Cells mirror OverworldGenerator (swirled 3D Voronoi sampled at base height); biome picks are
// rough stand-ins. Run main with an output folder (and optionally a seed) to write the comparison PNGs
public class RiverEdgeVisualizer {

    // How river edges are picked from all cell edges
    enum Selection {
        HASH("A. Hash only: 30% of edges"),
        THRESHOLD("B. Large noise > t at edge midpoint"),
        BAND("C. |Large noise| < t at edge midpoint"),
        LOWLAND_BAND("D. C narrowed by altitude + dead-end ponds"),
        ALIGNED("E. Edges running along the large noise's zero line"),
        ALIGNED_LOWLAND("F. E narrowed by altitude + dead-end ponds");

        final String label;

        Selection(String label) {
            this.label = label;
        }
    }

    enum Biome {
        OCEAN(0x1f4e79), PLAINS(0x8db360), FOREST(0x3f7a3a), DESERT(0xdcca8c), MOUNTAINS(0x8c8c8c), SNOWY(0xe6edf0),
        // edge biomes
        SCRUBLAND(0xb8a450), FOOTHILLS(0x6f8a68),
        // center biomes
        ISLAND(0xcbb877), OASIS(0x2fa37f), GLADE(0xb6e08a), CRATER_LAKE(0x7b6650);

        final int color;

        Biome(int color) {
            this.color = color;
        }
    }

    // One registry for every water-facing edge, coast or river
    enum Bank {
        BEACH(0xf2e3a6), GRASSY(0x5fd43a), ROCKY(0x5e5a55), CLIFF(0x3b2a20), ICE_CARVED(0x9fdcf0);

        final int color;

        Bank(int color) {
            this.color = color;
        }
    }

    private record Weighted(Bank bank, double weight) {}

    private static final int RIVER_COLOR = 0x3d8de0;

    // Cell layout copied from OverworldGenerator
    private static final double SCALE = 1 / 400.0;
    private static final float SWIRL_AMOUNT_1 = 45f, NOISE_SCALE_1 = .02f, SWIRL_AMOUNT_2 = 20f, NOISE_SCALE_2 = .07f;
    private static final float MEANDER_AMOUNT = 40f, MEANDER_SCALE = .006f;
    private static final float BASE_MIN = -40, BASE_RANGE = 100;

    // Blocks: river bank width, the largest offset of the second (braid) channel, dead-end pond radius
    private static final double BANK_WIDTH = 9, BRAID = 70, POND = 26;

    private static final long RIVER_SALT = 0x51ab3L, BANK_SALT = 0x8a17L, EDGE_SALT = 0x2e9dL, CENTER_SALT = 0x77c1L;

    private final long seed;
    private final Selection selection;
    // improvedSwirl: x and z get their own swirl, and the fine octave fades out near rivers
    private final boolean islands, ponds, improvedSwirl;
    private final Map<Cell, Biome> cellBiomes = new ConcurrentHashMap<>();

    private record Cell(int x, int y, int z) {}

    RiverEdgeVisualizer(long seed, Selection selection, boolean islands, boolean ponds, boolean improvedSwirl) {
        this.seed = seed;
        this.selection = selection;
        this.islands = islands;
        this.ponds = ponds;
        this.improvedSwirl = improvedSwirl;
    }

    // The three nearest cells around a point in swirled Voronoi space, and the nearest cell of another biome
    private final class Lookup {
        final Cell[] cells = new Cell[3];
        final double[][] sites = new double[3][];
        final double[] distances = new double[3];
        final Biome[] biomes = new Biome[3];
        Cell other;
        Biome otherBiome;
        double otherDistance = Double.POSITIVE_INFINITY;
        double riverDistance = Double.POSITIVE_INFINITY;
        long riverEdge;

        Lookup(double vx, double vy, double vz) {
            double[] s = Voronoi3D.sitesAround(seed, vx, vy, vz);
            int bx = (int) Math.floor(vx) - 1, by = (int) Math.floor(vy) - 1, bz = (int) Math.floor(vz) - 1;
            double[] d = new double[27];
            int[] order = new int[27];
            for (int i = 0; i < 27; i++) {
                double dx = vx - s[i * 3], dy = vy - s[i * 3 + 1], dz = vz - s[i * 3 + 2];
                d[i] = Math.sqrt(dx * dx + dy * dy + dz * dz);
                // insertion sort by distance
                int j = i;
                while (j > 0 && d[order[j - 1]] > d[i]) order[j] = order[--j];
                order[j] = i;
            }
            for (int k = 0; k < 27; k++) {
                int i = order[k];
                var cell = new Cell(bx + i / 9, by + i / 3 % 3, bz + i % 3);
                double[] site = {s[i * 3], s[i * 3 + 1], s[i * 3 + 2]};
                var biome = biome(cell, site);
                if (k < 3) {
                    cells[k] = cell;
                    sites[k] = site;
                    distances[k] = d[i];
                    biomes[k] = biome;
                }
                if (other == null && biome != biomes[0]) {
                    other = cell;
                    otherBiome = biome;
                    otherDistance = horizontal(d[order[0]], sites[0], d[i], site);
                }
                if (k >= 2 && other != null) break;
            }
        }

        // Blocks to the border between the nearest cell and its k-th nearest neighbor
        double edge(int k) {
            return horizontal(distances[0], sites[0], distances[k], sites[k]);
        }

        // The nearest river among the borders with the next two cells
        Lookup river() {
            for (int k = 1; k < 3; k++) {
                if (edge(k) < riverDistance && river(0, k)) {
                    riverDistance = edge(k);
                    riverEdge = edgeHash(cells[0], cells[k]);
                }
            }
            return this;
        }

        // How far inside its cell the point sits: 1 at the site, 0 at the border
        double interior() {
            double e = (distances[1] - distances[0]) / 2;
            return e / (e + distances[0]);
        }

        boolean river(int i, int j) {
            return selected(cells[i], sites[i], biomes[i], cells[j], sites[j], biomes[j]);
        }
    }

    // Everything a point's color depends on
    private record Sample(Lookup cells, double altitude, double riverDistance, double halfWidth, long riverEdge, double braid) {}

    Sample sample(double x, double z) {
        double altitude = altitude(x, z), base = BASE_MIN + altitude * BASE_RANGE;
        double[] coarse = warp(x, base, z, SWIRL_AMOUNT_1, NOISE_SCALE_1), fine = warp(x, base, z, SWIRL_AMOUNT_2, NOISE_SCALE_2);
        // a gentle, long-wavelength octave that never folds space, for wide meanders once the others calm down near rivers
        double[] meander = improvedSwirl ? warp(x, base, z, MEANDER_AMOUNT, MEANDER_SCALE) : new double[3];
        var a = lookup(x, base, z, coarse, fine, meander, 1, 0, 0).river();
        // near a river the fine octave fades out and the coarse one weakens, so their folds can't tear the channel into pieces
        double calm = 1;
        if (improvedSwirl && a.riverDistance < 120) {
            calm = smooth((lookup(x, base, z, coarse, fine, meander, 0, 0, 0).river().riverDistance - 20) / 60);
            a = lookup(x, base, z, coarse, fine, meander, calm, 0, 0).river();
        }
        double halfWidth = 7 + 4 * noise(51, x / 350, z / 350);
        double riverDistance = a.riverDistance;
        long riverEdge = a.riverEdge;
        // a second channel through a shifted lookup: where the shift grows, it splits from the first around an island
        double braid = islands ? clamp((noise(31, x / 700, z / 700) - 0.05) * 3) : 0;
        if (braid > 0 && riverDistance < 2 * BRAID + 30) {
            double ox = BRAID * braid * noise(41, x / 400, z / 400), oz = BRAID * braid * noise(43, x / 400, z / 400);
            var b = lookup(x, base, z, coarse, fine, meander, calm, ox, oz).river();
            if (b.riverDistance < riverDistance) {
                riverDistance = b.riverDistance;
                riverEdge = b.riverEdge;
            }
        }
        // a river that reaches a junction no other river leaves ends in a pond there, unless the junction touches an ocean
        if (ponds && a.biomes[0] != Biome.OCEAN && a.biomes[1] != Biome.OCEAN && a.biomes[2] != Biome.OCEAN) {
            boolean r01 = a.river(0, 1), r02 = a.river(0, 2), r12 = a.river(1, 2);
            int count = (r01 ? 1 : 0) + (r02 ? 1 : 0) + (r12 ? 1 : 0);
            double pond = a.edge(2) - POND + halfWidth;
            if (count == 1 && pond < riverDistance) {
                riverDistance = pond;
                riverEdge = r01 ? edgeHash(a.cells[0], a.cells[1]) : r02 ? edgeHash(a.cells[0], a.cells[2]) : edgeHash(a.cells[1], a.cells[2]);
            }
        }
        return new Sample(a, altitude, riverDistance, halfWidth, riverEdge, braid);
    }

    int color(Sample s, double x, double z) {
        var a = s.cells;
        var biome = a.biomes[0];
        long cellHash = hash(a.cells[0]);
        // center biomes sit where the point is far enough inside a cell that claimed one, so the host surrounds them
        var center = centerBiome(biome);
        double threshold = 0.6 + 0.08 * noise(61, x / 80, z / 80);
        boolean inCenter = center != null && unit(cellHash ^ CENTER_SALT) < (biome == Biome.OCEAN ? 0.3 : 0.6) && a.interior() > threshold;
        if (biome == Biome.OCEAN) {
            if (inCenter) return shade(a.interior() > threshold + 0.04 ? Biome.ISLAND.color : Bank.BEACH.color, s.altitude);
            return mix(Biome.OCEAN.color, 0x0d2440, a.interior());
        }
        if (s.riverDistance < s.halfWidth) return RIVER_COLOR;
        if (s.riverDistance < s.halfWidth + BANK_WIDTH)
            return riverBank(biome, unit(s.riverEdge ^ cellHash ^ BANK_SALT)).color;
        if (a.otherBiome == Biome.OCEAN && a.otherDistance < 12 + 5 * noise(71, x / 60, z / 60))
            return coastBank(biome, unit(edgeHash(a.cells[0], a.other) ^ cellHash ^ BANK_SALT)).color;
        if (inCenter) {
            // oases and crater lakes hold water at their middle
            boolean wet = (center == Biome.OASIS || center == Biome.CRATER_LAKE) && a.interior() > threshold + 0.12;
            return wet ? RIVER_COLOR : shade(center.color, s.altitude);
        }
        // edge biomes lie along borders between the two biomes their rule names, on both sides
        var edge = a.other == null ? null : edgeBiome(biome, a.otherBiome);
        if (edge != null && unit(edgeHash(a.cells[0], a.other) ^ EDGE_SALT) < 0.75 && a.otherDistance < 45 + 20 * noise(81, x / 120, z / 120))
            return shade(edge.color, s.altitude);
        return shade(biome.color, s.altitude);
    }

    // Whether the edge between two cells carries a river; decided per edge from its two cells, so every point agrees
    private boolean selected(Cell a, double[] sa, Biome ba, Cell b, double[] sb, Biome bb) {
        if (ba == Biome.OCEAN || bb == Biome.OCEAN) return false;
        // a border between cells stacked in y lies nearly flat, so the surface crosses it along terrain contours: blobby, no river
        double dx = sb[0] - sa[0], dy = sb[1] - sa[1], dz = sb[2] - sa[2];
        if (Math.hypot(dx, dz) < 0.9 * Math.sqrt(dx * dx + dy * dy + dz * dz)) return false;
        double mx = (sa[0] + sb[0]) / 2 / SCALE, mz = (sa[2] + sb[2]) / 2 / SCALE;
        return switch (selection) {
            case HASH -> unit(edgeHash(a, b) ^ RIVER_SALT) < 0.3;
            case THRESHOLD -> large(mx, mz) > 0.3;
            case BAND -> Math.abs(large(mx, mz)) < 0.14;
            case LOWLAND_BAND -> Math.abs(large(mx, mz)) < 0.2 * lowland(mx, mz);
            case ALIGNED -> aligned(mx, mz, sa, sb, 1);
            case ALIGNED_LOWLAND -> aligned(mx, mz, sa, sb, lowland(mx, mz));
        };
    }

    // 1 in lowlands, falling to 0 toward the highlands
    private double lowland(double x, double z) {
        return clamp((0.78 - altitude(x, z)) / 0.25);
    }

    // Edges whose midpoint lies near the large noise's zero line and that run roughly along it
    private boolean aligned(double mx, double mz, double[] sa, double[] sb, double strength) {
        double gx = (large(mx + 25, mz) - large(mx - 25, mz)) / 50, gz = (large(mx, mz + 25) - large(mx, mz - 25)) / 50;
        double g = Math.hypot(gx, gz), distance = Math.abs(large(mx, mz)) / g;
        // the step between the two sites is perpendicular to their edge, so it follows the gradient when the edge follows the line
        double dx = sb[0] - sa[0], dz = sb[2] - sa[2];
        return distance < 220 * strength && Math.abs(dx * gx + dz * gz) / (Math.hypot(dx, dz) * g) > 0.5;
    }

    private double large(double x, double z) {
        return noise(101, x / 2000, z / 2000) + 0.3 * noise(102, x / 700, z / 700);
    }

    // Banks for a biome's side of a river: mostly smooth, sometimes a cliff or carved
    static Bank riverBank(Biome biome, double roll) {
        return switch (biome) {
            case DESERT -> pick(roll, new Weighted(Bank.BEACH, 80), new Weighted(Bank.CLIFF, 20));
            case MOUNTAINS -> pick(roll, new Weighted(Bank.ROCKY, 50), new Weighted(Bank.CLIFF, 50));
            case SNOWY -> pick(roll, new Weighted(Bank.ICE_CARVED, 60), new Weighted(Bank.ROCKY, 30), new Weighted(Bank.GRASSY, 10));
            case FOREST -> pick(roll, new Weighted(Bank.GRASSY, 85), new Weighted(Bank.ROCKY, 10), new Weighted(Bank.CLIFF, 5));
            default -> pick(roll, new Weighted(Bank.GRASSY, 80), new Weighted(Bank.ROCKY, 10), new Weighted(Bank.CLIFF, 10));
        };
    }

    // Banks for a biome's side of an ocean border, from the same registry
    static Bank coastBank(Biome biome, double roll) {
        return switch (biome) {
            case DESERT -> pick(roll, new Weighted(Bank.BEACH, 90), new Weighted(Bank.CLIFF, 10));
            case MOUNTAINS -> pick(roll, new Weighted(Bank.ROCKY, 40), new Weighted(Bank.CLIFF, 60));
            case SNOWY -> pick(roll, new Weighted(Bank.ICE_CARVED, 50), new Weighted(Bank.ROCKY, 50));
            case FOREST -> pick(roll, new Weighted(Bank.BEACH, 50), new Weighted(Bank.GRASSY, 30), new Weighted(Bank.ROCKY, 20));
            default -> pick(roll, new Weighted(Bank.BEACH, 75), new Weighted(Bank.ROCKY, 15), new Weighted(Bank.CLIFF, 10));
        };
    }

    static Biome edgeBiome(Biome a, Biome b) {
        if (pair(a, b, Biome.DESERT, Biome.FOREST) || pair(a, b, Biome.DESERT, Biome.PLAINS)) return Biome.SCRUBLAND;
        if (pair(a, b, Biome.MOUNTAINS, Biome.PLAINS) || pair(a, b, Biome.MOUNTAINS, Biome.FOREST)) return Biome.FOOTHILLS;
        return null;
    }

    static Biome centerBiome(Biome host) {
        return switch (host) {
            case OCEAN -> Biome.ISLAND;
            case DESERT -> Biome.OASIS;
            case FOREST -> Biome.GLADE;
            case MOUNTAINS -> Biome.CRATER_LAKE;
            default -> null;
        };
    }

    private static boolean pair(Biome a, Biome b, Biome p, Biome q) {
        return a == p && b == q || a == q && b == p;
    }

    private static Bank pick(double roll, Weighted... options) {
        double total = 0;
        for (var option : options) total += option.weight;
        roll *= total;
        for (var option : options) if ((roll -= option.weight) < 0) return option.bank;
        return options[options.length - 1].bank;
    }

    // Stand-in biome picks, scored at the site's column like OverworldGenerator: low sites are oceans
    private Biome biome(Cell cell, double[] site) {
        var cached = cellBiomes.get(cell);
        if (cached != null) return cached;
        double x = site[0] / SCALE, z = site[2] / SCALE, altitude = altitude(x, z);
        Biome biome;
        if (altitude < 0.3) biome = Biome.OCEAN;
        else if (noise(11, x / 1600, z / 1600) < -0.45) biome = Biome.SNOWY;
        else if (altitude > 0.72) biome = Biome.MOUNTAINS;
        else {
            double moisture = noise(7, x / 400, z / 400);
            biome = moisture < -0.25 ? Biome.DESERT : moisture > 0.2 ? Biome.FOREST : Biome.PLAINS;
        }
        cellBiomes.put(cell, biome);
        return biome;
    }

    // The stand-in cell biome of a column with this visualizer's swirl, for other prototypes to draw under their features
    Biome biomeAt(double x, double z) {
        double base = BASE_MIN + altitude(x, z) * BASE_RANGE;
        double[] coarse = warp(x, base, z, SWIRL_AMOUNT_1, NOISE_SCALE_1), fine = warp(x, base, z, SWIRL_AMOUNT_2, NOISE_SCALE_2);
        return lookup(x, base, z, coarse, fine, new double[3], 1, 0, 0).biomes[0];
    }

    // NoiseLayers.ALTITUDE
    double altitude(double x, double z) {
        return 0.5 + 0.4 * noise(1, x / 600, z / 600) + 0.1 * noise(2, x / 120, z / 120);
    }

    // One swirl octave's offset per axis. The game adds one offset to all three axes, which only moves points along the
    // diagonal, so borders parallel to it never bend; the improved swirl gives z its own noise
    private double[] warp(double x, double y, double z, double amount, double scale) {
        double s = amount * OpenSimplex2S.noise3_ImproveXZ(seed, x * scale, y * scale, z * scale);
        return new double[] {s, s, improvedSwirl ? amount * OpenSimplex2S.noise3_ImproveXZ(seed + 77, x * scale, y * scale, z * scale) : s};
    }

    // The cells around a column point, swirled by every octave (calm 1) or by a weaker coarse octave and the meander only
    // (calm 0), then shifted by (ox, oz)
    private Lookup lookup(double x, double y, double z, double[] coarse, double[] fine, double[] meander, double calm, double ox, double oz) {
        double c = 0.4 + 0.6 * calm;
        return new Lookup((x + c * coarse[0] + calm * fine[0] + meander[0] + ox) * SCALE, (y + c * coarse[1] + calm * fine[1] + meander[1]) * SCALE,
                (z + c * coarse[2] + calm * fine[2] + meander[2] + oz) * SCALE);
    }

    // Horizontal blocks from a point to the border plane between two sites, from its distances to them in Voronoi space.
    // A border between cells stacked in y is near horizontal, so straight-line distance would smear it over a wide area
    private static double horizontal(double d0, double[] s0, double dk, double[] sk) {
        return (dk * dk - d0 * d0) / (2 * Math.max(Math.hypot(sk[0] - s0[0], sk[2] - s0[2]), 1e-3)) / SCALE;
    }

    private static double smooth(double t) {
        t = clamp(t);
        return t * t * (3 - 2 * t);
    }

    private double noise(long salt, double x, double z) {
        return OpenSimplex2S.noise2(seed + salt, x, z);
    }

    private long hash(Cell cell) {
        return mix(seed ^ cell.x * 341873128712L ^ cell.y * 914874031L ^ cell.z * 132897987541L);
    }

    // Symmetric in its cells, so both sides of an edge agree
    private long edgeHash(Cell a, Cell b) {
        long ha = hash(a), hb = hash(b);
        return mix(Math.min(ha, hb) * 0x9E3779B97F4A7C15L + Math.max(ha, hb));
    }

    private static long mix(long z) {
        z = (z ^ z >>> 30) * 0xbf58476d1ce4e5b9L;
        z = (z ^ z >>> 27) * 0x94d049bb133111ebL;
        return z ^ z >>> 31;
    }

    private static double unit(long hash) {
        return (mix(hash) >>> 11) * 0x1.0p-53;
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static int shade(int rgb, double altitude) {
        return mix(rgb, 0xffffff, clamp((altitude - 0.55) * 0.6));
    }

    static int mix(int a, int b, double t) {
        int r = (int) ((a >> 16 & 255) * (1 - t) + (b >> 16 & 255) * t);
        int g = (int) ((a >> 8 & 255) * (1 - t) + (b >> 8 & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return r << 16 | g << 8 | bl;
    }

    // A size x size map centered on (cx, cz) at blocksPerPixel; cell borders drawn faintly when asked
    BufferedImage render(double cx, double cz, double blocksPerPixel, int size, boolean borders) {
        int[] pixels = new int[size * size];
        IntStream.range(0, size).parallel().forEach(py -> {
            for (int px = 0; px < size; px++) {
                double x = cx + (px - size / 2.0) * blocksPerPixel, z = cz + (py - size / 2.0) * blocksPerPixel;
                var s = sample(x, z);
                int rgb = color(s, x, z);
                // network view: faded biomes, faint cell borders, rivers widened to stay visible at this scale
                if (borders) {
                    rgb = mix(rgb, 0xd0d0d0, 0.55);
                    if (s.cells.edge(1) < 0.7 * blocksPerPixel) rgb = mix(rgb, 0, 0.3);
                    if (s.riverDistance < Math.max(s.halfWidth, 1.6 * blocksPerPixel)) rgb = 0x0a50d8;
                }
                pixels[py * size + px] = rgb;
            }
        });
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, size, size, pixels, 0, size);
        return image;
    }

    public static void main(String[] args) throws IOException {
        var out = new File(args.length > 0 ? args[0] : "renders");
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 1234;
        var overviewSelection = args.length > 2 ? Selection.valueOf(args[2]) : Selection.ALIGNED_LOWLAND;
        out.mkdirs();

        // warm the JIT so the timings below compare methods, not compilation
        new RiverEdgeVisualizer(seed, Selection.HASH, true, true, true).render(0, 0, 8, 200, true);

        // 1. selection methods side by side over the same area, cell borders shown, rivers widened to stay visible
        int panel = 560;
        var compare = new BufferedImage(panel * 3, panel * 2, BufferedImage.TYPE_INT_RGB);
        var g = graphics(compare);
        for (var selection : Selection.values()) {
            boolean ponds = selection == Selection.LOWLAND_BAND || selection == Selection.ALIGNED_LOWLAND;
            var visualizer = new RiverEdgeVisualizer(seed, selection, false, ponds, true);
            long start = System.nanoTime();
            var image = visualizer.render(0, 0, 8, panel, true);
            System.out.printf("%s: %.0f ns per column%n", selection, (System.nanoTime() - start) / (double) (panel * panel));
            int i = selection.ordinal();
            g.drawImage(image, i % 3 * panel, i / 3 * panel, null);
            label(g, selection.label, i % 3 * panel + 8, i / 3 * panel + 8);
        }
        label(g, "8 blocks/px, 4480 x 4480 blocks per panel", 8, panel * 2 - 30);
        ImageIO.write(compare, "png", new File(out, "1_river_selection.png"));

        // 2. everything together, braided islands on
        var full = new RiverEdgeVisualizer(seed, overviewSelection, true, true, true);
        int map = 1100, legend = 270;
        var overview = new BufferedImage(map + legend, map, BufferedImage.TYPE_INT_RGB);
        g = graphics(overview);
        long start = System.nanoTime();
        g.drawImage(full.render(0, 0, 4.5, map, false), 0, 0, null);
        System.out.printf("full: %.0f ns per column%n", (System.nanoTime() - start) / (double) (map * map));
        label(g, overviewSelection.label.substring(0, 2) + " + braided islands, 4.5 blocks/px", 8, 8);
        drawLegend(g, map + 12);
        ImageIO.write(overview, "png", new File(out, "2_overview.png"));

        // 3. close-ups of one braided river: the game's swirl, the improved swirl, then islands; and a coastline
        double[] braid = find(full, (s, x, z) -> s.riverDistance < 1 && s.braid > 0.9 && s.cells.biomes[0] != Biome.OCEAN);
        double[] coast = find(full, (s, x, z) -> s.cells.otherBiome == Biome.OCEAN && s.cells.otherDistance < 3
                && s.cells.biomes[0] == Biome.MOUNTAINS);
        int zoom = 600;
        var zooms = new BufferedImage(zoom * 4, zoom, BufferedImage.TYPE_INT_RGB);
        g = graphics(zooms);
        g.drawImage(new RiverEdgeVisualizer(seed, overviewSelection, false, true, false).render(braid[0], braid[1], 1, zoom, false), 0, 0, null);
        g.drawImage(new RiverEdgeVisualizer(seed, overviewSelection, false, true, true).render(braid[0], braid[1], 1, zoom, false), zoom, 0, null);
        g.drawImage(full.render(braid[0], braid[1], 1, zoom, false), zoom * 2, 0, null);
        g.drawImage(full.render(coast[0], coast[1], 2, zoom, false), zoom * 3, 0, null);
        label(g, "Game's swirl (1 block/px)", 8, 8);
        label(g, "Improved swirl", zoom + 8, 8);
        label(g, "Improved swirl + islands", zoom * 2 + 8, 8);
        label(g, "Coastline (2 blocks/px)", zoom * 3 + 8, 8);
        ImageIO.write(zooms, "png", new File(out, "3_closeups.png"));
    }

    private interface Test {
        boolean test(Sample s, double x, double z);
    }

    // The first point on a 32-block grid, spiraling out from the origin, that passes the test
    private static double[] find(RiverEdgeVisualizer visualizer, Test test) {
        for (int r = 0; r < 300; r++) {
            for (int i = -r; i <= r; i++) {
                for (int j = -r; j <= r; j++) {
                    if (Math.max(Math.abs(i), Math.abs(j)) != r) continue;
                    double x = i * 32, z = j * 32;
                    if (test.test(visualizer.sample(x, z), x, z)) return new double[] {x, z};
                }
            }
        }
        return new double[] {0, 0};
    }

    static Graphics2D graphics(BufferedImage image) {
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new Font("SansSerif", Font.BOLD, 15));
        return g;
    }

    static void label(Graphics2D g, String text, int x, int y) {
        int w = g.getFontMetrics().stringWidth(text);
        g.setColor(new Color(0, 0, 0, 170));
        g.fillRect(x, y, w + 12, 24);
        g.setColor(Color.WHITE);
        g.drawString(text, x + 6, y + 17);
    }

    private static void drawLegend(Graphics2D g, int x) {
        int y = 12;
        y = legendHeader(g, "Cell biomes", x, y);
        for (var b : new Biome[] {Biome.OCEAN, Biome.PLAINS, Biome.FOREST, Biome.DESERT, Biome.MOUNTAINS, Biome.SNOWY}) y = legendRow(g, b.color, b.name(), x, y);
        y = legendHeader(g, "Edge biomes", x, y + 8);
        y = legendRow(g, Biome.SCRUBLAND.color, "SCRUBLAND (desert|forest, desert|plains)", x, y);
        y = legendRow(g, Biome.FOOTHILLS.color, "FOOTHILLS (mountains|plains, mountains|forest)", x, y);
        y = legendHeader(g, "Center biomes", x, y + 8);
        y = legendRow(g, Biome.ISLAND.color, "ISLAND (in ocean)", x, y);
        y = legendRow(g, Biome.OASIS.color, "OASIS (in desert, water inside)", x, y);
        y = legendRow(g, Biome.GLADE.color, "GLADE (in forest)", x, y);
        y = legendRow(g, Biome.CRATER_LAKE.color, "CRATER_LAKE (in mountains, water inside)", x, y);
        y = legendHeader(g, "Banks (coasts + rivers)", x, y + 8);
        for (var b : Bank.values()) y = legendRow(g, b.color, b.name(), x, y);
        y = legendHeader(g, "Water", x, y + 8);
        legendRow(g, RIVER_COLOR, "River / pond (sea level)", x, y);
    }

    private static int legendHeader(Graphics2D g, String text, int x, int y) {
        g.setColor(Color.WHITE);
        g.setFont(new Font("SansSerif", Font.BOLD, 14));
        g.drawString(text, x, y + 14);
        return y + 22;
    }

    private static int legendRow(Graphics2D g, int rgb, String text, int x, int y) {
        g.setColor(new Color(rgb));
        g.fillRect(x, y, 16, 16);
        g.setColor(Color.LIGHT_GRAY);
        g.setFont(new Font("SansSerif", Font.PLAIN, 11));
        g.drawString(text, x + 22, y + 12);
        return y + 21;
    }
}
