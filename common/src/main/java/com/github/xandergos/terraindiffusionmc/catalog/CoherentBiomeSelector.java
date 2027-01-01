package com.github.xandergos.terraindiffusionmc.catalog;

import java.util.*;
import static com.github.xandergos.terraindiffusionmc.catalog.BiomeCatalog.*;

/** Pure generic selection. No registry lookup, world lifecycle, cache mutation or TD derivation.
 * Geometry and sampling constants define cellular-v1 and must not silently change.
 * Caller owns one bounded Scratch per tile; returned candidates are snapshot objects. */
public final class CoherentBiomeSelector<B> {
    public static final String ALGORITHM = "cellular-v1";
    public static final int DEFAULT_SPACING = 1024;
    public static final int MIN_SPACING = 16, MAX_SPACING = 65536;
    public static final long WORLD_LIMIT = 30_000_000L;
    public static final int MAX_SCRATCH_SITES = 65536;
    public static final int MAX_CANONICAL_TILE_SIZE = 65536;
    private static final double QUANTUM = 0x1.0p-53;
    private static final long X_DOMAIN = 0x6a09e667f3bcc909L, Z_DOMAIN = 0xbb67ae8584caa73bL;
    private static final long JITTER_X = 0x3c6ef372fe94f82bL, JITTER_Z = 0xa54ff53a5f1d36f1L;
    private static final long LABEL = 0x510e527fade682d1L;
    // Process-wide opt-in, captured once so reload cannot change geometry.
    private static final String WARP_MODE = System.getProperty("ultira.biomeWarp", "off");
    private static final WarpRect RECT = WarpRect.parse(WARP_MODE, System.getProperty("ultira.biomeWarpRect"));
    private static final boolean ENABLE_WARP = RECT != null || "v1".equals(WARP_MODE);
    private static final boolean FLOW = "rect-flow-v1".equals(WARP_MODE);
    private static final boolean OCEAN_BLEND = Boolean.getBoolean("ultira.oceanBlend");
    private enum OceanMacro { off, province, contour, hybrid }
    private static final OceanMacro MACRO = OceanMacro.valueOf(System.getProperty("ultira.oceanMacro","off"));
    private static final int FLOW_STEPS = 8;
    private static final int WARP_LIMIT = 192 + 72 + 24 + 6;
    private final boolean warp;

    /** Half-open bounds in world blocks. Each ramp has exactly ramp fractional samples. */
    record WarpRect(int minX, int minZ, int maxX, int maxZ, int buffer, int ramp) {
        WarpRect {
            long margin = (long)buffer + ramp;
            if (buffer < 0 || ramp < 1 || minX < -WORLD_LIMIT || minZ < -WORLD_LIMIT
                    || maxX > WORLD_LIMIT+1 || maxZ > WORLD_LIMIT+1
                    || (long)maxX-minX <= 2*margin || (long)maxZ-minZ <= 2*margin)
                throw new IllegalArgumentException("Invalid ultira.biomeWarpRect bounds, buffer or ramp; need a full-strength interior");
        }

        static WarpRect parse(String mode, String value) {
            if (!"rect-v1".equals(mode) && !"rect-flow-v1".equals(mode)) {
                if (value != null) throw new IllegalArgumentException("ultira.biomeWarpRect requires rect-v1 or rect-flow-v1");
                return null;
            }
            String[] fields = value == null ? new String[0] : value.split(",", -1);
            if (fields.length != 6)
                throw new IllegalArgumentException("Expected ultira.biomeWarpRect=minX,minZ,maxXExclusive,maxZExclusive,buffer,ramp");
            int[] v = new int[6];
            for (int i=0; i<v.length; i++) v[i] = Integer.parseInt(fields[i].strip());
            return new WarpRect(v[0],v[1],v[2],v[3],v[4],v[5]);
        }

        boolean overlaps(long x0, long z0, long x1, long z1) {
            return x1 > minX+buffer && z1 > minZ+buffer && x0 < maxX-buffer && z0 < maxZ-buffer;
        }

        double weight(long x, long z) {
            // Independent smoothsteps avoid a diagonal crease where edge distances tie.
            return fade(Math.min(x-minX, maxX-1L-x)) * fade(Math.min(z-minZ, maxZ-1L-z));
        }

