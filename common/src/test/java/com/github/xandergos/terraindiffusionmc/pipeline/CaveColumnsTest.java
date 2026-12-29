package com.github.xandergos.terraindiffusionmc.pipeline;

import java.io.*;
import java.nio.file.*;
import java.util.Arrays;

/** Run once with the original JAR and "record FILE", then with the
 * candidate and "check FILE". Compare every density bit and fluid code. */
public final class CaveColumnsTest {
    private static int[] sample() {
        int n = 256 * (DeepCaverns.TOP - DeepCaverns.BOTTOM + 3);
        int[] values = new int[2 * n * 4];
        int pos = 0;
        for (int pass=0; pass<4; pass++) {
            if (pass!=1) DeepCaverns.setSeed(pass==2 ? -7165L : 453L);
            // The second pass aliases the same slots using different coordinates.
            // The third and fourth revisit those slots after changes of seed.
            int base = pass==0 ? -23 : -7;
            for (int i=0;i<16;i+=4) for (int j=0;j<16;j+=4)
                for (int y=DeepCaverns.TOP+1;y>=DeepCaverns.BOTTOM-1;y--)
                    for (int x=base+i;x<base+i+4;x++) for (int z=j-14;z<j-10;z++) {
                        values[pos++]=Float.floatToRawIntBits(DeepCaverns.density(x,y,z));
                        values[pos++]=DeepCaverns.fluid(x,y,z);
                    }
        }
        if (pos!=values.length) throw new AssertionError();
        return values;
    }
    public static void main(String[] args) throws Exception {
        if (args.length!=2 || !DeepCaverns.ENABLED) throw new IllegalArgumentException("record|check FILE");
        Path path=Path.of(args[1]);
        int[] reference=sample();
        if ("record".equals(args[0])) {
            try (var out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path,StandardOpenOption.CREATE_NEW)))) {
                for (int v:reference) out.writeInt(v);
            }
        } else if ("check".equals(args[0])) {
            try (var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
                for (int v:reference) if (v!=in.readInt()) throw new AssertionError("cave output changed");
                if (in.read()!=-1) throw new AssertionError("extra reference data");
            }
        } else throw new IllegalArgumentException(args[0]);
        long[] ms=new long[5];
        for(int i=0;i<ms.length;i++){
            long start=System.nanoTime();
            int[] result=sample();
            ms[i]=System.nanoTime()-start;
            if (!Arrays.equals(result,reference)) throw new AssertionError("output changed between trials");
        }
        Arrays.sort(ms);
        System.out.printf("PASS %,d density/fluid pairs. Median %.2f ms%n",reference.length/2,ms[2]/1e6);
    }
}
