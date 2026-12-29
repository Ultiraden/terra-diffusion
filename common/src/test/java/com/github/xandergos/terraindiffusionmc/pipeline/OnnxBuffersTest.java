package com.github.xandergos.terraindiffusionmc.pipeline;

import ai.onnxruntime.*;
import java.nio.*;
import java.util.*;

/** CPU-only ORT fixture. No world, game runtime, model download, or GPU provider. */
public final class OnnxBuffersTest {
    // ONNX IR 8, opset 13, z = Add(x,y), each input float[N].
    private static final byte[] ADD = HexFormat.of().parseHex(
            "08083a4b0a0e0a01780a017912017a220341646412036164645a100a0178120b0a09080112050a0312014e5a100a0179120b0a09080112050a0312014e62100a017a120b0a09080112050a0312014e4202100d");

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        var arena = new OnnxModel.InputArena();
        arena.reset();
        var first = arena.stage(new float[]{1, 2});
        var second = arena.stage(new float[]{3, 4});
        check(first.isDirect() && first.order() == ByteOrder.nativeOrder());
        check(first.get(0) == 1 && second.get(0) == 3);
        check(!arena.stage(new float[OnnxModel.InputArena.CAPACITY]).isDirect());
        check(Arrays.equals(OnnxModel.InputArena.output(first), new float[]{1,2}));
        var partial = FloatBuffer.wrap(new float[]{1,2,3,4}, 1, 2).slice();
        check(Arrays.equals(OnnxModel.InputArena.output(partial), new float[]{2,3}));
        float[] exact = {1, 2};
        check(OnnxModel.InputArena.output(FloatBuffer.wrap(exact)) == exact);

        var env = OrtEnvironment.getEnvironment();
        try (var opts = new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(1);
            opts.setInterOpNumThreads(1);
            try (var session = env.createSession(ADD,opts)) {
                float[] saved = null, expected = null;
                var random = new Random(123);
                for (int n : new int[]{1, 45056, 327680, 3, 524289, 128, 1}) {
                    float[] x = new float[n], y = new float[n];
                    for (int i=0;i<n;i++) {
                        x[i]=random.nextFloat();
                        y[i]=random.nextFloat();
                    }
                    Object[][] feed = {{"x", x, new long[]{n}}, {"y", y, new long[]{n}}};
                    var baseline=OnnxModel.runWithSession(session,feed,null,null);
                    var t = new OnnxModel.Timing();
                    var optimized=OnnxModel.runWithSession(session,feed,arena,t);
                    check(Arrays.equals(baseline,optimized));
                    check(t.stagedBytes == (n > 524288 ? 0L : n > 262144 ? n*4L : n*8L));
                    if(saved!=null)check(Arrays.equals(saved,expected));
                    saved=optimized;expected=baseline;
                }
            }
        }
        System.out.println("PASS CPU ORT Add 7 shape changes, exact outputs, capacity fallback and result lifetime");
    }
}