        private double fade(long distance) {
            if (distance < buffer) return 0;
            if (distance >= buffer+ramp) return 1;
            double t = (distance-buffer+1)/(ramp+1.0);
            return t*t*(3-2*t);
        }

        private double edge(double distance) {
            double t = (distance-buffer)/ramp;
            if (t <= 0) return 0;
            if (t >= 1) return 1;
            return t*t*(3-2*t);
        }

        // Half-open block bounds surround the sampled block centers.
        double flowWeight(double x, double z) {
            return edge(Math.min(x+0.5-minX, maxX-(x+0.5)))
                 * edge(Math.min(z+0.5-minZ, maxZ-(z+0.5)));
        }

        // Per-step displacement has Lipschitz constant < 0.65. See docs/profile51-warp.md.
        // Evaluate both components at the same position, then advance simultaneously.
        void flow(long seed, double x, double z, double[] out) {
            double cap = 0.65*ramp;
            for (int step=0; step<FLOW_STEPS; step++) {
                double weight = flowWeight(x,z);
                if (weight == 0) break;
                double vx = offset(seed ^ JITTER_X,x,z), vz = offset(seed ^ JITTER_Z,x,z);
                double scale = weight / (FLOW_STEPS * Math.sqrt(1 + (vx*vx + vz*vz)/(cap*cap)));
                x += scale*vx;
                z += scale*vz;
            }
            out[0] = x;
            out[1] = z;
        }
    }

    public record Config(int spacingBlocks) {
        public Config {
            if (spacingBlocks < MIN_SPACING || spacingBlocks > MAX_SPACING)
                throw new IllegalArgumentException("spacingBlocks must be in [16,65536]");
        }
        public static Config defaults() { return new Config(DEFAULT_SPACING); }
    }
    public enum NoMatch { NONE, INACTIVE_CATALOG, NO_ELIGIBLE_POSITIVE_CANDIDATE }
    public record Site(long cellX, long cellZ, double x, double z, double quantile) {}
    public record Decision(String algorithm, Site site, int priority, boolean fallback,
                           int retainedCandidates, double totalWeight, int collapsedPositiveIntervals,
                           int belowQuantileResolution, int weightScaleExponent, NoMatch noMatch) {}
    private record Eligibility(Set<Environment> environments, Map<Field,Range> ranges,
                               Map<Predicate,Boolean> predicates) {}
    private record Tier(boolean fallback, int priority, int[] entries) {}
    private final boolean active;
    private final long worldSeed;
    private final Config config;
    private final List<Candidate<B>> candidates;
    private final BiomeCatalogFilter.Compiled[] programs;
    private final int[] programOf;
    private final double[] weights;
    private final long[] macroSeeds;
    private final Tier[] tiers;

