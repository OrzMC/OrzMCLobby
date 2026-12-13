package cn.jokerhub.orzmclobby;

import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.chunk.VirtualBlock;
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

        // 亮一点：等待时看什么都清楚（天空光 + 方块光）
        world.fillSkyLight(15);
        world.fillBlockLight(12);

        return world;
    }
}
