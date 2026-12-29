package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.catalog.*;
import java.util.*;
import java.util.zip.ZipFile;
import java.nio.charset.StandardCharsets;

/** Compare a Profile 51 pack with the shore-only build using the production parser. */
public final class GravelShoreTest {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
    private static void classify(BiomeCatalog.Entry entry, float temperature, boolean restricted) {
        var ids=new TreeSet<String>();
        for(short id:GenericBiomeRoutes.FALLBACK_IDS) ids.add(BiomeDebugTrace.biomeName(id));
        for(String path:TerralithBiomeIds.paths().values()) ids.add("terralith:"+path);
        ids.addAll(List.of(CaveBiomes.IDS));
        var pool=List.copyOf(ids);
        var palette=new BiomePalette<String>(pool,Optional::of);
        int gravel=pool.indexOf(entry.biome());
        var controller=new RegistryClassificationController<String>();
        var catalog=new BiomeCatalog.Snapshot<>(true,List.of(new BiomeCatalog.Candidate<>(entry,pool.get(gravel))));
        check(controller.commit(catalog,true).accepted(),"catalog commit");
        var publication=controller.bind(41L,1,SavedSelectionPolicy.generic(1024,pool),palette).get();
        float[] terrain={1,1,1,1}, climate=new float[16], padded=new float[16];
        Arrays.fill(climate,0,4,temperature);
        Arrays.fill(padded,1);
        // Ocean along the west side of a 2x2 tile, entirely in the halo.
        for(int i=0;i<16;i+=4) padded[i]=-1;
        int[] result=BiomeClassifier.classifyGeneric(terrain,climate,0,0,padded,2,2,32,null,
            new boolean[]{false,false,true,false},publication,null);
        check(result[0]==gravel && result[2]!=gravel,"shore and river");
        check((result[1]==gravel)==!restricted && (result[3]==gravel)==!restricted,"inland");
    }
    public static void main(String[] args) throws Exception {
        float[] padded = new float[20]; // 2 x 3 interior, with one sample on each side
        Arrays.fill(padded, 1);
        for (int i=0; i<padded.length; i++) {
            padded[i] = -1;
            for (int r=0;r<2;r++) for(int c=0;c<3;c++) {
                int distance = Math.max(Math.abs(i/5-r-1), Math.abs(i%5-c-1));
                check(TerrainSample.touchesOcean(padded,3,r,c)==(distance==1),"halo "+i);
            }
            padded[i] = 1;
        }
        int changed=0;
        try (var base=new ZipFile(args[0]); var patch=new ZipFile(args[1])) {
            check(base.size()==patch.size(),"inventory");
            for (var item: Collections.list(base.entries())) {
                String path=item.getName();
                byte[] a=base.getInputStream(item).readAllBytes();
                byte[] b=patch.getInputStream(patch.getEntry(path)).readAllBytes();
                if (Arrays.equals(a,b)) continue;
                check(path.matches("data/ultira/terrain_diffusion/biome_catalog/beach/terralith_gravel_beach/r003-0[123].json"),path);
                changed++;
                String id="ultira:"+path.split("biome_catalog/")[1].replace(".json","");
                var old=BiomeCatalogLoader.parse(id,new String(a,StandardCharsets.UTF_8));
                var rule=BiomeCatalogLoader.parse(id,new String(b,StandardCharsets.UTF_8));
                check(old.predicates().isEmpty() && rule.equals(new BiomeCatalog.Entry(old.id(),old.biome(),
                      old.requiredMods(),old.environments(),old.ranges(),Map.of(BiomeCatalog.Predicate.coast,true),old.selection())),id);
                var s=new TerrainSample();
                s.temp=switch(path.substring(path.length()-6,path.length()-5)){case "1" -> -10;case "2" -> 0;default -> 8;};
                s.elev=1;
                classify(old,s.temp,false);
                classify(rule,s.temp,true);
                var mutable=new MutableSampleCatalogContext();
                var filter=new BiomeCatalogFilter.Compiled(rule);
                for(Boolean coast:new Boolean[]{null,false,true}) for(int mode=0;mode<3;mode++){
                    s.coast=coast; s.isOcean=mode==1;
                    mutable.update(s,mode==2);
                    var capture=SampleCatalogContext.from(s,mode==2);
                    boolean expected=Boolean.TRUE.equals(coast)&&mode==0;
                    check(BiomeCatalogFilter.eligible(old,capture)==(mode==0),"original");
                    check(filter.eligible(mutable)==expected && filter.eligible(capture)==expected &&
                        BiomeCatalogFilter.eligible(rule,capture)==expected,id);
                }
            }
            check(changed==3,"changed rules");
            System.out.println("Shore checks passed. Three rules changed, "+(base.size()-3)+" entries identical.");
        }
    }
}