    public CoherentBiomeSelector(Snapshot<B> snapshot, long worldSeed, Config config) {
        this.active = snapshot.active(); this.worldSeed = worldSeed; this.config = Objects.requireNonNull(config);
        this.warp = ENABLE_WARP && config.spacingBlocks() == DEFAULT_SPACING;
        List<Candidate<B>> ordered = new ArrayList<>(snapshot.entries());
        ordered.sort(Comparator.comparing(c -> c.definition().id()));
        this.candidates = List.copyOf(ordered);
        this.programOf = new int[ordered.size()]; this.weights = new double[ordered.size()];
        macroSeeds = MACRO == OceanMacro.off ? null : new long[ordered.size()];
        Map<Eligibility,Integer> shared = new HashMap<>();
        List<BiomeCatalogFilter.Compiled> compiled = new ArrayList<>();
        // Normal before fallback; larger signed priority first. Never subtract priorities.
        Comparator<Tier> tierOrder = Comparator.comparing(Tier::fallback)
            .thenComparing(Comparator.comparingInt(Tier::priority).reversed());
        Map<Tier,List<Integer>> groups = new TreeMap<>(tierOrder);
        String previous = null; double sum = 0;
        for (int i=0;i<ordered.size();i++) {
            Entry e = ordered.get(i).definition();
            if (macroSeeds != null) {
                // Stable per entry, independent of the order or presence of other entries.
                long key = worldSeed ^ LABEL;
                if (MACRO==OceanMacro.hybrid) key ^= 2L; // Fixed field variant selected in the Profile 51 regional trial.
                for (int k=0;k<e.id().length();k++) key=mix64(key ^ e.id().charAt(k));
                macroSeeds[i]=key;
            }
            if (e.id().equals(previous)) throw new IllegalArgumentException("duplicate entry ID: "+e.id());
            previous=e.id(); double w=e.selection().weight();
            if (!Double.isFinite(w) || w<0) throw new IllegalArgumentException("invalid weight: "+e.id());
            sum+=w; if (!Double.isFinite(sum)) throw new IllegalArgumentException("nonfinite ASCII weight sum");
            weights[i]=w;
            Eligibility key=new Eligibility(e.environments(),e.ranges(),e.predicates());
            Integer index=shared.get(key);
            if (index==null) { index=compiled.size(); shared.put(key,index); compiled.add(new BiomeCatalogFilter.Compiled(e)); }
            programOf[i]=index;
            if (w>0) groups.computeIfAbsent(new Tier(e.selection().fallback(),e.selection().priority(),null),ignored->new ArrayList<>()).add(i);
        }
        programs=compiled.toArray(BiomeCatalogFilter.Compiled[]::new);
        tiers=groups.entrySet().stream().map(g->new Tier(g.getKey().fallback(),g.getKey().priority(),g.getValue().stream().mapToInt(Integer::intValue).toArray())).toArray(Tier[]::new);
    }

    public int candidateCount() { return candidates.size(); }
    public int sharedProgramCount() { return programs.length; }
    public Config config() { return config; }
    /** Debug/test only; production select never creates an eligible list. */
    public List<Candidate<B>> eligible(BiomeCatalogFilter.Context context) {
        if (!active) return List.of();
        List<Candidate<B>> out=new ArrayList<>();
        for (int i=0;i<candidates.size();i++) if (programs[programOf[i]].eligible(context)) out.add(candidates.get(i));
        return List.copyOf(out);
    }

