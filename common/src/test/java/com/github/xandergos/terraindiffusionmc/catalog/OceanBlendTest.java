package com.github.xandergos.terraindiffusionmc.catalog;

import java.util.*;
import static com.github.xandergos.terraindiffusionmc.catalog.BiomeCatalog.*;

public class OceanBlendTest {
    public static void main(String[] args) {
        System.setProperty("ultira.biomeWarp","rect-flow-v1");
        System.setProperty("ultira.biomeWarpRect","-2048,-2048,2048,2048,32,152");
        System.setProperty("ultira.oceanBlend","true");
        var entries = new ArrayList<Candidate<Integer>>();
        for (int i=0;i<16;i++) {
            var def=new Entry("test:"+i,"test:"+i,Set.of(),EnumSet.allOf(Environment.class),
                Map.of(),Map.of(),new Selection(1,0,false));
            entries.add(new Candidate<>(def,i));
        }
        var selector=new CoherentBiomeSelector<>(new Snapshot<>(true,entries),-728644L,
            CoherentBiomeSelector.Config.defaults());
        var full=selector.scratch(-2304,-2304,2304,2304);
        int changed=0;
        for(int a=-2304;a<2304;a+=256) for(int b=-2304;b<2304;b+=256) {
            var tile=selector.canonicalScratch(a,b,256);
            for(int x=a;x<a+256;x+=16) for(int z=b;z<b+256;z+=16) {
                var land=new BiomeCatalogFilter.Values(Environment.land,Map.of(),Map.of());
                var baseline=selector.select(land,x,z,full);
                for(var e:Environment.values()) {
                    var context=new BiomeCatalogFilter.Values(e,Map.of(),Map.of());
                    var choice=selector.select(context,x,z,tile);
                    if(choice!=selector.select(context,x,z,full)) throw new AssertionError("tile seam");
                    boolean enabled=e==Environment.ocean && x>=-2016 && x<2016 && z>=-2016 && z<2016;
                    if(tile.decision().algorithm().contains("+ocean")!=enabled) throw new AssertionError("scope");
                    if(choice!=baseline) {
                        if(!enabled) throw new AssertionError("non-ocean or protected margin changed");
                        changed++;
                    }
                }
            }
        }
        if(changed==0) throw new AssertionError("No ocean changes");
        System.out.println("PASS ocean changes="+changed);
    }
}
