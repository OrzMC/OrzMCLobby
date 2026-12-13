package cn.jokerhub.orzmclobby;

import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.chunk.VirtualBlock;
import net.elytrium.limboapi.api.chunk.VirtualWorld;

/**
 * Builds the tiny "waiting room" that players stand in while the real server is not reachable.
 * Everything is generated in memory as virtual blocks, so no world files are needed.
 */
public final class WaitingRoom {

    private WaitingRoom() {
    }

    public static VirtualWorld build(LimboFactory factory, Config cfg) {
        int r = Math.max(4, cfg.roomRadius);
        int y0 = cfg.roomBaseY;
        int h = Math.max(3, cfg.roomWallHeight);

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

        // Floor with a one-block lip outside the walls.
        for (int x = -r - 1; x <= r + 1; x++) {
            for (int z = -r - 1; z <= r + 1; z++) {
                world.setBlock(x, y0, z, floor);
            }
        }

        // Walls: solid at the base, windows in the upper rows.
        for (int y = y0 + 1; y <= y0 + h; y++) {
            boolean windowRow = y >= y0 + 2 && y <= y0 + h - 1;
            for (int x = -r - 1; x <= r + 1; x++) {
                for (int z = -r - 1; z <= r + 1; z++) {
                    boolean edge = Math.abs(x) == r + 1 || Math.abs(z) == r + 1;
                    if (!edge) {
                        continue;
                    }
                    boolean window = windowRow && ((x + z) & 1) == 0;
                    world.setBlock(x, y, z, window ? glass : wall);
                }
            }
        }

        // Ceiling with a lamp grid, so the room is lit but the sky is still visible through glass edges.
        int ceilY = y0 + h + 1;
        for (int x = -r - 1; x <= r + 1; x++) {
            for (int z = -r - 1; z <= r + 1; z++) {
                boolean lamp = (Math.floorMod(x, 4) == 0) && (Math.floorMod(z, 4) == 0);
                boolean rim = Math.abs(x) == r + 1 || Math.abs(z) == r + 1;
                world.setBlock(x, ceilY, z, lamp ? light : (rim ? glass : floor));
            }
        }

        // A small dais in the middle with an accent trim: something to look at while waiting.
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                world.setBlock(x, y0 + 1, z, accent);
            }
        }
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                world.setBlock(x, y0 + 2, z, floor);
            }
        }

        // Doorway arch on the -Z wall (purely decorative, no teleport).
        for (int y = y0 + 1; y <= y0 + 2; y++) {
            world.setBlock(-1, y, -r - 1, accent);
            world.setBlock(1, y, -r - 1, accent);
        }
        world.setBlock(0, y0 + 3, -r - 1, accent);
        world.setBlock(0, y0 + 1, -r - 1, light);
        world.setBlock(0, y0 + 2, -r - 1, light);

        // Corner lamps for a bit of glow.
        world.setBlock(-r + 1, y0 + h, -r + 1, light);
        world.setBlock(r - 1, y0 + h, -r + 1, light);
        world.setBlock(-r + 1, y0 + h, r - 1, light);
        world.setBlock(r - 1, y0 + h, r - 1, light);

        // Bright, open sky light so nothing renders pitch black.
        world.fillSkyLight(15);
        world.fillBlockLight(12);

        return world;
    }
}