    /** Fixed rectangular scratch. Bounds are block positions, upper bounds exclusive.
     * Requests needing more sites must split their scratch, not create an unbounded map. */
    public Scratch scratch(long minX,long minZ,long maxXExclusive,long maxZExclusive) {
        return new Scratch(minX,minZ,maxXExclusive,maxZExclusive,0);
    }
    /** Complete internal tile at the world edge. Actual valid positions retain identical geometry.
     * Only aligned tiles intersecting the valid domain qualify; public point scratch stays strict.
     * The per-tile spill is at most size-1 and the existing site memory budget still applies. */
    public Scratch canonicalScratch(long tileX,long tileZ,int size) {
        if(size<=0||size>MAX_CANONICAL_TILE_SIZE||(size&(size-1))!=0
                ||Math.floorMod(tileX,size)!=0||Math.floorMod(tileZ,size)!=0)
            throw new IllegalArgumentException("invalid bounded canonical tile");
        long spill=size-1L;
        if(tileX < -WORLD_LIMIT-spill||tileX>WORLD_LIMIT||tileZ < -WORLD_LIMIT-spill||tileZ>WORLD_LIMIT
                ||tileX+size<=-WORLD_LIMIT||tileZ+size<=-WORLD_LIMIT)
            throw new IllegalArgumentException("canonical tile does not intersect valid world positions");
        return new Scratch(tileX,tileZ,tileX+size,tileZ+size,spill);
    }
    public final class Scratch {
        private final CoherentBiomeSelector<B> owner=CoherentBiomeSelector.this;
        private final long minX,minZ,maxX,maxZ,firstCellX,firstCellZ;
        private final int nx,nz;
        private final double[] siteX,siteZ,labels;
        private final double[] flowPoint = FLOW ? new double[2] : null;
        private final int[] evaluatedEpoch,retained;
        private final byte[] admitted;
        private int epoch,selectedSite,retainedCount,priority,collapsed,belowResolution,weightScaleExponent;
        private boolean fallback, displaced, blended;
        private boolean macro;
        private final double[][] knots = macroSeeds == null ? null : new double[candidates.size()][];
        private double total;
        private NoMatch noMatch=NoMatch.NO_ELIGIBLE_POSITIVE_CANDIDATE;
        private long programEvaluations,distanceEvaluations;
        private Scratch(long minX,long minZ,long maxX,long maxZ,long spill) {
            if (minX < -WORLD_LIMIT-spill || minZ < -WORLD_LIMIT-spill || maxX > WORLD_LIMIT+1+spill || maxZ > WORLD_LIMIT+1+spill || minX>=maxX || minZ>=maxZ)
                throw new IllegalArgumentException("invalid supported world rectangle");
            this.minX=minX;this.minZ=minZ;this.maxX=maxX;this.maxZ=maxZ;
            int h=config.spacingBlocks();
            int pad = warp && (RECT == null || RECT.overlaps(minX,minZ,maxX,maxZ)) ? WARP_LIMIT : 0;
            firstCellX=Math.floorDiv(minX-pad,h)-1;firstCellZ=Math.floorDiv(minZ-pad,h)-1;
            long width=Math.floorDiv(maxX-1+pad,h)-firstCellX+2, height=Math.floorDiv(maxZ-1+pad,h)-firstCellZ+2;
            if (width>MAX_SCRATCH_SITES || height>MAX_SCRATCH_SITES || width*height>MAX_SCRATCH_SITES)
                throw new IllegalArgumentException("scratch exceeds fixed site budget; split the rectangle");
            nx=(int)width;nz=(int)height;
            siteX=new double[nx*nz];siteZ=new double[nx*nz];labels=new double[nx*nz];
            for (int z=0;z<nz;z++) for (int x=0;x<nx;x++) {
                int index=z*nx+x; long cx=firstCellX+x,cz=firstCellZ+z;
                long base=base(worldSeed,cx,cz);
                siteX[index]=position(cx,h,uniform(mix64(base^JITTER_X)));
                siteZ[index]=position(cz,h,uniform(mix64(base^JITTER_Z)));
                labels[index]=uniform(mix64(base^LABEL));
            }
            evaluatedEpoch=new int[programs.length];admitted=new byte[programs.length];retained=new int[candidates.size()];
            if (knots!=null) {
                // Reserve the two 3x3 stencils and their common grid position
                // only for candidates that could ever be selected in ocean.
                for (int i=0; i<candidates.size(); i++) {
                    if (!candidates.get(i).definition().environments().contains(Environment.ocean)) continue;
                    knots[i]=new double[20];
                    knots[i][18]=Double.NaN;
                }
            }
        }
        public int siteCount() { return nx*nz; }
        public long programEvaluations() { return programEvaluations; }
        public long distanceEvaluations() { return distanceEvaluations; }
        public NoMatch noMatch() { return noMatch; }
        public int retainedCount() { return retainedCount; }
        public int collapsedPositiveIntervals() { return collapsed; }
        public int belowQuantileResolution() { return belowResolution; }
        public int weightScaleExponent() { return weightScaleExponent; }
        /** Explicit snapshot only; callers must not allocate one per ordinary column. */
        public Decision decision() {
            int x=selectedSite%nx,z=selectedSite/nx;
            String algorithm = !displaced ? ALGORITHM : FLOW ? "cellular-v1+warp-rect-flow-v1"
                : RECT == null ? "cellular-v1+warp-v1" : "cellular-v1+warp-rect-v1";
            if (blended) algorithm += "+ocean-v3";
            if (macro) algorithm += "+ocean-" + MACRO + "-v1";
            if (macro && MACRO==OceanMacro.hybrid && OCEAN_BLEND) algorithm += "+detail";
            return new Decision(algorithm,new Site(firstCellX+x,firstCellZ+z,siteX[selectedSite],siteZ[selectedSite],labels[selectedSite]),priority,fallback,retainedCount,total,collapsed,belowResolution,weightScaleExponent,noMatch);
        }
    }

