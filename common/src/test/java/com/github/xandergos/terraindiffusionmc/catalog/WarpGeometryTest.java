package com.github.xandergos.terraindiffusionmc.catalog;

import java.util.*;
import static com.github.xandergos.terraindiffusionmc.catalog.BiomeCatalog.*;

/** Run once with the deployed JAR, once with the overlay, then with the overlay and JVM opt-in. */
public final class WarpGeometryTest {
    private static final class Land implements BiomeCatalogFilter.Context {
        public Environment environment() { return Environment.land; }
        public OptionalDouble numeric(Field f) { return OptionalDouble.empty(); }
        public Optional<Boolean> state(Predicate p) { return Optional.empty(); }
    }
    private static final Land LAND = new Land();
    private static final Snapshot<Integer> CATALOG = fixture();
    private static Snapshot<Integer> fixture() {
        List<Candidate<Integer>> entries = new ArrayList<>();
        for (int i=0; i<=32; i++) {
            var environment = i==32 ? Environment.ocean : Environment.land;
            entries.add(new Candidate<>(new Entry("test:b"+i, "test:b"+i, Set.of(), Set.of(environment),
                Map.of(), Map.of(), new Selection(1, i==32 ? 10 : 0, false)), i));
        }
        return new Snapshot<>(true, entries);
    }
    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
    private static CoherentBiomeSelector<Integer> selector(long seed, int spacing) {
        return new CoherentBiomeSelector<>(CATALOG, seed, new CoherentBiomeSelector.Config(spacing));
    }
    private static void verify(long seed, int spacing, boolean active) {
        var selector = selector(seed, spacing);
        var random = new Random(seed);
        for (int i=0; i<5000; i++) {
            int x = i<2 ? (2*i-1)*30_000_000 : random.nextInt(-29_999_000,29_999_000);
            int z = i<2 ? -x : random.nextInt(-29_999_000,29_999_000);
            if (i>=2 && i%2==0) {
                x = (x & ~1023) - (i%3);
                z = (z & ~255) + (i%5);
            }
            var point = selector.scratch(x,z,x+1,z+1);
            var tile = selector.canonicalScratch(x & ~255,z & ~255,256);
            var choice = selector.select(LAND,x,z,point);
            check(choice.biome()<32,"ineligible ocean");
            check(choice==selector.select(LAND,x,z,tile),"split scratch");
            check(point.decision().equals(tile.decision()),"split decision");
            check(point.decision().algorithm().equals(active?"cellular-v1+warp-v1":"cellular-v1"),"algorithm");
            double u=x, v=z;
            if (active) {
                u+=CoherentBiomeSelector.offset(seed^0x3c6ef372fe94f82bL,x,z);
                v+=CoherentBiomeSelector.offset(seed^0xa54ff53a5f1d36f1L,x,z);
                check(Math.abs(u-x)<=294 && Math.abs(v-z)<=294,"displacement bound");
            }
            // Wider independent neighbourhood centered on original, not displaced, cell.
            double best = Double.POSITIVE_INFINITY;
            CoherentBiomeSelector.Site closest = null;
            int cx=Math.floorDiv(x,spacing), cz=Math.floorDiv(z,spacing);
            for(int a=cx-3; a<=cx+3; a++) for(int b=cz-3; b<=cz+3; b++) {
                var site=selector.site(a,b);
                double dx=u-site.x(), dz=v-site.z(), d=dx*dx+dz*dz;
                if(d<best) { best=d; closest=site; }
            }
            check(closest.equals(point.decision().site()),"independent nearest site");
        }
    }
    private static long measure(CoherentBiomeSelector<Integer> selector) {
        long result=0;
        var tile=selector.scratch(-512,-512,512,512);
        for(int z=-512;z<512;z++) for(int x=-512;x<512;x++)
            result=31*result + selector.select(LAND,x,z,tile).biome();
        check(tile.distanceEvaluations()==9L*1024*1024,"work bound");
        return result;
    }
    public static void main(String[] args) throws Exception {
        boolean warp="v1".equals(System.getProperty("ultira.biomeWarp"));
        for(long seed : new long[]{0,-1,Long.MIN_VALUE,Long.MAX_VALUE,715310357L}) {
            verify(seed,1024,warp);
            verify(seed,512,false);
        }
        long seed=args.length>0?Long.parseLong(args[0]):715310357L;
        var selector=selector(seed,1024);
        var area=selector.scratch(-8192,-8192,8192,8192);
        long signature=0;
        int moved=0;
        for(int z=-8192;z<8192;z+=16) for(int x=-8192;x<8192;x+=16) {
            var choice=selector.select(LAND,x,z,area);
            var site=area.decision().site();
            signature=31*signature+Double.doubleToLongBits(site.quantile())+choice.biome();
            if(warp) {
                double best=Double.POSITIVE_INFINITY;
                CoherentBiomeSelector.Site original=null;
                int cx=Math.floorDiv(x,1024), cz=Math.floorDiv(z,1024);
                for(int i=cx-1;i<=cx+1;i++) for(int j=cz-1;j<=cz+1;j++) {
                    var candidate=selector.site(i,j);
                    double dx=x-candidate.x(), dz=z-candidate.z(), d=dx*dx+dz*dz;
                    if(d<best) { original=candidate; best=d; }
                }
                if(!site.equals(original)) moved++;
            }
        }
        if (args.length==0) {
            check(signature==(warp?0x0beb29e3df9a3187L:0x7ea3dd66748c4b72L),"geometry drift");
            check(moved==(warp?132991:0),"nearest-site count drift");
        }
        long expected=measure(selector);
        long[] samples=new long[7];
        for(int i=-2;i<samples.length;i++) {
            long start=System.nanoTime();
            check(measure(selector)==expected,"repeatability");
            if(i>=0) samples[i]=System.nanoTime()-start;
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT,"PASS warp=%b signature=%016x moved=%d/1048576 median=%.2f ns/column%n",
            warp,signature,moved,samples[3]/1048576.0);
    }
}
