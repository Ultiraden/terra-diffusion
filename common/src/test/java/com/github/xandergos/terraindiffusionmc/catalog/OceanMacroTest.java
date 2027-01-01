package com.github.xandergos.terraindiffusionmc.catalog;

import java.util.*;
import static com.github.xandergos.terraindiffusionmc.catalog.BiomeCatalog.*;

/** Run once per oceanMacro value in a fresh JVM. No world or registry required. */
public final class OceanMacroTest {
    static Candidate<Integer> entry(int index, int priority, boolean fallback, double weight,
                                    Map<Field,Range> limits) {
        var def = new Entry("test:"+index,"test:"+index,Set.of(),Set.of(Environment.ocean),
            limits,Map.of(),new Selection(weight,priority,fallback));
        return new Candidate<>(def,index);
    }
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    static BiomeCatalogFilter.Values context(double elevation) {
        return new BiomeCatalogFilter.Values(Environment.ocean,
            Map.of(Field.classification_elevation_m,elevation),Map.of());
    }
    public static void main(String[] args) {
        String mode = System.getProperty("ultira.oceanMacro");
        check(Set.of("province","contour","hybrid").contains(mode),"Specify province, contour or hybrid");
        System.setProperty("ultira.biomeWarp","rect-flow-v1");
        System.setProperty("ultira.biomeWarpRect","-30000000,-30000000,30000001,30000001,32,152");
        var first = entry(1,2,false,1,Map.of());
        var second = entry(2,2,false,3,Map.of());
        var catalog = new Snapshot<>(true,List.of(
            first,second,entry(3,3,false,0,Map.of()),entry(4,1,false,100,Map.of()),
            entry(5,10,true,100,Map.of()),entry(6,3,false,1,
                Map.of(Field.classification_elevation_m, new Range(null,-600d,false,true)))));
        var shore = context(-20);
        var slope = context(-400);
        var trench = context(-601);
        var missing = new BiomeCatalogFilter.Values(Environment.ocean,Map.of(),Map.of());
        var config = CoherentBiomeSelector.Config.defaults();
        int n=0, small=0, contourChanges=0;
        for(int seed=0;seed<8;seed++){
            var selector = new CoherentBiomeSelector<>(catalog,seed,config);
            var plain = new CoherentBiomeSelector<>(new Snapshot<>(true,List.of(second,first)),seed,config);
            for(int x=-128000;x<128000;x+=8192) for(int z=-128000;z<128000;z+=8192) {
                var s = selector.scratch(x,z,x+1,z+1);
                var p = plain.scratch(x,z,x+1,z+1);
                var chosen = selector.select(shore,x,z,s);
                check(s.decision().algorithm().endsWith("+ocean-"+mode+"-v1"+(mode.equals("hybrid") && Boolean.getBoolean("ultira.oceanBlend") ? "+detail" : "")),"Mode missing");
                check(chosen==first || chosen==second,"Wrong tier");
                check(chosen==plain.select(shore,x,z,p),"Rejected entries perturbed scores");
                if(chosen==first) small++;
                n++;
                if(selector.select(slope,x,z,s)!=chosen) contourChanges++;
                check(selector.select(trench,x,z,s).biome()==6,"Priority");
                check(selector.select(missing,x,z,s)!=null,"Unavailable depth");
            }
            var nonstandard = new CoherentBiomeSelector<>(catalog,seed,new CoherentBiomeSelector.Config(512));
            var s = nonstandard.scratch(-16,-16,16,16);
            nonstandard.select(shore,0,0,s);
            check(!s.decision().algorithm().contains("ocean"),"Non-default spacing");
        }
        double fraction=small/(double)n;
        check(Math.abs(fraction-.25)<.03,"1:3 weights "+fraction);
        check((contourChanges>0)!=mode.equals("province"),"Depth response");
        System.out.printf("PASS %s n=%d smaller=%.4f contourChanges=%d%n",mode,n,fraction,contourChanges);
    }
}
