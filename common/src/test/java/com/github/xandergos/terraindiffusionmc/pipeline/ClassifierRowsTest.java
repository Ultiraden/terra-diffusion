package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.catalog.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipFile;

/** Standalone CPU check. Run from an offline model directory with the
 * 429-rule Terralith ZIP. Pass "reference" second for the original JAR. */
public final class ClassifierRowsTest {
    private static void require(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static WorldClassificationPublication<String> catalog(String path) throws Exception {
        var ids = new TreeSet<String>();
        for (short id : GenericBiomeRoutes.FALLBACK_IDS) ids.add(BiomeDebugTrace.biomeName(id));
        for (String name : TerralithBiomeIds.paths().values()) ids.add("terralith:" + name);
        ids.addAll(List.of(CaveBiomes.IDS));
        var resources = new ArrayList<BiomeCatalogLoader.Resource>();
        try (var zip = new ZipFile(path)) {
            String prefix = "data/ultira/terrain_diffusion/biome_catalog/";
            for (var item : Collections.list(zip.entries())) {
                String file = item.getName();
                if (!file.startsWith(prefix) || !file.endsWith(".json")) continue;
                String key = "ultira:" + file.substring(prefix.length(), file.length() - 5);
                try (var in = zip.getInputStream(item)) {
                    resources.add(new BiomeCatalogLoader.Resource(key, "fixture", 0,
                        new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                }
            }
        }
        var result = new BiomeCatalogLoader<String>().reload(resources, Set.of("terralith"), id -> Optional.of(id.intern()));
        require(result.accepted() && result.snapshot().entries().size() == 429, "catalog");
        var pool = List.copyOf(ids);
        var palette = new BiomePalette<String>(pool, id -> Optional.of(id.intern()));
        var controller = new RegistryClassificationController<String>();
        require(controller.commit(result.snapshot(), true).accepted(), "commit");
        return controller.bind(541L, 1, SavedSelectionPolicy.generic(1024, pool), palette).get();
    }

    private static int helpers() {
        int count = 0;
        for (var t : Thread.getAllStackTraces().keySet()) {
            if (!t.getName().equals("terrain-diffusion-classifier")) continue;
            require(t.isDaemon() && t.getPriority() == Thread.MIN_PRIORITY, "helper priority");
            count++;
        }
        return count;
    }

    public static void main(String[] args) throws Exception {
        var pub = catalog(args[0]);
        boolean reference = args.length > 1 && args[1].equals("reference");
        var random = new Random(145);
        for (int side : new int[]{64, 128, 256}) {
            int n = side * side;
            float[] elevation = new float[n], climate = new float[4*n], halo = new float[(side+2)*(side+2)];
            boolean[] rivers = new boolean[n];
            for (int i=0; i<halo.length; i++) halo[i] = random.nextFloat()*22 - 2;
            for (int i=0; i<n; i++) {
                elevation[i] = i%5 == 0 ? halo[(i/side+1)*(side+2)+i%side+1] : random.nextFloat()*5400 - 800;
                climate[i] = random.nextFloat()*60 - 24;
                climate[n+i] = random.nextFloat()*1800;
                climate[2*n+i] = random.nextFloat()*2400;
                climate[3*n+i] = random.nextFloat()*120;
                rivers[i] = i%31==0;
            }
            byte[] snow = new byte[n];
            System.setProperty("ultira.classifierThreads","2");
            Thread.currentThread().setName("Server thread");
            int[] baseline = BiomeClassifier.classifyGeneric(elevation, climate, -side, 0, halo,
                side, side, 32f, snow, rivers, pub, null);
            if (side<=128) require(helpers()==0, "main thread dispatch");
            Thread.currentThread().setName("terrain-diffusion-inference");
            int rounds = side==256 ? 6 : 2;
            long[][] times = new long[2][rounds];
            for (int round=-2; round<rounds; round++) for (int idx=0; idx<2; idx++) {
                int mode = (idx+round)&1;
                System.setProperty("ultira.classifierThreads", Integer.toString(1+mode));
                byte[] actualSnow = new byte[n];
                long start = System.nanoTime();
                int[] actual = BiomeClassifier.classifyGeneric(elevation, climate, -side, 0, halo,
                    side, side, 32f, actualSnow, rivers, pub, null);
                long elapsed = System.nanoTime() - start;
                if (round >= 0) times[mode][round] = elapsed;
                require(Arrays.equals(baseline,actual) && Arrays.equals(snow,actualSnow), "divergent outputs");
            }
            boolean expected = !reference && side>=128 && Runtime.getRuntime().availableProcessors()>=3;
            require(helpers()==(expected?1:0), "unexpected helper count");
            for (var t : times) Arrays.sort(t);
            System.out.printf(Locale.ROOT, "PASS %dx%d indexes=%08x snow=%08x helper=%s median ms %.2f / %.2f%n",
                side,side,Arrays.hashCode(baseline),Arrays.hashCode(snow),expected,
                (times[0][rounds/2]+times[0][rounds/2-1])/2e6,
                (times[1][rounds/2]+times[1][rounds/2-1])/2e6);
        }
    }
}
