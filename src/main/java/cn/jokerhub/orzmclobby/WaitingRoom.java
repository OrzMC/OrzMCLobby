package cn.jokerhub.orzmclobby;

import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.chunk.VirtualBlock;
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

    /** 上一次 build 里"碰"到的光照位置数（仅供启动日志自检）。 */
    private static int LAST_LIGHT_TOUCHES;

    /** 上一次 build 碰了多少个光照位置（用来确认逐 section 更新真的执行了）。 */
    public static int lastLightTouches() {
        return LAST_LIGHT_TOUCHES;
    }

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
     * 光照自检：报告**快照里**实际带了多少光照（客户端收到的就是快照）。
     *
     * <p>不假设 section 索引（LimboAPI 的 section 索引带世界最小 Y 偏移，猜错就会读到空 section），
     * 直接扫描所有 section 取最大值：只要客户端能收到光，这里就一定非 0。
     */
    public static String lightReport(VirtualWorld world) {
        VirtualChunk center = world.getChunk(0, 0);
        if (center == null) {
            return "center chunk missing";
        }
        LightSection[] light = center.getFullChunkSnapshot().getLight();
        int present = 0;
        int maxSky = 0;
        int maxBlock = 0;
        for (LightSection section : light) {
            if (section == null) {
                continue;
            }
            present++;
            for (int y = 0; y < 16; y += 5) {
                for (int x = 0; x < 16; x += 5) {
                    for (int z = 0; z < 16; z += 5) {
                        maxSky = Math.max(maxSky, section.getSkyLight(x, y, z));
                        maxBlock = Math.max(maxBlock, section.getBlockLight(x, y, z));
                    }
                }
            }
        }
        return "center chunk snapshot light: %d/%d sections, max sky=%d, max block=%d".formatted(
                present, light.length, maxSky, maxBlock);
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
        for (int x = -edge; x <= edge; x++) {
            for (int z = -edge; z <= edge; z++) {
                boolean rim = Math.abs(x) == edge || Math.abs(z) == edge;
                boolean lamp = Math.floorMod(x, LAMP_EVERY) == 0 && Math.floorMod(z, LAMP_EVERY) == 0;
                world.setBlock(x, ceilY, z, rim ? glass : (lamp ? light : wall));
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
            }
        }

        // 墙角的灯（贴角，不挡路）
        for (int sx : new int[] {-r, r}) {
            for (int sz : new int[] {-r, r}) {
                world.setBlock(sx, y0 + h, sz, light);
            }
        }

        // 天花板正中一块玻璃天窗，抬头能看到天
        int sky = Math.min(3, r - 1);
        for (int x = -sky; x <= sky; x++) {
            for (int z = -sky; z <= sky; z++) {
                world.setBlock(x, ceilY, z, glass);
            }
        }

        // ── 光照 ──
        // 1.20.4 与 26.3 两个 Java 客户端实测都是整片黑，Eaglercraft（不消费光照）正常，
        // 而快照里明明有 light（自检 18/18、max sky/block=15），说明问题在"光落在哪个 section"：
        // LimboAPI 的 light[] 索引带世界最小 Y 偏移，若它与发给客户端的维度高度/掩码对不上，
        // 我们写的那几个 section 就会被客户端放到别的层去（房间所在层是 0）。
        // 因此不再按房间包围盒精确定位，改成**把每个 chunk 的所有 section 都灌满 15**：
        // 不管客户端怎么映射，房间那一层一定有 15。
        //
        // 注意：fill*Light 直接改 NibbleArray3D、不刷新 LightSection#lastUpdate，而快照只会带上
        // "lastUpdate 有更新"的 section —— 所以灌满之后必须再逐 section 碰一下（set 同值也算更新）。
        world.fillSkyLight(15);
        world.fillBlockLight(15);
        // 逐个 section 刷新 lastUpdate（快照只带"有更新"的 section）。
        // LimboAPI 的 light[] 是 **1 基**（y<0 → 索引 0；y>=0 → (y>>4)+1），世界高 18 段，
        // 所以只能碰 (y>>4)+1 <= 17 的 Y（y <= 271）；越界会 ArrayIndexOutOfBounds —— 1.1.6 就是这么炸的。
        // 这里对每个候选 Y 单独 try/catch：换 LimboAPI 版本后世界高度变了也不会再把等待屋搞挂。
        int touched = 0;
        for (VirtualChunk chunk : world.getChunks()) {
            for (int step = -1; step < 32; step++) {
                int y = step * 16;
                try {
                    chunk.setSkyLight(0, y, 0, (byte) 15);
                    chunk.setBlockLight(0, y, 0, (byte) 15);
                    touched++;
                } catch (RuntimeException ignored) {
                    // 超出该世界的 section 范围：跳过（不影响等待屋，原来那种"一处越界整屋崩"才是 bug）
                }
            }
        }
        LAST_LIGHT_TOUCHES = touched;

        return world;
    }
}
