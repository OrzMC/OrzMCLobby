package cn.jokerhub.orzmclobby;

import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.chunk.VirtualBlock;
import java.util.ArrayList;
import java.util.List;
import net.elytrium.limboapi.api.chunk.VirtualChunk;
import net.elytrium.limboapi.api.chunk.data.LightSection;
import net.elytrium.limboapi.api.chunk.VirtualWorld;

/**
 * Builds the hall players wait in while the real server is not reachable.
 *
 * <p>Everything is generated in memory as virtual blocks, so no world files are needed.
 *
 * <p>形态是**大厅**而不是小房间：宽 33×33（`roomRadius=16`）的开放地面、7 格高的玻璃带墙、
 * 4 根柱子撑起的天花板 + 中心广场。做成这么大是因为开门等待时可能同时进来很多人 —— 房间小会显得拥挤。
 * 所有几何都是"贴地"装饰（不抬高地面、不堆方块在走道上），玩家始终能直线走到任何位置。
 */
public final class WaitingRoom {

    /** 柱距：沿墙每 6 格一根壁柱，避免大面积玻璃显得单调。 */
    private static final int PILASTER_EVERY = 6;
    /** 天花板灯格间距。 */
    private static final int LAMP_EVERY = 6;

    private WaitingRoom() {
    }

    /**
     * 大厅外形尺寸（含墙体）的可读描述，用于启动日志。
     */
    public static String describe(Config cfg) {
        int r = Math.max(4, cfg.roomRadius);
        int h = Math.max(3, cfg.roomWallHeight);
        return "%dx%dx%d (footprint x height)".formatted(2 * r + 3, 2 * r + 3, h + 2);
    }

    /**
     * 光照自检：把中心区块的**快照**拆出来，报告有多少个 light section 真正被带上了。
     *
     * <p>看快照而不是看内存里的值，因为客户端只认快照（未标记更新的 light section 会被裁掉）。
     */
    public static String lightReport(VirtualWorld world, int sampleY) {
        VirtualChunk center = world.getChunk(0, 0);
        if (center == null) {
            return "center chunk missing";
        }
        LightSection[] light = center.getFullChunkSnapshot().getLight();
        int present = 0;
        for (LightSection section : light) {
            if (section != null) {
                present++;
            }
        }
        return "center chunk light sections %d/%d, sky@(0,%d,0)=%d block@(0,%d,0)=%d".formatted(
                present, light.length, sampleY, center.getSkyLight(0, sampleY, 0),
                sampleY, center.getBlockLight(0, sampleY, 0));
    }

