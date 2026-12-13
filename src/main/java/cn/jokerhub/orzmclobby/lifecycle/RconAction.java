package cn.jokerhub.orzmclobby.lifecycle;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 最小 RCON 客户端（Minecraft 的 Source RCON 协议）。
 *
 * <p>用途：<b>让后端自己体面地停下来</b>——发一条 {@code stop}，Paper/Folia 正常存档退出，
 * 面板看到的是「正常停止」，不需要任何外部权限，也不需要动容器。
 *
 * <p>启动方向不能用 RCON（进程都没了），所以 sleep=rcon 通常与 wake=http/command 搭配。
 */
public final class RconAction implements LifecycleAction {

    private static final int TYPE_AUTH = 3;
    private static final int TYPE_AUTH_RESPONSE = 2;
    private static final int TYPE_COMMAND = 2;

    private final String host;
    private final int port;
    private final String password;
    private final String command;
    private final int timeoutMs;

    public RconAction(String host, int port, String password, String command, int timeoutMs) {
        this.host = host;
        this.port = port <= 0 ? 25575 : port;
        this.password = password == null ? "" : password;
        this.command = command == null || command.isBlank() ? "stop" : command;
        this.timeoutMs = Math.max(500, timeoutMs);
    }

    @Override
    public String mode() {
        return "rcon";
    }

    @Override
    public boolean perform() throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            OutputStream out = socket.getOutputStream();
            DataInputStream in = new DataInputStream(socket.getInputStream());

            send(out, 1, TYPE_AUTH, password);
            while (true) {
                Response r = read(in);
                if (r == null) {
                    throw new IOException("RCON 认证无响应");
                }
                if (r.type == TYPE_AUTH_RESPONSE) {
                    if (r.id == -1) {
                        throw new IOException("RCON 认证失败（密码错误）");
                    }
                    break;
                }
            }

            send(out, 2, TYPE_COMMAND, command);
            // 命令响应可能分多包；读到 id 匹配或超时为止（SO_TIMEOUT 兜底）
            StringBuilder body = new StringBuilder();
            while (true) {
                Response r = read(in);
                if (r == null) {
                    break;
                }
                if (r.id == 2) {
                    body.append(r.payload);
                    break;
                }
                body.append(r.payload);
            }
            return true;
        }
    }

    private static void send(OutputStream out, int id, int type, String payload) throws IOException {
        byte[] body = (payload == null ? "" : payload).getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(4 + 4 + 4 + body.length + 2);
        buf.order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(4 + 4 + body.length + 2);
        buf.putInt(id);
        buf.putInt(type);
        buf.put(body);
        buf.put((byte) 0);
        buf.put((byte) 0);
        out.write(buf.array());
        out.flush();
    }

    private static Response read(DataInputStream in) throws IOException {
        int length;
        try {
            length = Integer.reverseBytes(in.readInt());
        } catch (IOException e) {
            return null; // 连接被对端关闭
        }
        if (length < 10 || length > 1024 * 1024) {
            throw new IOException("RCON 包长度异常: " + length);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int id = buf.getInt();
        int type = buf.getInt();
        byte[] payload = Arrays.copyOfRange(bytes, 8, bytes.length - 2);
        return new Response(id, type, new String(payload, StandardCharsets.UTF_8));
    }

    @Override
    public String describe() {
        return "rcon " + host + ":" + port + " command=" + command;
    }

    private record Response(int id, int type, String payload) {
    }
}
