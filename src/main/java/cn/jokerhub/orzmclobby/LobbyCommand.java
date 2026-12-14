package cn.jokerhub.orzmclobby;

import com.velocitypowered.api.command.SimpleCommand;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * {@code /orzmclobby status|reload}（别名 {@code /oml}）。
 *
 * <p>通用插件必须有可观测与热轮换的入口：否则用户换面板密钥要重启代理，出问题只能翻日志。
 */
public final class LobbyCommand implements SimpleCommand {

    private static final String PERMISSION = "orzmclobby.admin";

    private final OrzMCLobby plugin;

    public LobbyCommand(OrzMCLobby plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        String[] args = invocation.arguments();
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
            case "status" -> invocation.source().sendMessage(plugin.statusReport());
            case "reload" -> {
                invocation.source().sendMessage(Component.text("重新读取 config.json / secrets.json…")
                        .color(NamedTextColor.GRAY));
                String result = plugin.reload();
                invocation.source().sendMessage(Component.text(result).color(NamedTextColor.AQUA));
            }
            default -> invocation.source().sendMessage(Component.text(
                    "用法：/orzmclobby <status|reload>").color(NamedTextColor.YELLOW));
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return invocation.arguments().length <= 1 ? List.of("status", "reload") : List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        // 控制台始终可用；玩家需要权限节点
        return invocation.source().hasPermission(PERMISSION) || !(invocation.source() instanceof com.velocitypowered.api.proxy.Player);
    }
}