    public static VirtualWorld build(LimboFactory factory, Config cfg) {
        int r = Math.max(4, cfg.roomRadius);
        int y0 = cfg.roomBaseY;
        int h = Math.max(3, cfg.roomWallHeight);

        // 站在大厅正中央；中央广场是空的地面，不会被任何装饰挡住
        double spawnX = 0.5;
        double spawnY = y0 + 1.0;
        double spawnZ = 0.5;

        VirtualWorld world = factory.createVirtualWorld(
                Dimension.OVERWORLD, spawnX, spawnY, spawnZ, 0.0f, 0.0f);

        VirtualBlock floor = factory.createSimpleBlock(cfg.floorBlock);
        VirtualBlock wall = factory.createSimpleBlock(cfg.wallBlock);
        VirtualBlock accent = factory.createSimpleBlock(cfg.accentBlock);
        VirtualBlock glass = factory.createSimpleBlock(cfg.glassBlock);
        VirtualBlock light = factory.createSimpleBlock(cfg.lightBlock);

        int edge = r + 1;

        // 地面：整块 + 外沿一圈深色包边（纯贴图，不凸起）
        for (int x = -edge; x <= edge; x++) {
            for (int z = -edge; z <= edge; z++) {
                boolean border = Math.abs(x) == edge || Math.abs(z) == edge;
                world.setBlock(x, y0, z, border ? accent : floor);
            }
        }

        // 中心广场：地面上的两个同心方形描边（同样不凸起，纯粹给空旷的地面一点参照）
        for (int ring : new int[] {6, 12}) {
            int rr = Math.min(ring, r - 1);
            for (int i = -rr; i <= rr; i++) {
                world.setBlock(i, y0, -rr, accent);
                world.setBlock(i, y0, rr, accent);
                world.setBlock(-rr, y0, i, accent);
                world.setBlock(rr, y0, i, accent);
            }
        }

        // 墙体：底部两行实心 + 中间整条玻璃带（只有壁柱处是实心）+ 顶部一圈压顶
        for (int y = y0 + 1; y <= y0 + h; y++) {
            boolean base = y <= y0 + 2;
            boolean crown = y == y0 + h;
            for (int x = -edge; x <= edge; x++) {
                for (int z = -edge; z <= edge; z++) {
                    boolean onWall = Math.abs(x) == edge || Math.abs(z) == edge;
                    if (!onWall) {
                        continue;
                    }
                    // 壁柱：沿 X 走的那面墙看 x，沿 Z 走的那面墙看 z（拐角同时命中，正好当角柱）
                    boolean pilaster = (Math.abs(z) == edge && Math.floorMod(x, PILASTER_EVERY) == 0)
                            || (Math.abs(x) == edge && Math.floorMod(z, PILASTER_EVERY) == 0);
                    VirtualBlock block = (base || crown) ? wall : (pilaster ? accent : glass);
                    world.setBlock(x, y, z, block);
                }
            }
        }

        // 天花板：内圈实心 + 外沿玻璃带；灯按格点铺，避免整片顶棚只有一盏
        int ceilY = y0 + h + 1;
        List<int[]> lamps = new ArrayList<>();
        for (int x = -edge; x <= edge; x++) {
            for (int z = -edge; z <= edge; z++) {
                boolean rim = Math.abs(x) == edge || Math.abs(z) == edge;
                boolean lamp = Math.floorMod(x, LAMP_EVERY) == 0 && Math.floorMod(z, LAMP_EVERY) == 0;
                world.setBlock(x, ceilY, z, rim ? glass : (lamp ? light : wall));
                if (lamp && !rim) {
                    lamps.add(new int[] {x, ceilY, z});
                }
            }
        }

        // 4 根立柱（离墙 3 格），柱顶一盏灯：给大厅一点纵深，也方便玩家定位
        int p = Math.max(2, r - 3);
        for (int sx : new int[] {-p, p}) {
            for (int sz : new int[] {-p, p}) {
                for (int y = y0 + 1; y < y0 + h; y++) {
                    world.setBlock(sx, y, sz, accent);
                }
                world.setBlock(sx, y0 + h, sz, light);
                lamps.add(new int[] {sx, y0 + h, sz});
            }
        }

        // 墙角的灯（贴角，不挡路）
        for (int sx : new int[] {-r, r}) {
            for (int sz : new int[] {-r, r}) {
                world.setBlock(sx, y0 + h, sz, light);
                lamps.add(new int[] {sx, y0 + h, sz});
            }
        }

        // 天花板正中一块玻璃天窗，抬头能看到天
        int sky = Math.min(3, r - 1);
        for (int x = -sky; x <= sky; x++) {
            for (int z = -sky; z <= sky; z++) {
                world.setBlock(x, ceilY, z, glass);
            }
        }

        // ── 光照：必须**逐点**写，不能用 world.fillSkyLight/fillBlockLight ──
        // LimboAPI 的 fill* 直接改 LightSection 里的 NibbleArray3D，**不更新 LightSection#lastUpdate**；
        // 而 SimpleChunk.createSnapshot 只把「lastUpdate 有更新」的 light section 塞进发给客户端的
        // chunk 包 → 用 fill* 时 Java 客户端收到的是"没有光照"的区块（整片黑，真机踩过）；
        // Eaglercraft 客户端不消费光照数据，所以那边看着正常。
        // 逐点写走的是 VirtualChunk#setSkyLight/setBlockLight → LightSection#setSkyLight
        // （内部 lastUpdate = nanoTime），快照才会带上光照。
        for (int cx = -edge >> 4; cx <= edge >> 4; cx++) {
            for (int cz = -edge >> 4; cz <= edge >> 4; cz++) {
                VirtualChunk chunk = world.getChunkOrNew(cx, cz);
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        int x = (cx << 4) + lx;
                        int z = (cz << 4) + lz;
                        if (Math.abs(x) > edge || Math.abs(z) > edge) {
                            continue;
                        }
                        for (int y = y0 - 1; y <= ceilY + 1; y++) {
                            // 天空光铺满：虚拟世界没有真正的光照引擎，室内也要接近白天亮度
                            chunk.setSkyLight(lx, y, lz, (byte) 15);
                            // 方块光按"到最近一盏灯的曼哈顿距离"衰减，给大厅一点层次（否则整片死白）
                            int blockLight = 0;
                            for (int[] lamp : lamps) {
                                int distance = Math.abs(x - lamp[0]) + Math.abs(y - lamp[1]) + Math.abs(z - lamp[2]);
                                blockLight = Math.max(blockLight, 15 - distance);
                                if (blockLight >= 15) {
                                    break;
                                }
                            }
                            chunk.setBlockLight(lx, y, lz, (byte) Math.max(0, blockLight));
                        }
                    }
                }
            }
        }

        return world;
    }
}