    /** No per-column objects, streams or registry calls. Null is a typed scratch no-match. */
    public Candidate<B> select(BiomeCatalogFilter.Context context,long x,long z,Scratch s) {
        Objects.requireNonNull(context);
        if (s.owner!=this) throw new IllegalArgumentException("scratch belongs to another selector");
        if (x<s.minX || x>=s.maxX || z<s.minZ || z>=s.maxZ) throw new IllegalArgumentException("point outside scratch");
        s.retainedCount=0;s.total=0;s.collapsed=0;s.belowResolution=0;s.priority=0;s.fallback=false;s.weightScaleExponent=0;
        nearest(x,z,s,MACRO == OceanMacro.off && OCEAN_BLEND && context.environment() == Environment.ocean);
        s.macro = MACRO != OceanMacro.off && FLOW && s.displaced && context.environment() == Environment.ocean;
        if (!active) { s.noMatch=NoMatch.INACTIVE_CATALOG; return null; }
        if (s.epoch==Integer.MAX_VALUE) { Arrays.fill(s.evaluatedEpoch,0);s.epoch=0; }
        s.epoch++;
        for (Tier tier:tiers) {
            double minimum=Double.POSITIVE_INFINITY;
            for (int index:tier.entries()) {
                int p=programOf[index];
                if (s.evaluatedEpoch[p]!=s.epoch) {
                    s.evaluatedEpoch[p]=s.epoch;s.admitted[p]=(byte)(programs[p].eligible(context)?1:0);s.programEvaluations++;
                }
                if (s.admitted[p]==0) continue;
                s.retained[s.retainedCount++]=index;
                double next=s.total+weights[index];if (next==s.total)s.collapsed++;
                s.total=next;minimum=Math.min(minimum,weights[index]);
            }
            if (s.retainedCount==0) continue;
            if (!(s.total>0) || !Double.isFinite(s.total)) throw new IllegalStateException("invalid retained weight total");
            s.priority=tier.priority();s.fallback=tier.fallback();s.noMatch=NoMatch.NONE;
            // Rare diagnostic path only. The normal all-unit tier needs no extra scan/divisions.
            double resolution=s.total*QUANTUM;
            if (minimum<resolution) for(int i=0;i<s.retainedCount;i++)if(weights[s.retained[i]]<resolution)s.belowResolution++;
            // A subnormal total would quantize U*total at the weight's own scale,
            // distorting even 1:3 proportions. Exact power-of-two scaling of this
            // retained tier avoids that bias; global scaling could erase another tier.
            s.weightScaleExponent=s.total<Double.MIN_NORMAL?1023:0;
            if (s.macro) return macroChoice(context,x,z,s);
            double samplingTotal=Math.scalb(s.total,s.weightScaleExponent);
            double target=samplingTarget(labelsAt(s),samplingTotal), cumulative=0;
            for (int i=0;i<s.retainedCount;i++) {
                int index=s.retained[i];cumulative+=s.weightScaleExponent==0?weights[index]:Math.scalb(weights[index],s.weightScaleExponent);
                if (target<cumulative) return candidates.get(index);
            }
            // Defensively retained positive/eligible only, never a zero/other-tier catalog tail.
            return candidates.get(s.retained[s.retainedCount-1]);
        }
        s.noMatch=NoMatch.NO_ELIGIBLE_POSITIVE_CANDIDATE;return null;
    }
    private static double labelsAt(CoherentBiomeSelector<?>.Scratch s) { return s.labels[s.selectedSite]; }

