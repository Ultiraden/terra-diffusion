package com.github.xandergos.terraindiffusionmc.catalog;

import java.util.*;
import static com.github.xandergos.terraindiffusionmc.catalog.BiomeCatalog.*;
import com.github.xandergos.terraindiffusionmc.catalog.CoherentBiomeSelector.WarpRect;

/** Offline rectangular mode checks. No Minecraft classes, terrain cache or world reads. */
public final class WarpRectTest {
    private static final boolean FLOW = "rect-flow-v1".equals(System.getProperty("ultira.biomeWarp"));
    private static final BiomeCatalogFilter.Context LAND = new BiomeCatalogFilter.Context() {
        public Environment environment() { return Environment.land; }
        public OptionalDouble numeric(Field field) { return OptionalDouble.empty(); }
        public Optional<Boolean> state(Predicate p) { return Optional.empty(); }
    };

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void reject(String mode, String rectangle) {
        try { WarpRect.parse(mode, rectangle); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("accepted invalid rectangle " + rectangle);
    }

    private static void geometry() {
        String spec = "-96,-80,96,112,16,31";
        reject("rect-v1",null);
        reject("rect-flow-v1",null);
        reject("rect-flow-v1","-96,-80,96,112,16,0");
        reject("v1",spec);
        reject("off",spec);
        for (String value : List.of("", "0,0,100,100,1", "0,0,100,100,1,", "0,0,100,100,1,9,0",
                "0,0,100,100,-1,5", "0,0,100,100,2,0", "0,0,100,100,5,45", "100,0,0,100,1,5",
                "-30000001,0,0,100,0,8", "0,0,100,30000002,2,8", "0,0,100,100,2147483647,1",
                "0,0,100,100,0,2147483648", "0,0,100,100,1.5,4")) reject("rect-v1",value);

        var rect = WarpRect.parse("rect-v1",spec);
        check(rect.equals(WarpRect.parse("rect-flow-v1",spec)),"same envelope config");
        check(rect.weight(-65,-49)==0.25,"product at corner");
        check(rect.weight(-65,0)==0.5,"half ramp");
        check(rect.weight(-49,0)==1 && rect.weight(48,0)==1,"plateau");
        check(rect.weight(-81,0)==0 && rect.weight(80,0)==0,"last buffer block");
        check(!rect.overlaps(-500,-500,-80,100) && rect.overlaps(-500,-500,-79,100),"padding");
        var smallest = WarpRect.parse("rect-v1","-1,-1,2,2,0,1");
        check(smallest.weight(0,0)==1 && smallest.weight(-1,-1)==0.25,"single full block");
        for(int x=-100;x<0;x++) {
            double w=rect.weight(x,0);
            check(w==rect.weight(-x-1,0) && w==rect.weight(0,x+16),"symmetric edges");
            check(w<=rect.weight(x+1,0) && w>=0 && w<=1,"monotone");
        }
    }

    // Probe fractional positions, including very short ramps and the world limits.
    private static void checkFlow() {
        Random random=new Random(137);
        double[] p=new double[2], u=new double[2], v=new double[2];
        for (var r : List.of(new WarpRect(-4,-4,4,4,2,1), new WarpRect(-96,-80,96,112,16,31),
                new WarpRect(-30000000,29994000,-29994000,30000001,0,1250))) {
            for(int i=0;i<4096;i++) {
                long seed=random.nextLong();
                double x=random.nextDouble(r.minX()-2,r.maxX()+2);
                double z=random.nextDouble(r.minZ()-2,r.maxZ()+2);
                double eps=0.001;
                r.flow(seed,x,z,p);
                r.flow(seed,x+eps,z,u);
                r.flow(seed,x,z+eps,v);
                double determinant=(u[0]-p[0])*(v[1]-p[1])-(v[0]-p[0])*(u[1]-p[1]);
                check(determinant>0,"local orientation");
                check(Math.hypot(p[0]-x,p[1]-z)<=0.65*r.ramp()+1e-6,"radial bound");
                check(Math.abs(p[0]-x)<=294 && Math.abs(p[1]-z)<=294,"axis bound");
                if(r.flowWeight(x,z)==0) check(p[0]==x && p[1]==z,"fixed exterior");
                else check(r.flowWeight(p[0],p[1])>0,"contained trajectory");
            }
        }
    }

    private static CoherentBiomeSelector.Site nearest(CoherentBiomeSelector<Integer> s, double x, double z) {
        var closest=s.site(-1,-1);
        double best=Double.POSITIVE_INFINITY;
        // Test rectangle, including maximum displacement, lies in cells -1 and 0.
        for(int i=-2;i<=1;i++) for(int j=-2;j<=1;j++) {
            var p=s.site(i,j);
            double dx=x-p.x(), dz=z-p.z(), d=dx*dx+dz*dz;
            if(d<best) { best=d; closest=p; }
        }
        return closest;
    }

    private static int checkTiles(long seed) {
        var entry=new Entry("test:land","test:land",Set.of(),Set.of(Environment.land),
            Map.of(),Map.of(),new Selection(1,0,false));
        var snapshot=new Snapshot<>(true,List.of(new Candidate<>(entry,0)));
        var s=new CoherentBiomeSelector<>(snapshot,seed,CoherentBiomeSelector.Config.defaults());
        var rect=new WarpRect(-96,-80,96,112,16,31);
        double[] point=new double[2];
        var full=s.scratch(-128,-128,128,128);
        check(s.scratch(-1024,-1024,-512,-512).siteCount()==9,"outside scratch unchanged");
        int changed=0;
        for(int tx=-128;tx<128;tx+=32) for(int tz=-128;tz<128;tz+=32) {
            var tile=s.canonicalScratch(tx,tz,32);
            for(int x=tx;x<tx+32;x++) for(int z=tz;z<tz+32;z++) {
                double w=rect.weight(x,z);
                boolean active=x>=-80 && x<80 && z>=-64 && z<96;
                check((w>0)==active,"exclusive edge");
                double dx=w*CoherentBiomeSelector.offset(seed^0x3c6ef372fe94f82bL,x,z);
                double dz=w*CoherentBiomeSelector.offset(seed^0xa54ff53a5f1d36f1L,x,z);
                if(FLOW) {
                    rect.flow(seed,x,z,point);
                    dx=point[0]-x;
                    dz=point[1]-z;
                }
                check(Math.abs(dx)<=294 && Math.abs(dz)<=294,"bound");
                check(s.select(LAND,x,z,tile)==s.select(LAND,x,z,full),"choice");
                var decision=tile.decision();
                check(decision.equals(full.decision()),"tile consistency");
                String algorithm=FLOW?"cellular-v1+warp-rect-flow-v1":"cellular-v1+warp-rect-v1";
                check(decision.algorithm().equals(active?algorithm:"cellular-v1"),"diagnostics");
                check(decision.site().equals(nearest(s,x+dx,z+dz)),"site reference");
                if(!decision.site().equals(nearest(s,x,z))) {
                    check(active,"moved outside active rectangle");
                    changed++;
                }
            }
        }
        return changed;
    }

    public static void main(String[] args) {
        geometry();
        if(FLOW) checkFlow();
        int changed=0;
        for(long seed : new long[]{0,1,-1,Long.MIN_VALUE,Long.MAX_VALUE}) changed+=checkTiles(seed);
        check(changed==(FLOW ? 6067 : 17400),"geometry regression");
        System.out.println("PASS 327680 rectangle/tile comparisons, "+changed+" changed sites inside active area");
    }
}