    // Two independent, equally smoothed Gaussian fields per eligible entry.
    // Their squared radius / (2 * variance) is exponential with unit rate.
    // Divide by the catalog weight and take the minimum for a weighted race.
    // The common variance at this position cancels in every comparison.
    private Candidate<B> macroChoice(BiomeCatalogFilter.Context context,long x,long z,Scratch s) {
        if (s.retainedCount==1) return candidates.get(s.retained[0]);
        double u=(3.0*x+4.0*z)/5, v=(4.0*x-3.0*z)/5;
        double a=u + 585*noise(worldSeed ^ JITTER_X,x/2130.0,z/2130.0)
                   + 165*noise(worldSeed ^ X_DOMAIN,u/775,v/775);
        double b=v + 465*noise(worldSeed ^ JITTER_Z,x/1870.0,z/1870.0)
                   + 140*noise(worldSeed ^ Z_DOMAIN,u/640,v/640);
        if (MACRO==OceanMacro.hybrid) {
            // Bend broad provinces with local relief, retaining smaller bays and inlets.
            double height=context.number(Field.classification_elevation_m);
            double depth=Double.isFinite(height) ? Math.max(0,-height) : 0;
            double t=depth/(depth+170);
            if (OCEAN_BLEND) {
                a+=0.55*oceanOffset(worldSeed ^ X_DOMAIN,x,z);
                b+=0.55*oceanOffset(worldSeed ^ Z_DOMAIN,x,z);
            }
            a=(a+660*t+85*noise(worldSeed ^ LABEL,u/360,v/360))/2380;
            b=(b+790*t*(1-t)+72*noise(worldSeed ^ X_DOMAIN,x/295.0,z/295.0))/1870;
        } else if (MACRO==OceanMacro.contour) {
            // The classifier exposes relative elevation, not physical depth.
            // Displace the field along a curved path to avoid depth stripes.
            double height=context.number(Field.classification_elevation_m);
            double depth=Double.isFinite(height) ? Math.max(0,-height) : 0;
            double t=depth/(depth+170);
            a=(a+1800*t)/3670;
            b=(b+2050*t*(1-t))/2620;
        } else {
            a/=2430;
            b/=1960;
        }
        // Centered quadratic B-spline basis on a rotated, warped grid.
        int ax=(int)Math.floor(a+0.5), bz=(int)Math.floor(b+0.5);
        double dx=a-ax, dz=b-bz;
        double lx=.5*(.5-dx)*(.5-dx), mx=.75-dx*dx, rx=.5*(.5+dx)*(.5+dx);
        double lz=.5*(.5-dz)*(.5-dz), mz=.75-dz*dz, rz=.5*(.5+dz)*(.5+dz);
        double best=Double.POSITIVE_INFINITY;
        int winner=s.retained[0];
        for(int k=0;k<s.retainedCount;k++) {
            int i=s.retained[k];
            double[] values=s.knots[i];
            if (values[18]!=ax || values[19]!=bz) {
                int p=0;
                for (int j=bz-1;j<=bz+1;j++) for (int h=ax-1;h<=ax+1;h++) {
                    long seed=base(macroSeeds[i],h,j);
                    double radius=Math.sqrt(-2*Math.log(1-uniform(mix64(seed ^ JITTER_X))));
                    double angle=2*Math.PI*uniform(mix64(seed ^ JITTER_Z));
                    values[p++]=radius*Math.cos(angle);
                    values[p++]=radius*Math.sin(angle);
                }
                values[18]=ax;
                values[19]=bz;
            }
            double g=0,f=0;
            for (int row=0;row<3;row++) {
                int n=row*6;
                double w=row==0 ? lz : row==1 ? mz : rz;
                g+=w*(lx*values[n]+mx*values[n+2]+rx*values[n+4]);
                f+=w*(lx*values[n+1]+mx*values[n+3]+rx*values[n+5]);
            }
            double score=(g*g+f*f)/(weights[i]/s.total);
            if (score<best) { best=score; winner=i; }
        }
        return candidates.get(winner);
    }
    static double samplingTarget(double quantile,double total) {
        if (!(quantile>=0 && quantile<1) || !(total>0) || !Double.isFinite(total)) throw new IllegalArgumentException("invalid CDF inputs");
        double target=quantile*total;
        return target<total?target:Math.nextDown(total);
    }
    // Rotated, smooth value noise on absolute coordinates. Only the position
    // used to query the site changes. Local eligibility always sees real terrain.
    static double offset(long seed, long x, long z) {
        return offset(seed,(double)x,(double)z);
    }
    private static double offset(long seed, double x, double z) {
        double u = (3*x + 4*z) * 0.2, v = (4*x - 3*z) * 0.2;
        return 192 * noise(seed, u/1536, v/1536)
             + 72 * noise(seed ^ X_DOMAIN, x/480.0, z/480.0)
             + 24 * noise(seed ^ Z_DOMAIN, u/128, v/128)
             + 6 * noise(seed ^ LABEL, x/36.0, z/36.0);
    }
    private static double noise(long seed, double x, double z) {
        long ix = (long)Math.floor(x), iz = (long)Math.floor(z);
        double tx = x-ix, tz = z-iz;
        tx = tx*tx*(3-2*tx);
        tz = tz*tz*(3-2*tz);
        long corner = seed + ix*X_DOMAIN + iz*Z_DOMAIN;
        double a = uniform(mix64(corner)), b = uniform(mix64(corner+X_DOMAIN));
        double c = uniform(mix64(corner+Z_DOMAIN)), d = uniform(mix64(corner+Z_DOMAIN+X_DOMAIN));
        double top = a+(b-a)*tx, bottom = c+(d-c)*tx;
        return 2*(top+(bottom-top)*tz)-1;
    }
    private static double oceanOffset(long seed, double x, double z) {
        double u = (3*x + 4*z)*0.2, v = (4*x - 3*z)*0.2;
        return 46*noise(seed,u/108,v/108) + 62*noise(seed ^ LABEL,x/32,z/32)
             + 46*noise(seed ^ JITTER_X,u/13,v/13) + 22*noise(seed ^ JITTER_Z,x/7,z/7);
    }
    private void nearest(long blockX,long blockZ,Scratch s,boolean ocean) {
        s.blended = false;
        double x=blockX, z=blockZ;
        double weight = !warp ? 0 : RECT == null ? 1 : RECT.weight(blockX,blockZ);
        s.displaced = weight > 0;
        if (s.displaced && FLOW) {
            RECT.flow(worldSeed,x,z,s.flowPoint);
            x=s.flowPoint[0];
            z=s.flowPoint[1];
            if (ocean) {
                // Keep the same scratch halo even with a wider flow ramp.
                double strength = weight * Math.min(1, (WARP_LIMIT - Math.max(Math.abs(x-blockX), Math.abs(z-blockZ))) / 176);
                x += strength * oceanOffset(worldSeed ^ X_DOMAIN, blockX, blockZ);
                z += strength * oceanOffset(worldSeed ^ Z_DOMAIN, blockX, blockZ);
                s.blended = true;
            }
        } else if (s.displaced) {
            x += weight * offset(worldSeed ^ JITTER_X, blockX, blockZ);
            z += weight * offset(worldSeed ^ JITTER_Z, blockX, blockZ);
        }
        int h=config.spacingBlocks();long cx=Math.floorDiv((long)Math.floor(x),h),cz=Math.floorDiv((long)Math.floor(z),h);
        double best=Double.POSITIVE_INFINITY;long bestX=Long.MAX_VALUE,bestZ=Long.MAX_VALUE;
        for (long iz=cz-1;iz<=cz+1;iz++) for(long ix=cx-1;ix<=cx+1;ix++) {
            int index=(int)(iz-s.firstCellZ)*s.nx+(int)(ix-s.firstCellX);
            double dx=x-s.siteX[index],dz=z-s.siteZ[index],distance=dx*dx+dz*dz;s.distanceEvaluations++;
            if (distance<best || (distance==best && (ix<bestX || (ix==bestX && iz<bestZ)))) {
                best=distance;bestX=ix;bestZ=iz;s.selectedSite=index;
            }
        }
    }
    /** Explicit geometry inspection, independent of scratch/selection; not the column hot path. */
    public Site site(long cellX,long cellZ) {
        int h=config.spacingBlocks();long cellLimit=(WORLD_LIMIT+MAX_CANONICAL_TILE_SIZE-1)/h+4;
        if (cellX < -cellLimit || cellX>cellLimit || cellZ < -cellLimit || cellZ>cellLimit) throw new IllegalArgumentException("unsupported lattice site");
        long b=base(worldSeed,cellX,cellZ);
        return new Site(cellX,cellZ,position(cellX,h,uniform(mix64(b^JITTER_X))),position(cellZ,h,uniform(mix64(b^JITTER_Z))),uniform(mix64(b^LABEL)));
    }
    private static double position(long cell,int h,double u) { return (double)(cell*h)+h*0.5+h*(u*0.5-0.25); }
    private static long base(long seed,long x,long z) { return mix64(seed^mix64(x+X_DOMAIN)^Long.rotateLeft(mix64(z+Z_DOMAIN),32)); }
    private static double uniform(long value) { return (value>>>11)*QUANTUM; }
    private static long mix64(long value) {
        value=(value^(value>>>30))*0xbf58476d1ce4e5b9L;
        value=(value^(value>>>27))*0x94d049bb133111ebL;
        return value^(value>>>31);
    }
}
